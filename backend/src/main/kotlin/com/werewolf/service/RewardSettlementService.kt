package com.werewolf.service

import com.werewolf.config.RewardProperties
import com.werewolf.game.DomainEvent
import com.werewolf.game.role.RoleRules
import com.werewolf.model.PlayerRole
import com.werewolf.model.CreditTxType
import com.werewolf.model.VoteContext
import com.werewolf.model.WinnerSide
import com.werewolf.repository.EliminationHistoryRepository
import com.werewolf.repository.GameEventRepository
import com.werewolf.repository.GamePlayerRepository
import com.werewolf.repository.GameRepository
import com.werewolf.repository.GameSettlementRepository
import com.werewolf.repository.NightPhaseRepository
import com.werewolf.repository.SheriffElectionRepository
import com.werewolf.repository.VoteRepository
import org.slf4j.LoggerFactory
import tools.jackson.module.kotlin.jacksonObjectMapper
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional

/**
 * Credits game rewards to every player's wallet exactly once per game.
 * Called from each game-over path (VotingPipeline.endGame,
 * NightOrchestrator.resolveNightKills, SelfDestructService.selfDestruct)
 * inside the game-over transaction; the game_settlements insert-first guard
 * makes duplicate calls a no-op. Cancelled games (winner == null, e.g.
 * OrphanedGameRecovery) never get REWARDS — but perk settlement (activations
 * that did not take effect: a card comes back, a role pick or 本局VIP is
 * refunded) runs on EVERY call, including
 * cancellations, gated per-activation by PerkSettlementService.
 *
 * The amounts come from [RewardBreakdown], shared with 玩家视角复盘 so the replay
 * explains exactly what was banked: a base for the side you were on and how you
 * fared, plus a bonus per badge held and per day your exile vote found a wolf.
 */
@Service
class RewardSettlementService(
    private val gameSettlementRepository: GameSettlementRepository,
    private val gamePlayerRepository: GamePlayerRepository,
    private val gameRepository: GameRepository,
    private val walletService: WalletService,
    private val stompPublisher: StompPublisher,
    private val rewards: RewardProperties,
    private val perkSettlementService: PerkSettlementService,
    private val voteRepository: VoteRepository,
    private val sheriffElectionRepository: SheriffElectionRepository,
    private val gameEventRepository: GameEventRepository,
    private val nightPhaseRepository: NightPhaseRepository,
    private val eliminationHistoryRepository: EliminationHistoryRepository,
) {
    private val log = LoggerFactory.getLogger(RewardSettlementService::class.java)
    private val mapper = jacksonObjectMapper()

    @Transactional(propagation = Propagation.REQUIRED)
    fun settle(gameId: Int, winner: WinnerSide?) {
        // Perk settlement runs on EVERY call (including winner == null cancellations)
        // and is per-activation idempotent — independent of the game_settlements guard.
        perkSettlementService.settleForGame(gameId, cancelled = winner == null)

        if (winner == null) return
        if (gameSettlementRepository.tryInsert(gameId) == 0) {
            log.info("[settle] game={} already settled, skipping", gameId)
            return
        }

        val game = gameRepository.findById(gameId).orElse(null) ?: return
        val players = gamePlayerRepository.findByGameId(gameId)
        // The 混血兒's side is final here: stored for the stats queries, which never see the mentor.
        players.filter { it.role == PlayerRole.MIXED_BLOOD }.forEach { it.wolfSide = RoleRules.onWolfSide(it, players) }
        val facts = facts(gameId, game.dayNumber, winner, players)
        val perUser = players.associate { it.userId to RewardBreakdown.totalFor(it, facts, rewards) }

        // 戰績分 = the coin reward plus a done task's score; the task pays no coins.
        val tasks = taskFacts(gameId, game.dayNumber, winner, players, facts)
        players.forEach { p ->
            p.taskDone = p.taskCode?.let { GameTasks.isDone(it, p, tasks) }
            p.taskScore = p.taskCode?.let { GameTasks.scoreFor(it, p, tasks) }
            p.scoreEarned = (perUser[p.userId] ?: 0) + (p.taskScore ?: 0)
        }
        gamePlayerRepository.saveAll(players)

        perUser.forEach { (userId, amount) ->
            if (amount > 0) {
                walletService.credit(userId, amount, CreditTxType.GAME_REWARD, gameId = gameId)
            }
        }
        log.info("[settle] game={} winner={} rewards={}", gameId, winner, perUser)
        stompPublisher.broadcastGameAfterCommit(gameId, DomainEvent.GameSettled(gameId, perUser))
    }

    private fun taskFacts(
        gameId: Int, finalDay: Int, winner: WinnerSide,
        players: List<com.werewolf.model.GamePlayer>, reward: RewardBreakdown.Facts,
    ): GameTasks.Facts {
        val events = gameEventRepository.findByGameIdOrderByCreatedAtAscIdAsc(gameId)
        /** userId → the day of its first [type] event (NIGHT_DEATH, IDIOT_REVEAL). */
        fun dayOf(type: String): Map<String, Int> = events
            .filter { it.eventType == type && it.targetUserId != null }
            .associate { e ->
                @Suppress("UNCHECKED_CAST")
                val payload = mapper.readValue(e.message, Map::class.java) as Map<String, Any?>
                (e.targetUserId ?: "") to ((payload["dayNumber"] as? Number)?.toInt() ?: 0)
            }
        val votes = RewardBreakdown.finalVotes(voteRepository.findByGameIdAndVoteContext(gameId, VoteContext.ELIMINATION), events)
        @Suppress("UNCHECKED_CAST")
        fun payloads(type: String) = events.filter { it.eventType == type }
            .map { mapper.readValue(it.message, Map::class.java) as Map<String, Any?> }
        return GameTasks.Facts(
            winner = winner,
            finalDay = finalDay,
            roleOf = players.associate { it.userId to it.role },
            badgeHolders = reward.badgeHolders,
            wolfVoteDays = reward.wolfVoteDays,
            nights = nightPhaseRepository.findByGameId(gameId),
            nightDeathDay = dayOf("NIGHT_DEATH"),
            exiled = eliminationHistoryRepository.findByGameId(gameId).mapNotNull { it.eliminatedUserId }.toSet(),
            finalVotes = votes.votes,
            talliedDays = votes.talliedDays,
            idiotRevealDay = dayOf("IDIOT_REVEAL"),
            shots = payloads("HUNTER_SHOT").mapNotNull { p ->
                val shooter = p["hunterUserId"] as? String
                val target = p["targetUserId"] as? String
                if (shooter != null && target != null) shooter to target else null
            },
            selfDestructTakes = payloads("SELF_DESTRUCT").mapNotNull { p ->
                val wolf = p["userId"] as? String
                val taken = p["takenUserId"] as? String
                if (wolf != null && taken != null) wolf to taken else null
            }.toMap(),
            duelWins = payloads("KNIGHT_DUEL").filter { it["targetIsWolf"] == true }
                .mapNotNull { it["knightUserId"] as? String }.toSet(),
            charmDeaths = payloads("CHARM_DEATH").mapNotNull { p ->
                val beauty = p["wolfBeautyUserId"] as? String
                val victim = p["victimUserId"] as? String
                if (beauty != null && victim != null) beauty to victim else null
            }.toMap(),
        )
    }

    /** Everything the per-player amounts depend on, read once per settlement. */
    fun facts(gameId: Int, finalDay: Int, winner: WinnerSide, players: List<com.werewolf.model.GamePlayer>): RewardBreakdown.Facts {
        val roleOf = players.associate { it.userId to it.role }
        val wolfSide = players.filter { RoleRules.onWolfSide(it, players) }.map { it.userId }.toSet()
        val events = gameEventRepository.findByGameIdOrderByCreatedAtAscIdAsc(gameId)
        return RewardBreakdown.Facts(
            winner = winner,
            finalDay = finalDay,
            badgeHolders = RewardBreakdown.badgeHolders(
                sheriffElectionRepository.findByGameId(gameId).orElse(null)?.electedSheriffUserId,
                events,
            ),
            wolfVoteDays = RewardBreakdown.wolfVoteDays(
                voteRepository.findByGameIdAndVoteContext(gameId, VoteContext.ELIMINATION),
                events,
                wolfSide,
            ) { roleOf[it] },
            wolfSideUserIds = wolfSide,
        )
    }
}
