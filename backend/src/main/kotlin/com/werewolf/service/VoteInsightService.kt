package com.werewolf.service

import com.werewolf.model.*
import com.werewolf.repository.*
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import java.time.LocalDateTime

/**
 * 投票倾向: for one game, shows the buyer every public vote of each player, who votes with whom,
 * and who voted to exile the buyer most. Only votes that are already public.
 */
const val PERK_VOTE_INSIGHT = "VOTE_INSIGHT"

/** One public vote of a player: [targetUserId] null = abstained. */
data class InsightVote(val context: VoteContext, val dayNumber: Int, val targetUserId: String?, val votedMe: Boolean)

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
) {
    private val log = LoggerFactory.getLogger(VoteInsightService::class.java)

    fun view(gameId: Int, userId: String): VoteInsightView {
        val game = playerGame(gameId, userId)
        val owned = owns(gameId, userId)
        // A buyer keeps what they paid for, even if the perk was switched off after the purchase.
        val perk = perkFor(game)
        if (perk == null && !owned) return VoteInsightView(available = false, unlocked = false, price = null, rounds = 0)
        val public = publicVotes(game)
        val rounds = public.distinctBy { it.voteContext to it.dayNumber }.size
        if (!owned) return VoteInsightView(true, unlocked = false, price = perk?.priceCredits, rounds = rounds)
        val seat = gamePlayerRepository.findByGameId(gameId).associate { it.userId to it.seatIndex }
        return VoteInsightView(
            available = true, unlocked = true, price = perk?.priceCredits, rounds = rounds,
            votes = public.filter { it.voterUserId != userId }
                .groupBy({ it.voterUserId }) { InsightVote(it.voteContext, it.dayNumber, it.targetUserId, it.targetUserId == userId) },
            allies = allies(public, seat).filterKeys { it != userId },
            threats = public.filter { it.voteContext == VoteContext.ELIMINATION && it.targetUserId == userId }
                .groupingBy { it.voterUserId }.eachCount()
                .map { InsightThreat(it.key, it.value) }
                .sortedWith(compareByDescending<InsightThreat> { it.count }.thenBy { seat[it.userId] })
                .take(MAX_THREATS),
        )
    }

    /**
     * Charges once per player per game. A second call is a no-op. No lock and no transaction:
     * the wallet's conditional debit comes first, so nothing is readable before it is paid; then
     * the row is written, and ux_one_vote_insight_per_player rejects a parallel twin, which is
     * paid back. That index exists only on Postgres (V50).
     */
    fun unlock(gameId: Int, userId: String) {
        val game = playerGame(gameId, userId)
        if (game.endedAt != null) throw RoomNotOpenException("The game is over")
        val perk = perkFor(game) ?: throw PerksDisabledException("Vote insight is not available in this game")
        if (owns(gameId, userId)) return
        walletService.debit(userId, perk.priceCredits, CreditTxType.PERK_SPEND, gameId, note = PERK_VOTE_INSIGHT)
            ?: throw InsufficientCreditsException("Insufficient credits")
        try {
            perkActivationRepository.save(
                PerkActivation(
                    roomId = game.roomId, gameId = gameId, userId = userId, perkCode = PERK_VOTE_INSIGHT,
                    pricePaid = perk.priceCredits, triggeredAt = LocalDateTime.now(),
                ),
            )
        } catch (e: Exception) {
            // The payment bought nothing: give it back, whatever stopped the row.
            walletService.credit(userId, perk.priceCredits, CreditTxType.REFUND, gameId, note = PERK_VOTE_INSIGHT)
            // A parallel request of the same player already bought it: that one stands, this is not an error.
            // Any other refused write is reported, so the player is not left locked with no message.
            if (e is DataIntegrityViolationException && owns(gameId, userId)) return
            throw e
        }
        log.info("[perk] vote-insight game={} user={} price={}", gameId, userId, perk.priceCredits)
    }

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

    private fun owns(gameId: Int, userId: String) = perkActivationRepository.findByGameId(gameId).any {
        it.userId == userId && it.perkCode == PERK_VOTE_INSIGHT &&
            (it.status == PerkActivationStatus.ACTIVE || it.status == PerkActivationStatus.CONSUMED)
    }

    /** Per voter: the players who chose the same target in the most public votes. An abstention matches no one. */
    private fun allies(public: List<Vote>, seat: Map<String, Int>): Map<String, List<InsightAlly>> {
        val together = mutableMapOf<Pair<String, String>, Int>()
        public.filter { it.targetUserId != null }
            .groupBy { Triple(it.voteContext, it.dayNumber, it.targetUserId) }.values
            .forEach { same -> same.forEach { a -> same.forEach { b -> if (a !== b) together.merge(a.voterUserId to b.voterUserId, 1, Int::plus) } } }
        return together.entries.groupBy({ it.key.first }) { InsightAlly(it.key.second, it.value) }
            .mapValues { (_, list) ->
                list.sortedWith(compareByDescending<InsightAlly> { it.rounds }.thenBy { seat[it.userId] }).take(MAX_ALLIES)
            }
    }

    /**
     * Only votes every player has already seen, oldest first: the exile votes of earlier days, and
     * the sheriff election once its result was shown (an election cut short, e.g. by a
     * self-destruct, never shows its votes).
     */
    private fun publicVotes(game: Game): List<Vote> {
        val gameId = game.gameId ?: error("game has no id")
        val shown = sheriffElectionRepository.findByGameId(gameId).orElse(null)?.subPhase
            .let { it == ElectionSubPhase.RESULT || it == ElectionSubPhase.TIED }
        val sheriff = if (!shown) emptyList()
        else voteRepository.findByGameIdAndVoteContext(gameId, VoteContext.SHERIFF_ELECTION)
        val exile = voteRepository.findByGameIdAndVoteContext(gameId, VoteContext.ELIMINATION)
            .filter { it.dayNumber < game.dayNumber }
        return (sheriff + exile)
            .sortedWith(compareBy({ it.dayNumber }, { it.voteContext != VoteContext.SHERIFF_ELECTION }))
    }
}
