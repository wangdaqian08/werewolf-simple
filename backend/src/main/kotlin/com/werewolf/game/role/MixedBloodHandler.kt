package com.werewolf.game.role

import com.werewolf.game.GameContext
import com.werewolf.game.action.GameActionRequest
import com.werewolf.game.action.GameActionResult
import com.werewolf.model.ActionType
import com.werewolf.model.GamePhase
import com.werewolf.model.NightSubPhase
import com.werewolf.model.PlayerRole
import com.werewolf.repository.GamePlayerRepository
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component

/**
 * 混血兒 night turn: night 1 only, the first turn of the night (before the gargoyle). It must
 * pick one living player other than itself as its 榜樣 (no skip, once per game). The pick is
 * stored on its own row and returns no event: nobody is told, not even the 榜樣 (M4).
 */
@Order(-1)
@Component
class MixedBloodHandler(private val gamePlayerRepository: GamePlayerRepository) : RoleHandler {

    override val role = PlayerRole.MIXED_BLOOD

    override fun acceptedActions(phase: GamePhase, subPhase: String?): Set<ActionType> =
        if (phase == GamePhase.NIGHT && subPhase == NightSubPhase.MIXED_BLOOD_PICK.name) setOf(ActionType.MIXED_BLOOD_PICK)
        else emptySet()

    override fun nightSubPhases(): List<NightSubPhase> = listOf(NightSubPhase.MIXED_BLOOD_PICK)

    override fun handle(action: GameActionRequest, context: GameContext): GameActionResult {
        if (action.actionType != ActionType.MIXED_BLOOD_PICK)
            return GameActionResult.Rejected("Unknown mixed blood action: ${action.actionType}")
        val actor = context.playerById(action.actorUserId)
            ?: return GameActionResult.Rejected("Actor not found")
        if (actor.role != PlayerRole.MIXED_BLOOD) return GameActionResult.Rejected("Not the mixed blood")
        if (!actor.alive) return GameActionResult.Rejected("Actor is dead")

        val nightPhase = context.nightPhase
            ?: return GameActionResult.Rejected("No active night phase")
        if (nightPhase.subPhase != NightSubPhase.MIXED_BLOOD_PICK)
            return GameActionResult.Rejected("Not in MIXED_BLOOD_PICK sub-phase")
        if (nightPhase.dayNumber != 1) return GameActionResult.Rejected("The role model is chosen on night 1 only")
        if (actor.mentorUserId != null) return GameActionResult.Rejected("Role model already chosen")

        val targetId = action.targetUserId ?: return GameActionResult.Rejected("Target required")
        if (targetId == actor.userId) return GameActionResult.Rejected("Cannot choose yourself")
        context.alivePlayerById(targetId) ?: return GameActionResult.Rejected("Target not found or dead")

        actor.mentorUserId = targetId
        gamePlayerRepository.save(actor)
        return GameActionResult.Success()
    }
}
