package com.werewolf.game.action

import com.werewolf.game.GameActivityTracker

import com.werewolf.game.night.NightOrchestrator
import com.werewolf.game.GameContext
import com.werewolf.game.night.NightTurnLedger
import com.werewolf.game.phase.GamePhasePipeline
import com.werewolf.game.role.RoleHandler
import com.werewolf.game.speech.SpeechService
import com.werewolf.game.role.RoleRules
import com.werewolf.game.voting.VotingPipeline
import com.werewolf.model.ActionType
import com.werewolf.model.NightSubPhase
import com.werewolf.model.PlayerRole
import com.werewolf.service.GameContextLoader
import com.werewolf.service.GameNotFoundException
import com.werewolf.service.HostDeclareOutService
import com.werewolf.service.KnightDuelService
import com.werewolf.service.SelfDestructService
import com.werewolf.service.StompPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager

@Service
class GameActionDispatcher(
    private val handlers: List<RoleHandler>,
    private val nightOrchestrator: NightOrchestrator,
    private val nightTurnLedger: NightTurnLedger,
    private val votingPipeline: VotingPipeline,
    private val gamePhasePipeline: GamePhasePipeline,
    private val contextLoader: GameContextLoader,
    private val stompPublisher: StompPublisher,
    private val selfDestructService: SelfDestructService,
    private val knightDuelService: KnightDuelService,
    private val hostDeclareOutService: HostDeclareOutService,
    private val activityTracker: GameActivityTracker,
    private val speechService: SpeechService,
) {
    /** Routes [request]; an accepted action marks the game as active (see AbandonedGameSweep). */
    @Transactional
    fun dispatch(request: GameActionRequest): GameActionResult =
        route(request).also { if (it is GameActionResult.Success) activityTracker.touch(request.gameId) }

    private fun route(request: GameActionRequest): GameActionResult {
        val context = try {
            contextLoader.loadForUpdate(request.gameId)
        } catch (e: GameNotFoundException) {
            return GameActionResult.Rejected(e.message!!)
        }

        // Any accepted action can change who is alive or which phase it is: bring the
        // speeches back in step afterwards (see SpeechService.settle).
        return handle(request, context).also { if (it is GameActionResult.Success) speechService.settle(context.game) }
    }

    private fun handle(request: GameActionRequest, context: GameContext): GameActionResult {
        return when (request.actionType) {
            // ── Role confirmation ──────────────────────────────────────────────
            ActionType.CONFIRM_ROLE -> gamePhasePipeline.confirmRole(request, context)
            ActionType.START_NIGHT -> gamePhasePipeline.startNight(request, context)

            // ── Host phase control (DAY) ───────────────────────────────────────
            ActionType.REVEAL_NIGHT_RESULT -> gamePhasePipeline.revealNightResult(request, context)
            ActionType.DAY_ADVANCE -> gamePhasePipeline.dayAdvance(request, context)

            // ── Voting control ────────────────────────────────────────────────
            ActionType.SUBMIT_VOTE -> votingPipeline.submitVote(request, context)
            ActionType.VOTING_UNVOTE -> votingPipeline.unvote(request, context)
            ActionType.VOTING_REVEAL_TALLY -> votingPipeline.revealTally(request, context)
            ActionType.VOTING_CONTINUE -> votingPipeline.continueToNight(request, context)

            // ── Hunter + badge actions (post-elimination) ─────────────────────
            ActionType.HUNTER_SHOOT, ActionType.HUNTER_PASS -> votingPipeline.handleHunterShoot(request, context)
            ActionType.BADGE_PASS, ActionType.BADGE_DESTROY -> votingPipeline.handleBadge(request, context)

            // ── Night: werewolf ───────────────────────────────────────────────
            ActionType.WOLF_KILL, ActionType.WOLF_SKIP ->
                if (context.nightPhase?.subPhase in RoleRules.LONE_KILL_SUB_PHASES.values) {
                    // A lone wolf's kill is part of its own turn: it does not end the turn (the
                    // wolf's own action does), so the night loop is not signalled here.
                    handlers.first { it.role == PlayerRole.WEREWOLF }.handle(request, context)
                } else nightTurn(request, context, PlayerRole.WEREWOLF)

            ActionType.WOLF_SELECT -> {
                val result = handlers.first { it.role == PlayerRole.WEREWOLF }.handle(request, context)
                if (result is GameActionResult.Success) {
                    // Broadcast selection to all alive wolves (no sub-phase advance).
                    // afterCommit ordering keeps the event consistent with what
                    // /api/game/{id}/state will return on a follow-up read.
                    val aliveWolves = RoleRules.wolfTurnKillers(context.alivePlayers)
                    result.events.forEach { event ->
                        aliveWolves.forEach { wolf -> stompPublisher.sendPrivateAfterCommit(wolf.userId, event) }
                    }
                }
                result
            }

            // ── Night: seer ───────────────────────────────────────────────────
            ActionType.SEER_CHECK -> nightTurn(request, context, PlayerRole.SEER) { result ->
                // Send seer result privately AFTER commit. The frontend's
                // SeerResult handler refetches state to pick up
                // nightPhase.seerCheckedUserId / seerResultIsWerewolf — a
                // pre-commit send would let that refetch see null fields.
                result.events.forEach { stompPublisher.sendPrivateAfterCommit(request.actorUserId, it) }
            }

            ActionType.SEER_CONFIRM -> nightTurn(request, context, PlayerRole.SEER)

            // Night: witch ──────────────────────────────────────────────────
            ActionType.WITCH_ACT -> nightTurn(request, context, PlayerRole.WITCH)

            // ── Night: guard ──────────────────────────────────────────────────
            ActionType.GUARD_PROTECT, ActionType.GUARD_SKIP -> nightTurn(request, context, PlayerRole.GUARD)
            // ── Night: medium ─────────────────────────────────────────────────
            ActionType.MEDIUM_CHECK -> nightTurn(request, context, PlayerRole.MEDIUM) { result ->
                // Same after-commit private push as SEER_CHECK: the client refetches state on MediumResult.
                result.events.forEach { stompPublisher.sendPrivateAfterCommit(request.actorUserId, it) }
            }

            ActionType.MEDIUM_CONFIRM -> nightTurn(request, context, PlayerRole.MEDIUM)

            // ── Night: gravekeeper ────────────────────────────────────────────
            ActionType.GRAVEKEEPER_CONFIRM -> nightTurn(request, context, PlayerRole.GRAVEKEEPER)

            // ── Night: gargoyle ───────────────────────────────────────────────
            ActionType.GARGOYLE_CHECK, ActionType.GARGOYLE_SKIP -> nightTurn(request, context, PlayerRole.GARGOYLE) { result ->
                // Same after-commit private push as SEER_CHECK: the client refetches state on GargoyleResult.
                result.events.forEach { stompPublisher.sendPrivateAfterCommit(request.actorUserId, it) }
            }

            ActionType.GARGOYLE_CONFIRM -> nightTurn(request, context, PlayerRole.GARGOYLE)

            // ── Night: 狼美人 (no private push: the client refetches state) ────────
            ActionType.WOLF_BEAUTY_CHARM, ActionType.WOLF_BEAUTY_SKIP -> nightTurn(request, context, PlayerRole.WOLF_BEAUTY)

            // ── Night: mechanical wolf ────────────────────────────────────────
            ActionType.MECH_LEARN, ActionType.MECH_CHECK, ActionType.MECH_POISON, ActionType.MECH_PROTECT,
            ActionType.MECH_SKIP,
                -> nightTurn(request, context, PlayerRole.MECHANICAL_WOLF) { result ->
                    // After-commit private ping: the client refetches state to see what it learned or did.
                    result.events.forEach { stompPublisher.sendPrivateAfterCommit(request.actorUserId, it) }
                }

            ActionType.MECH_CONFIRM -> nightTurn(request, context, PlayerRole.MECHANICAL_WOLF)

            // ── Night: 混血兒 (no push, no broadcast: nobody learns the pick) ─────
            ActionType.MIXED_BLOOD_PICK -> nightTurn(request, context, PlayerRole.MIXED_BLOOD)

            // ── Idiot reveal (day) ────────────────────────────────────────────
            // The idiot reveals only by being voted out (VotingPipeline does it); no client sends this.
            ActionType.IDIOT_REVEAL -> GameActionResult.Rejected("The idiot is revealed only when voted out")

            // ── Sheriff election ──────────────────────────────────────────────
            ActionType.SHERIFF_CAMPAIGN, ActionType.SHERIFF_QUIT,
            ActionType.SHERIFF_START_SPEECH,
            ActionType.SHERIFF_REVEAL_RESULT, ActionType.SHERIFF_APPOINT,
            ActionType.SHERIFF_PASS, ActionType.SHERIFF_QUIT_CAMPAIGN,
            ActionType.SHERIFF_VOTE, ActionType.SHERIFF_CONFIRM_VOTE,
            ActionType.SHERIFF_ABSTAIN, ActionType.SHERIFF_END_RESULT,
            ActionType.SHERIFF_SET_SPEECH_ORDER
                -> gamePhasePipeline.handleSheriffElection(request, context)

            // ── Speeches: countdown and day order ──────────────────────────────
            ActionType.SPEECH_START, ActionType.SPEECH_PAUSE, ActionType.SPEECH_RESUME, ActionType.SPEECH_END,
            ActionType.DAY_SET_SPEECH_ORDER -> speechService.handle(request, context)

            // ── Wolf self-destruction (day action) ─────────────────────────────
            ActionType.WOLF_SELF_DESTRUCT -> selfDestructService.selfDestruct(request, context)

            // ── Knight duel (day action) ──────────────────────────────────────────
            ActionType.KNIGHT_DUEL -> knightDuelService.duel(request, context)

            // ── Host declares a player out (they left the game) ─────────────────
            ActionType.HOST_DECLARE_OUT -> hostDeclareOutService.declareOut(request, context)
            ActionType.HOST_RESUME_NIGHT -> nightOrchestrator.resumeNight(request, context)
        }
    }

    private companion object {
        /** The night sub-phase each turn-completing action belongs to. */
        val TURN_SUB_PHASE = mapOf(
            ActionType.WOLF_KILL to NightSubPhase.WEREWOLF_PICK,
            ActionType.WOLF_SKIP to NightSubPhase.WEREWOLF_PICK,
            ActionType.SEER_CHECK to NightSubPhase.SEER_PICK,
            ActionType.SEER_CONFIRM to NightSubPhase.SEER_RESULT,
            ActionType.MEDIUM_CHECK to NightSubPhase.MEDIUM_PICK,
            ActionType.MEDIUM_CONFIRM to NightSubPhase.MEDIUM_RESULT,
            ActionType.GRAVEKEEPER_CONFIRM to NightSubPhase.GRAVEKEEPER_RESULT,
            ActionType.MIXED_BLOOD_PICK to NightSubPhase.MIXED_BLOOD_PICK,
            ActionType.GARGOYLE_CHECK to NightSubPhase.GARGOYLE_PICK,
            ActionType.GARGOYLE_SKIP to NightSubPhase.GARGOYLE_PICK,
            ActionType.GARGOYLE_CONFIRM to NightSubPhase.GARGOYLE_RESULT,
            ActionType.WOLF_BEAUTY_CHARM to NightSubPhase.WOLF_BEAUTY_PICK,
            ActionType.WOLF_BEAUTY_SKIP to NightSubPhase.WOLF_BEAUTY_PICK,
            ActionType.MECH_LEARN to NightSubPhase.MECH_WOLF_PICK,
            ActionType.MECH_CHECK to NightSubPhase.MECH_WOLF_PICK,
            ActionType.MECH_POISON to NightSubPhase.MECH_WOLF_PICK,
            ActionType.MECH_PROTECT to NightSubPhase.MECH_WOLF_PICK,
            ActionType.MECH_SKIP to NightSubPhase.MECH_WOLF_PICK,
            ActionType.MECH_CONFIRM to NightSubPhase.MECH_WOLF_RESULT,
            ActionType.WITCH_ACT to NightSubPhase.WITCH_ACT,
            ActionType.GUARD_PROTECT to NightSubPhase.GUARD_PICK,
            ActionType.GUARD_SKIP to NightSubPhase.GUARD_PICK,
        )
    }

    /**
     * Runs an action that completes a night turn, at most once per turn ([NightTurnLedger]):
     * a repeat (double tap, retry, second tab) is rejected instead of signalling the night
     * loop twice. The claim is dropped if the action is rejected or its transaction rolls
     * back, so the player can retry. Only a living holder of [role] claims the turn.
     */
    private fun nightTurn(
        request: GameActionRequest,
        context: GameContext,
        role: PlayerRole,
        onSuccess: (GameActionResult.Success) -> Unit = {},
    ): GameActionResult {
        val actor = context.alivePlayerById(request.actorUserId)
        val holdsRole = actor != null && actor in RoleRules.nightTurnActors(role, context.alivePlayers)
        // Claim only the action's own turn while it is live: an out-of-turn request
        // must never hold another role's turn (the handler rejects it unclaimed).
        val turn = context.nightPhase
            ?.takeIf { holdsRole && it.subPhase == TURN_SUB_PHASE[request.actionType] }
            ?.let { it.dayNumber to it.subPhase }
        if (turn != null && !nightTurnLedger.claim(request.gameId, turn.first, turn.second))
            return GameActionResult.Rejected("This turn was already confirmed")

        val result = handlers.first { it.role == role }.handle(request, context)
        if (result !is GameActionResult.Success) {
            turn?.let { nightTurnLedger.release(request.gameId, it.first, it.second) }
            return result
        }
        if (turn != null && TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
                override fun afterCompletion(status: Int) {
                    if (status != TransactionSynchronization.STATUS_COMMITTED)
                        nightTurnLedger.release(request.gameId, turn.first, turn.second)
                }
            })
        }
        onSuccess(result)
        nightOrchestrator.submitAction(request.gameId)
        return result
    }
}
