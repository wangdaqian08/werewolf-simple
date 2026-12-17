package com.werewolf.service

import com.werewolf.model.*
import com.werewolf.repository.*
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import java.time.LocalDateTime

/** 投票记录: for one game, shows the buyer who voted for them in the votes that are already public. */
const val PERK_VOTE_INSIGHT = "VOTE_INSIGHT"

data class InsightVote(val context: VoteContext, val dayNumber: Int, val votedMe: Boolean)

/**
 * [votes] is voterUserId -> their public votes; it is null (never sent) until the caller has paid.
 * [rounds] is how many public votes there are to look at: shown to everyone, it names no voter.
 */
data class VoteInsightView(
    val available: Boolean,
    val unlocked: Boolean,
    val price: Int?,
    val rounds: Int,
    val votes: Map<String, List<InsightVote>>?,
)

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
        val perk = perkFor(game)
            ?: return VoteInsightView(available = false, unlocked = false, price = null, rounds = 0, votes = null)
        val public = publicVotes(game, userId)
        val unlocked = owns(gameId, userId)
        return VoteInsightView(
            available = true, unlocked = unlocked, price = perk.priceCredits,
            rounds = public.distinctBy { it.voteContext to it.dayNumber }.size,
            votes = if (!unlocked) null
            else public.groupBy({ it.voterUserId }) { InsightVote(it.voteContext, it.dayNumber, it.targetUserId == userId) },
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
            if (e is DataIntegrityViolationException) return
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

    /**
     * Only votes every player has already seen: the exile votes of earlier days, and the sheriff
     * election once its result was shown (an election cut short, e.g. by a self-destruct, never
     * shows its votes). The sheriff election is listed only if someone voted for [me].
     */
    private fun publicVotes(game: Game, me: String): List<Vote> {
        val gameId = game.gameId ?: error("game has no id")
        val shown = sheriffElectionRepository.findByGameId(gameId).orElse(null)?.subPhase
            .let { it == ElectionSubPhase.RESULT || it == ElectionSubPhase.TIED }
        val sheriff = if (!shown) emptyList()
        else voteRepository.findByGameIdAndVoteContext(gameId, VoteContext.SHERIFF_ELECTION)
            .takeIf { votes -> votes.any { it.targetUserId == me } }.orEmpty()
        val exile = voteRepository.findByGameIdAndVoteContext(gameId, VoteContext.ELIMINATION)
            .filter { it.dayNumber < game.dayNumber }
        return (sheriff + exile).filter { it.voterUserId != me }
            .sortedWith(compareBy({ it.dayNumber }, { it.voteContext != VoteContext.SHERIFF_ELECTION }))
    }
}
