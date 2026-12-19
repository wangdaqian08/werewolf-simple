package com.werewolf.service

import com.werewolf.config.RewardProperties
import com.werewolf.dto.GameReview
import com.werewolf.dto.PlayerReview
import com.werewolf.dto.ReviewPlayer
import com.werewolf.dto.ReviewTask
import com.werewolf.model.CreditTxType
import com.werewolf.model.Game
import com.werewolf.model.GameEvent
import com.werewolf.model.GamePhase
import com.werewolf.model.GamePlayer
import com.werewolf.model.NightPhase
import com.werewolf.model.PerkActivation
import com.werewolf.model.PerkActivationStatus
import com.werewolf.model.RolePickChoice
import com.werewolf.repository.*
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

class ReviewForbiddenException(message: String) : RuntimeException(message)

@Service
class GameReviewService(
    private val gameRepository: GameRepository,
    private val gamePlayerRepository: GamePlayerRepository,
    private val roomPlayerRepository: RoomPlayerRepository,
    private val userRepository: UserRepository,
    private val nightPhaseRepository: NightPhaseRepository,
    private val gameEventRepository: GameEventRepository,
    private val perkActivationRepository: PerkActivationRepository,
    private val creditTransactionRepository: CreditTransactionRepository,
    private val rewardProperties: RewardProperties,
    private val rewardSettlementService: RewardSettlementService,
) {
    /** The rows both replays are built from, loaded once the caller has been let in. */
    private class ReviewData(
        val game: Game,
        val players: List<GamePlayer>,
        val nights: List<NightPhase>,
        val events: List<GameEvent>,
        val night1PerkSaved: Night1Immunity,
        val night1PoisonCovered: Set<String>,
        val rewards: Map<String, Int>,
        val rolePicks: Map<String, Pair<RolePickChoice, Boolean>>,
        val displayNameFor: (String) -> String,
    )

    /** Either replay lays a game bare, so both open only to the game's own players, and only once it is over. */
    private fun load(gameId: Int, userId: String): ReviewData {
        val game = gameRepository.findById(gameId).orElseThrow { GameNotFoundException(gameId) }
        val players = gamePlayerRepository.findByGameId(gameId)
        if (players.none { it.userId == userId }) throw ReviewForbiddenException("Only players of this game can see its review")
        if (game.phase != GamePhase.GAME_OVER) throw ReviewForbiddenException("The review opens when the game is over")

        val users = userRepository.findAllById(players.map { it.userId }).associateBy { it.userId }
        val roomNames = roomPlayerRepository.findByRoomId(game.roomId).associateBy { it.userId }
        // PerkService.markNight1Triggered stamps triggeredAt only when the perk was the decisive night-1 save.
        val perks = perkActivationRepository.findByGameId(gameId)
        val night1PerkSaved = night1ImmunityOf(perks.filter { it.triggeredAt != null })
        return ReviewData(
            game,
            players,
            nightPhaseRepository.findByGameId(gameId),
            gameEventRepository.findByGameIdOrderByCreatedAtAscIdAsc(gameId),
            night1PerkSaved,
            // Only 免毒 falls through to the knife: a 免死 holder never dies on night 1, so an old 免死 row must not hide a poison death.
            night1ImmunityOf(perks.filter { it.status != PerkActivationStatus.VOID && it.perkCode == PERK_NIGHT1_POISON_IMMUNITY }).poison,
            // Rewards come from the ledger, the durable record, so both replays show the same numbers.
            creditTransactionRepository.findByGameIdAndType(gameId, CreditTxType.GAME_REWARD)
                .associate { it.userId to it.amount },
            perks.mapNotNull { a -> RolePickChoice.fromPerkCode(a.perkCode)?.let { a.userId to (it to tookEffect(a)) } }.toMap(),
        ) { id -> roomNames[id]?.displayName ?: users[id]?.nickname ?: id }
    }

    /** Every role and night action, with every player's true role. */
    @Transactional(readOnly = true)
    fun getReview(gameId: Int, userId: String): GameReview = with(load(gameId, userId)) {
        GameReviewBuilder.build(game, players, nights, events, night1PerkSaved, night1PoisonCovered, rewards, rolePicks, displayNameFor)
            .copy(tasks = players.sortedBy { it.seatIndex }.mapNotNull { reviewTask(it, displayNameFor) })
    }

    private fun reviewTask(p: GamePlayer, nameOf: (String) -> String): ReviewTask? = p.taskCode?.let {
        ReviewTask(ReviewPlayer(p.userId, nameOf(p.userId), p.seatIndex, p.role), it, it.score, p.taskDone, it.perNight, p.taskScore)
    }

    /** Only what [userId] themselves knew, and only up to the moment they left the game. */
    @Transactional(readOnly = true)
    fun getPlayerReview(gameId: Int, userId: String): PlayerReview = with(load(gameId, userId)) {
        // Recomputed from the same rules settlement used, so the replay can say which
        // action earned what. A cancelled game was never settled and has nothing to show.
        val myItems = game.winner?.let { winner ->
            val me = players.first { it.userId == userId }
            RewardBreakdown.itemsFor(
                me,
                rewardSettlementService.facts(gameId, game.dayNumber, winner, players),
                rewardProperties,
            )
        }.orEmpty()
        PlayerReviewBuilder.build(
            game, players, nights, events, night1PerkSaved, userId, rewards, myItems, displayNameFor,
        ).copy(task = reviewTask(players.first { it.userId == userId }, displayNameFor))
    }
}

// A cancelled game refunds the role pick, so a stamped triggeredAt alone does not mean it took effect.
private fun tookEffect(a: PerkActivation) =
    a.status == PerkActivationStatus.CONSUMED || (a.status == PerkActivationStatus.ACTIVE && a.triggeredAt != null)
