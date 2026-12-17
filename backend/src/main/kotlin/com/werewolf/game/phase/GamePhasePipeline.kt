package com.werewolf.game.phase

import com.werewolf.game.DomainEvent
import com.werewolf.game.GameContext
import com.werewolf.game.action.GameActionRequest
import com.werewolf.game.action.GameActionResult
import com.werewolf.game.night.NightOrchestrator
import com.werewolf.game.role.RoleRules
import com.werewolf.game.speech.daySpeechesDone
import com.werewolf.game.timer.HostTimerService
import com.werewolf.model.DaySubPhase
import com.werewolf.model.GamePhase
import com.werewolf.model.PlayerRole
import com.werewolf.model.VotingSubPhase
import com.werewolf.repository.GamePlayerRepository
import com.werewolf.repository.GameRepository
import com.werewolf.service.SheriffService
import com.werewolf.service.StompPublisher
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager

@Service
class GamePhasePipeline(
    private val gameRepository: GameRepository,
    private val gamePlayerRepository: GamePlayerRepository,
    private val nightPhaseRepository: com.werewolf.repository.NightPhaseRepository,
    private val stompPublisher: StompPublisher,
    private val sheriffService: SheriffService,
    private val nightOrchestrator: NightOrchestrator,
    private val actionLogService: com.werewolf.service.ActionLogService,
    private val hostTimerService: HostTimerService,
    private val dayRevealAdvancer: DayRevealAdvancer,
) {
    val log: Logger = LoggerFactory.getLogger(GamePhasePipeline::class.java)
    // ── Phase transition actions ───────────────────────────────────────────────

    /** Host: reveal the night kill result (DAY/RESULT_HIDDEN → DAY/RESULT_REVEALED). */
    @Transactional
    fun revealNightResult(request: GameActionRequest, context: GameContext): GameActionResult {
        log.info("[revealNightResult] Received request from ${request.actorUserId}")
        log.info("[revealNightResult] Current game state: phase=${context.game.phase}, subPhase=${context.game.subPhase}, dayNumber=${context.game.dayNumber}")
        
        if (request.actorUserId != context.game.hostUserId)
            return GameActionResult.Rejected("Only host can reveal night result")
        if (context.game.phase != GamePhase.DAY_DISCUSSION) {
            log.info("[revealNightResult] ERROR: Not in DAY_DISCUSSION phase, actual phase is ${context.game.phase}")
            return GameActionResult.Rejected("Not in DAY phase")
        }
        if (context.game.subPhase != DaySubPhase.RESULT_HIDDEN.name) {
            log.info("[revealNightResult] WARNING: SubPhase is ${context.game.subPhase}, not RESULT_HIDDEN. Result already revealed?")
            return GameActionResult.Rejected("Result already revealed")
        }

        // Variant B / correct ordering: kills were *computed* at end of night
        // but NOT applied — apply them now. This is the moment the deceased
        // become officially dead in DB; sheriff election (already over by
        // this point on Day 1, or never opened on Day 2+) saw them as alive.
        val nightPhase = nightPhaseRepository
            .findByGameIdAndDayNumber(context.gameId, context.game.dayNumber)
            .orElse(null)
        val pendingKills = if (nightPhase != null) {
            nightOrchestrator.computePendingKills(context.gameId, nightPhase)
        } else emptyList()
        if (pendingKills.isNotEmpty()) {
            nightOrchestrator.applyNightKills(context.gameId, pendingKills)
            actionLogService.recordNightDeaths(context.gameId, context.game.dayNumber, pendingKills)
            // Q2: a night 殉情 is logged too; the dawn list itself shows no cause.
            nightPhase?.let { RoleRules.charmVictimAtNight(it, context.players, pendingKills) }?.let { victim ->
                val beautyId = context.players.first { it.role == PlayerRole.WOLF_BEAUTY }.userId
                actionLogService.recordCharmDeath(context.gameId, context.game.dayNumber, beautyId, victim)
            }
        }

        // Now that the night deaths are applied: a wolf-killed shooter (hunter /
        // black wolf king) gets a private shot, open until the host starts the
        // vote; a dead sheriff hands over the badge, otherwise the result is
        // simply revealed. The advancer reads fresh state from the DB
        // (applyNightKills already flushed the alive flags). See DayRevealAdvancer.
        context.game.pendingShooterUserId = dayRevealAdvancer.nightShooterUserId(context.gameId)
        val nextSubPhase = dayRevealAdvancer.nextSubPhase(context.gameId)
        context.game.subPhase = nextSubPhase.name
        gameRepository.save(context.game)

        log.info("[revealNightResult] Successfully revealed night result; applied kills=$pendingKills nextSubPhase=$nextSubPhase")
        if (pendingKills.isNotEmpty()) {
            stompPublisher.broadcastGameAfterCommit(
                context.gameId,
                DomainEvent.NightResult(context.gameId, NightOrchestrator.bySeat(pendingKills, context.players))
            )
        }
        stompPublisher.broadcastGameAfterCommit(
            context.gameId,
            DomainEvent.PhaseChanged(context.gameId, GamePhase.DAY_DISCUSSION, nextSubPhase.name)
        )

        return GameActionResult.Success()
    }

    /** Host: advance day discussion to voting phase (DAY/RESULT_REVEALED → VOTING/VOTING). */
    @Transactional
    fun dayAdvance(request: GameActionRequest, context: GameContext): GameActionResult {
        log.info("[dayAdvance] Received request from ${request.actorUserId}")
        log.info("[dayAdvance] Current game state: phase=${context.game.phase}, subPhase=${context.game.subPhase}, dayNumber=${context.game.dayNumber}")
        
        if (request.actorUserId != context.game.hostUserId)
            return GameActionResult.Rejected("Only host can start the vote")
        if (context.game.phase != GamePhase.DAY_DISCUSSION) {
            log.info("[dayAdvance] ERROR: Not in DAY phase, actual phase is ${context.game.phase}")
            return GameActionResult.Rejected("Not in DAY phase")
        }
        if (context.game.subPhase != DaySubPhase.RESULT_REVEALED.name) {
            log.info("[dayAdvance] ERROR: SubPhase is not RESULT_REVEALED, actual is ${context.game.subPhase}")
            return GameActionResult.Rejected("Reveal the night result before starting the vote")
        }
        // 自爆 or a knight's winning duel ends the day with no vote; the host can only go to night.
        if (context.game.daySkipVoting)
            return GameActionResult.Rejected("Voting is skipped today: the day ends without a vote")
        if (!context.game.daySpeechesDone())
            return GameActionResult.Rejected("The vote starts after every speech is done")


        hostTimerService.cancel(context.gameId)
        context.game.pendingShooterUserId = null // an unused night-death shot is lost
        context.game.phase = GamePhase.DAY_VOTING
        context.game.subPhase = VotingSubPhase.VOTING.name
        gameRepository.save(context.game)

        log.info("[dayAdvance] Successfully advanced to VOTING phase (in-memory; not yet committed)")

        // Defer the STOMP broadcast to afterCommit so the frontend doesn't
        // observe phase=DAY_VOTING and fire a follow-up SUBMIT_VOTE before
        // the dayAdvance UPDATE has actually committed. Without this, on a
        // slow CI runner the host's SUBMIT_VOTE arrives at the backend
        // BEFORE the dayAdvance commit hits the DB; submitVote's freshly
        // loaded GameContext still sees phase=DAY_DISCUSSION and rejects
        // with "Not in voting phase" — the exact failure mode reproduced
        // in CI run 24961013601, shard 1, game-flow test 7.
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
                override fun afterCommit() {
                    log.info("[dayAdvance] afterCommit fired game=${context.gameId} → broadcasting PhaseChanged")
                    stompPublisher.broadcastGame(
                        context.gameId,
                        DomainEvent.PhaseChanged(context.gameId, GamePhase.DAY_VOTING, VotingSubPhase.VOTING.name)
                    )
                }
            })
        } else {
            stompPublisher.broadcastGame(
                context.gameId,
                DomainEvent.PhaseChanged(context.gameId, GamePhase.DAY_VOTING, VotingSubPhase.VOTING.name)
            )
        }
        return GameActionResult.Success()
    }

    /** Player confirms they have seen their role (ROLE_REVEAL phase). */
    @Transactional
    fun confirmRole(request: GameActionRequest, context: GameContext): GameActionResult {
        if (context.game.phase != GamePhase.ROLE_REVEAL)
            return GameActionResult.Rejected("Not in ROLE_REVEAL phase")

        val player = gamePlayerRepository.findByGameIdAndUserId(context.gameId, request.actorUserId)
            .orElse(null) ?: return GameActionResult.Rejected("Player not found in game")

        if (player.confirmedRole) return GameActionResult.Success() // idempotent

        player.confirmedRole = true
        gamePlayerRepository.save(player)

        stompPublisher.broadcastGameAfterCommit(context.gameId, DomainEvent.RoleConfirmed(context.gameId, request.actorUserId))

        // After everyone has confirmed, the host always drives the next step
        // by calling START_NIGHT. Sheriff election (when enabled) is now run
        // on Day 1 morning after the N1 result is revealed — see
        // [revealNightResult] for the auto-trigger.
        return GameActionResult.Success()
    }

    /** Host: start night after all roles have been confirmed. */
    @Transactional
    fun startNight(request: GameActionRequest, context: GameContext): GameActionResult {
        if (request.actorUserId != context.game.hostUserId)
            return GameActionResult.Rejected("Only the host can start the night")
        if (context.game.phase != GamePhase.ROLE_REVEAL)
            return GameActionResult.Rejected("Cannot start night from current phase")
        val allPlayers = gamePlayerRepository.findByGameId(context.gameId)
        if (!allPlayers.all { it.confirmedRole })
            return GameActionResult.Rejected("Not all players have confirmed their role")
        nightOrchestrator.initNight(context.gameId, context.game.dayNumber, withWaiting = true)
        return GameActionResult.Success()
    }

    // ── Sheriff election ───────────────────────────────────────────────────────

    @Transactional
    fun handleSheriffElection(request: GameActionRequest, context: GameContext): GameActionResult =
        sheriffService.handle(request, context)
}
