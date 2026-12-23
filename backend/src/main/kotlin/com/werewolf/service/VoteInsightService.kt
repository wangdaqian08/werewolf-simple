package com.werewolf.service

import com.werewolf.model.*
import com.werewolf.repository.*
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.time.LocalDateTime

/**
 * 本局VIP (was 投票倾向): bought for one game, it makes the buyer a VIP of that game. A VIP gets two
 * things: the 对局倾向 — every public vote of each player, who votes with whom, and who voted to
 * exile the buyer most (only votes that are already public) — and the VIP speech lengths
 * (werewolf.host-timer.vip-presets-seconds, checked in SpeechService).
 */
const val PERK_VOTE_INSIGHT = "VOTE_INSIGHT"

/**
 * One public vote of a player: [targetUserId] null = abstained. [round] is set only when that vote
 * had two rounds (a tie, then a re-vote): 1 = the first round, 2 = the re-vote.
 */
data class InsightVote(val context: VoteContext, val dayNumber: Int, val targetUserId: String?, val votedMe: Boolean, val round: Int? = null)

/** One public ballot, from the votes table or, for a round a re-vote replaced, from its log entry. */
private data class Ballot(val context: VoteContext, val dayNumber: Int, val round: Int?, val voterUserId: String, val targetUserId: String?)

/** [userId] voted for the same player as the voter in [rounds] public votes. */
data class InsightAlly(val userId: String, val rounds: Int)

/** [userId] voted to exile the viewer [count] times. */
data class InsightThreat(val userId: String, val count: Int)

/**
 * [rounds] is how many public votes there are to look at: shown to everyone, it names no voter.
 * The rest is null (never sent) until the caller has paid:
 * [votes] voterUserId -> every public vote they cast, oldest first;
 * [allies] voterUserId -> who voted with them most often (up to [MAX_ALLIES], ties in seat order);
 * [threats] who voted to exile the caller, most votes first (up to [MAX_THREATS]).
 */
data class VoteInsightView(
    val available: Boolean,
    val unlocked: Boolean,
    val price: Int?,
    val rounds: Int,
    val votes: Map<String, List<InsightVote>>? = null,
    val allies: Map<String, List<InsightAlly>>? = null,
    val threats: List<InsightThreat>? = null,
)

private const val MAX_ALLIES = 2
private const val MAX_THREATS = 3

@Service
class VoteInsightService(
    private val perkRepository: PerkRepository,
    private val perkActivationRepository: PerkActivationRepository,
    private val gameRepository: GameRepository,
    private val gamePlayerRepository: GamePlayerRepository,
    private val roomRepository: RoomRepository,
    private val voteRepository: VoteRepository,
    private val sheriffElectionRepository: SheriffElectionRepository,
    private val walletService: WalletService,
    private val creditTransactionRepository: CreditTransactionRepository,
    private val gameEventRepository: GameEventRepository,
    private val jdbc: JdbcClient,
) {
    private val log = LoggerFactory.getLogger(VoteInsightService::class.java)
    private val mapper = jacksonObjectMapper()

    fun view(gameId: Int, userId: String): VoteInsightView {
        val game = playerGame(gameId, userId)
        val owned = owns(game, userId)
        // A buyer keeps what they paid for, even if the perk was switched off after the purchase.
        val perk = perkFor(game)
        if (perk == null && !owned) return VoteInsightView(available = false, unlocked = false, price = null, rounds = 0)
        val public = publicVotes(game)
        val rounds = public.distinctBy { Triple(it.context, it.dayNumber, it.round) }.size
        if (!owned) return VoteInsightView(true, unlocked = false, price = perk?.priceCredits, rounds = rounds)
        val seat = gamePlayerRepository.findByGameId(gameId).associate { it.userId to it.seatIndex }
        return VoteInsightView(
            available = true, unlocked = true, price = perk?.priceCredits, rounds = rounds,
            votes = public.filter { it.voterUserId != userId }
                .groupBy({ it.voterUserId }) { InsightVote(it.context, it.dayNumber, it.targetUserId, it.targetUserId == userId, it.round) },
            allies = allies(public, seat).filterKeys { it != userId },
            threats = public.filter { it.context == VoteContext.ELIMINATION && it.targetUserId == userId }
                .groupingBy { it.voterUserId }.eachCount()
                .map { InsightThreat(it.key, it.value) }
                .sortedWith(compareByDescending<InsightThreat> { it.count }.thenBy { seat[it.userId] })
                .take(MAX_THREATS),
        )
    }

    /**
     * Charges once per player per game. A second call is a no-op. No lock and no transaction here.
     *
     * The payment is the purchase: WalletService.debit takes the credits and writes the ledger row
     * in one database transaction of its own, so the two can never be apart. A second payment of
     * the same player for the same game is refused by ux_one_vote_insight_spend on that ledger row
     * (Postgres, V50), and the refused debit is rolled back: there is nothing to pay back.
     * The perk_activations row is written after the payment. If that step is lost (the process
     * dies, the database is down), [recordPurchase] writes it later from the ledger.
     */
    fun unlock(gameId: Int, userId: String) {
        val game = playerGame(gameId, userId)
        if (game.endedAt != null) throw RoomNotOpenException("The game is over")
        val perk = perkFor(game) ?: throw PerksDisabledException("Vote insight is not available in this game")
        if (owns(game, userId)) return
        try {
            walletService.debit(userId, perk.priceCredits, CreditTxType.PERK_SPEND, gameId, note = PERK_VOTE_INSIGHT)
                ?: throw InsufficientCreditsException("Insufficient credits")
            log.info("[perk] vote-insight paid game={} user={} price={}", gameId, userId, perk.priceCredits)
        } catch (e: DataIntegrityViolationException) {
            log.info("[perk] vote-insight game={} user={}: a parallel request has paid already, no second charge", gameId, userId)
        }
        try {
            recordPurchase(game, userId)
        } catch (e: Exception) {
            // Paid, row not written. The ledger row keeps the purchase; the next view writes the row.
            log.error("[perk] vote-insight PAID BUT NOT RECORDED game={} user={} price={} - will be recorded from the ledger at the next view or at settlement",
                gameId, userId, perk.priceCredits, e)
            throw e
        }
    }

    /**
     * VIP for this game: paid for 本局VIP and not refunded — the fact [view] calls unlocked. It only
     * reads (a payment whose purchase row was lost counts), so it is safe inside a game action.
     */
    fun isVip(game: Game, userId: String): Boolean {
        val gameId = game.gameId ?: error("game has no id")
        val row = purchaseRow(gameId, userId)
            ?: return creditTransactionRepository
                .findFirstByUserIdAndGameIdAndTypeAndNote(userId, gameId, CreditTxType.PERK_SPEND, PERK_VOTE_INSIGHT) != null
        return row.status == PerkActivationStatus.ACTIVE || row.status == PerkActivationStatus.CONSUMED
    }

    /** [userId] paid for 本局VIP during game [gameId] (not with a card chosen in the room). */
    fun paidInGame(gameId: Int?, userId: String): Boolean = gameId != null && creditTransactionRepository
        .findFirstByUserIdAndGameIdAndTypeAndNote(userId, gameId, CreditTxType.PERK_SPEND, PERK_VOTE_INSIGHT) != null

    /** The price to become a VIP in this game now, or null when 本局VIP is not on sale here (perks off). */
    fun price(game: Game): Int? = perkFor(game)?.priceCredits

    /** Before a game is settled: write the purchase row of every payment that has none, so settlement sees it. */
    fun recordPaidPurchases(gameId: Int) {
        val game = gameRepository.findById(gameId).orElse(null) ?: return
        creditTransactionRepository.findByGameIdAndTypeAndNote(gameId, CreditTxType.PERK_SPEND, PERK_VOTE_INSIGHT)
            .forEach { recordPurchase(game, it.userId) }
    }

    /**
     * Writes the purchase row of a payment that has none, and points the ledger row at it.
     * Safe to call at any time and from two requests at once: ux_one_vote_insight_per_player lets one row in.
     */
    private fun recordPurchase(game: Game, userId: String) {
        val gameId = game.gameId ?: error("game has no id")
        val spend = creditTransactionRepository
            .findFirstByUserIdAndGameIdAndTypeAndNote(userId, gameId, CreditTxType.PERK_SPEND, PERK_VOTE_INSIGHT)
            ?: return // not paid
        var row = purchaseRow(gameId, userId)
        if (row == null) {
            try {
                row = perkActivationRepository.save(
                    PerkActivation(
                        roomId = game.roomId, gameId = gameId, userId = userId, perkCode = PERK_VOTE_INSIGHT,
                        pricePaid = -spend.amount, triggeredAt = LocalDateTime.now(),
                    ),
                )
                log.info("[perk] vote-insight recorded game={} user={} ledger={}", gameId, userId, spend.id)
            } catch (e: DataIntegrityViolationException) {
                row = purchaseRow(gameId, userId) ?: throw e // a parallel request wrote it
            }
        }
        if (spend.perkActivationId == null) {
            jdbc.sql("UPDATE credit_transactions SET perk_activation_id = :row WHERE id = :id AND perk_activation_id IS NULL")
                .param("row", row.id).param("id", spend.id).update()
        }
    }

    private fun purchaseRow(gameId: Int, userId: String) = perkActivationRepository.findByGameId(gameId)
        .firstOrNull { it.userId == userId && it.perkCode == PERK_VOTE_INSIGHT }

    private fun playerGame(gameId: Int, userId: String): Game {
        val game = gameRepository.findById(gameId).orElse(null) ?: throw GameNotFoundException(gameId)
        if (!gamePlayerRepository.existsByGameIdAndUserId(gameId, userId))
            throw ReviewForbiddenException("Not a player in this game")
        return game
    }

    private fun perkFor(game: Game): Perk? {
        if (roomRepository.findById(game.roomId).orElse(null)?.config?.perksAllowed == false) return null
        return perkRepository.findById(PERK_VOTE_INSIGHT).orElse(null)?.takeIf { it.active }
    }

    /** Paid and not refunded. A payment whose purchase row was lost gets its row here first. */
    private fun owns(game: Game, userId: String): Boolean {
        val gameId = game.gameId ?: error("game has no id")
        val row = purchaseRow(gameId, userId) ?: run {
            recordPurchase(game, userId)
            purchaseRow(gameId, userId)
        }
        return row != null && (row.status == PerkActivationStatus.ACTIVE || row.status == PerkActivationStatus.CONSUMED)
    }

    /** Per voter: the players who chose the same target in the most public votes. An abstention matches no one. */
    private fun allies(public: List<Ballot>, seat: Map<String, Int>): Map<String, List<InsightAlly>> {
        val together = mutableMapOf<Pair<String, String>, Int>()
        public.filter { it.targetUserId != null }
            .groupBy { listOf(it.context, it.dayNumber, it.round, it.targetUserId) }.values
            .forEach { same -> same.forEach { a -> same.forEach { b -> if (a !== b) together.merge(a.voterUserId to b.voterUserId, 1, Int::plus) } } }
        return together.entries.groupBy({ it.key.first }) { InsightAlly(it.key.second, it.value) }
            .mapValues { (_, list) ->
                list.sortedWith(compareByDescending<InsightAlly> { it.rounds }.thenBy { seat[it.userId] }).take(MAX_ALLIES)
            }
    }

    /**
     * Only votes every player has already seen, oldest first: the exile votes of earlier days, and
     * the sheriff election once its result was shown (an election cut short, e.g. by a
     * self-destruct, never shows its votes). A vote with two rounds shows both: the first round's
     * rows are deleted when the re-vote opens, so they come from its log entry (ActionLogService).
     */
    private fun publicVotes(game: Game): List<Ballot> {
        val gameId = game.gameId ?: error("game has no id")
        val shown = sheriffElectionRepository.findByGameId(gameId).orElse(null)?.subPhase
            .let { it == ElectionSubPhase.RESULT || it == ElectionSubPhase.TIED }
        fun public(context: VoteContext, day: Int) =
            if (context == VoteContext.SHERIFF_ELECTION) shown else day < game.dayNumber
        val firstRounds = gameEventRepository.findByGameIdOrderByCreatedAtAscIdAsc(gameId)
            .filter { it.eventType == "SHERIFF_RESULT" || it.eventType == "VOTE_RESULT" }
            .flatMap { e ->
                val p = mapper.readValue(e.message, Map::class.java)
                if (p["revote"] != true) return@flatMap emptyList()
                val context = if (e.eventType == "SHERIFF_RESULT") VoteContext.SHERIFF_ELECTION else VoteContext.ELIMINATION
                val day = (p["dayNumber"] as Number).toInt()
                (p["ballots"] as List<*>).map { b ->
                    val ballot = b as Map<*, *>
                    Ballot(context, day, 1, ballot["voterUserId"] as String, ballot["targetUserId"] as String?)
                }
            }
        val tied = firstRounds.map { it.context to it.dayNumber }.toSet()
        val lastRounds = (voteRepository.findByGameIdAndVoteContext(gameId, VoteContext.SHERIFF_ELECTION) +
            voteRepository.findByGameIdAndVoteContext(gameId, VoteContext.ELIMINATION))
            .map { Ballot(it.voteContext, it.dayNumber, if (it.voteContext to it.dayNumber in tied) 2 else null, it.voterUserId, it.targetUserId) }
        return (firstRounds + lastRounds)
            .filter { public(it.context, it.dayNumber) }
            .sortedWith(compareBy({ it.dayNumber }, { it.context != VoteContext.SHERIFF_ELECTION }, { it.round ?: 0 }))
    }
}
