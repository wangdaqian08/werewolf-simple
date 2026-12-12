package com.werewolf.game.role

import com.werewolf.game.DomainEvent
import com.werewolf.game.GameContext
import com.werewolf.game.action.GameActionRequest
import com.werewolf.game.action.GameActionResult
import com.werewolf.model.*
import com.werewolf.repository.NightPhaseRepository
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.util.concurrent.ConcurrentHashMap

@Order(1)
@Component
class WerewolfHandler(
    private val nightPhaseRepository: NightPhaseRepository,
) : RoleHandler {

    override val role = PlayerRole.WEREWOLF

    /**
     * Tracks which games have already had a WOLF_KILL confirmed this night.
     * First WOLF_KILL wins; subsequent attempts from teammates are rejected
     * so that only one submitAction fires per WEREWOLF_PICK sub-phase.
     * Cleared by [resetKillLock] at the start of each new night, or when the
     * transaction that took it does not commit (see [lockKill]).
     */
    private val killConfirmed = ConcurrentHashMap<Int, Boolean>()

    fun lockedGameIds(): Set<Int> = killConfirmed.keys.toSet()

    /** Clear the kill lock for [gameId] so the next night allows a fresh WOLF_KILL. */
    fun resetKillLock(gameId: Int) {
        killConfirmed.remove(gameId)
    }

    /**
     * Takes the kill lock for [gameId]; false if a teammate already holds it. The lock is
     * taken now, not after commit, so two concurrent kills cannot both pass (prod game 15).
     * If this transaction does not commit, the lock is freed so the wolves can act again.
     */
    private fun lockKill(gameId: Int): Boolean {
        if (killConfirmed.putIfAbsent(gameId, true) != null) return false
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
                override fun afterCompletion(status: Int) {
                    if (status != TransactionSynchronization.STATUS_COMMITTED) resetKillLock(gameId)
                }
            })
        }
        return true
    }

    override fun acceptedActions(phase: GamePhase, subPhase: String?): Set<ActionType> = when {
        phase == GamePhase.NIGHT && subPhase == NightSubPhase.WEREWOLF_PICK.name ->
            setOf(ActionType.WOLF_KILL, ActionType.WOLF_SELECT, ActionType.WOLF_SKIP)
        // A lone wolf's kill, in its own turn (see RoleRules.isLoneKiller).
        phase == GamePhase.NIGHT && RoleRules.LONE_KILL_SUB_PHASES.values.any { it.name == subPhase } -> setOf(ActionType.WOLF_KILL)
        else -> emptySet()
    }

    override fun nightSubPhases(): List<NightSubPhase> = listOf(NightSubPhase.WEREWOLF_PICK)

    override fun handle(action: GameActionRequest, context: GameContext): GameActionResult {
        if (action.actionType !in setOf(ActionType.WOLF_KILL, ActionType.WOLF_SELECT, ActionType.WOLF_SKIP))
            return GameActionResult.Rejected("Unknown action: ${action.actionType}")

        val actor = context.playerById(action.actorUserId)
            ?: return GameActionResult.Rejected("Actor not found")
        if (!actor.role.isWolf) return GameActionResult.Rejected("Not a werewolf")
        if (!actor.alive) return GameActionResult.Rejected("Actor is dead")

        val nightPhase = context.nightPhase
            ?: return GameActionResult.Rejected("No active night phase")
        if (nightPhase.subPhase in RoleRules.LONE_KILL_SUB_PHASES.values) {
            // A lone wolf kills in its own turn: one confirmed kill, no 空刀, no shared selection.
            if (!RoleRules.isLoneKiller(actor, context.alivePlayers) ||
                RoleRules.LONE_KILL_SUB_PHASES[actor.role] != nightPhase.subPhase)
                return GameActionResult.Rejected("Only the last wolf kills, in its own turn")
            if (action.actionType != ActionType.WOLF_KILL)
                return GameActionResult.Rejected("The last wolf must kill a player tonight")
            if (nightPhase.wolfTargetUserId != null)
                return GameActionResult.Rejected("Kill already confirmed")
        } else {
            // Only the living pack kills here; a lone wolf kills in its own turn.
            if (actor !in RoleRules.wolfTurnKillers(context.alivePlayers))
                return GameActionResult.Rejected("Not a killer in the werewolf turn")
            if (nightPhase.subPhase != NightSubPhase.WEREWOLF_PICK)
                return GameActionResult.Rejected("Not in WEREWOLF_PICK sub-phase")
        }

        // Once any wolf has confirmed via WOLF_KILL, the target is locked for
        // the rest of WEREWOLF_PICK. Reject BOTH further WOLF_KILL and
        // WOLF_SELECT — the latter would silently overwrite wolfTargetUserId
        // and disagree with the first wolf's confirmed pick.
        // Regression: prod game 15 (2026-05-01) — wolf1 confirmed kill on
        // player A, wolf2 then SELECTed player B; B died, contradicting the
        // confirmation.
        if (killConfirmed.containsKey(action.gameId))
            return GameActionResult.Rejected("Kill already confirmed by teammate")

        // 空刀: no kill tonight. Clears any target a wolf had selected.
        if (action.actionType == ActionType.WOLF_SKIP) {
            if (context.room.config?.noKillAllowed != true)
                return GameActionResult.Rejected("空刀 (no kill) is not enabled in this room")
            if (!lockKill(action.gameId))
                return GameActionResult.Rejected("Kill already confirmed by teammate")
            nightPhase.wolfTargetUserId = null
            nightPhaseRepository.save(nightPhase)
            return GameActionResult.Success()
        }

        val target = action.targetUserId
            ?: return GameActionResult.Rejected("Target required")
        val targetPlayer = context.alivePlayerById(target)
            ?: return GameActionResult.Rejected("Target not found or dead")
        if (targetPlayer.role == PlayerRole.WOLF_BEAUTY)
            return GameActionResult.Rejected("The Wolf Beauty cannot be knifed")

        // Lock only a valid kill: an invalid one must not shut the wolves out.
        if (action.actionType == ActionType.WOLF_KILL && !lockKill(action.gameId))
            return GameActionResult.Rejected("Kill already confirmed by teammate")

        nightPhase.wolfTargetUserId = target
        nightPhaseRepository.save(nightPhase)

        return if (action.actionType == ActionType.WOLF_SELECT)
            GameActionResult.Success(events = listOf(DomainEvent.WolfSelectionChanged(context.gameId, target)))
        else
            GameActionResult.Success()
    }

    override fun onEliminationPending(context: GameContext, targetId: String): EliminationModifier? = null
}
