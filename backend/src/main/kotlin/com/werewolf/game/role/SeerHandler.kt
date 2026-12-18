package com.werewolf.game.role

import com.werewolf.game.DomainEvent
import com.werewolf.game.GameContext
import com.werewolf.game.action.GameActionRequest
import com.werewolf.game.action.GameActionResult
import com.werewolf.model.ActionType
import com.werewolf.model.GamePhase
import com.werewolf.model.NightSubPhase
import com.werewolf.model.PlayerRole
import com.werewolf.repository.NightPhaseRepository
import com.werewolf.service.PerkService
import org.slf4j.LoggerFactory
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionSynchronizationManager

@Order(5)
@Component
class SeerHandler(
    private val nightPhaseRepository: NightPhaseRepository,
    private val perkService: PerkService,
) : RoleHandler {

    private val log = LoggerFactory.getLogger(SeerHandler::class.java)

    override val role = PlayerRole.SEER

    override fun acceptedActions(phase: GamePhase, subPhase: String?): Set<ActionType> = when {
        phase == GamePhase.NIGHT && subPhase == NightSubPhase.SEER_PICK.name -> setOf(ActionType.SEER_CHECK)
        phase == GamePhase.NIGHT && subPhase == NightSubPhase.SEER_RESULT.name -> setOf(ActionType.SEER_CONFIRM)
        else -> emptySet()
    }

    override fun nightSubPhases(): List<NightSubPhase> =
        listOf(NightSubPhase.SEER_PICK, NightSubPhase.SEER_RESULT)

    override fun handle(action: GameActionRequest, context: GameContext): GameActionResult {
        val actor = context.playerById(action.actorUserId)
            ?: return GameActionResult.Rejected("Actor not found")
        if (actor.role != PlayerRole.SEER) return GameActionResult.Rejected("Not the seer")
        if (!actor.alive) return GameActionResult.Rejected("Actor is dead")

        val nightPhase = context.nightPhase
            ?: return GameActionResult.Rejected("No active night phase")

        return when (action.actionType) {
            ActionType.SEER_CHECK -> {
                if (nightPhase.subPhase != NightSubPhase.SEER_PICK)
                    return GameActionResult.Rejected("Not in SEER_PICK sub-phase")

                val target = action.targetUserId
                    ?: return GameActionResult.Rejected("Target required")
                if (target == action.actorUserId)
                    return GameActionResult.Rejected("Cannot check yourself")
                val targetPlayer = context.alivePlayerById(target)
                    ?: return GameActionResult.Rejected("Target not found or dead")

                // null = blocked by 首夜免查: no answer is stored or sent.
                val blocked = nightPhase.dayNumber == 1 && target in perkService.night1CheckImmune(context.gameId)
                val isWerewolf = if (blocked) null else targetPlayer.role.isWolf
                nightPhase.seerCheckedUserId = target
                nightPhase.seerResultIsWerewolf = isWerewolf
                nightPhaseRepository.save(nightPhase)
                // Only a blocked check uses the card up (after the save: the mark clears the persistence context).
                if (blocked) perkService.markCheckImmunityTriggered(context.gameId, target)
                // [race] The HTTP write timestamp: this log line is the anchor for the
                // NightOrchestrator's [race] read/save logs. If a coroutine's
                // `read-before-save` for day N sub-phase SEER_RESULT logs seerChecked=null
                // AFTER this line logged seerChecked=<target>, the afterCommit barrier
                // failed to hold (either not installed, or @Transactional missing upstream).
                log.info(
                    "[race] SEER_CHECK wrote game={} day={} thread={} txActive={} seerChecked={} seerIsWolf={} blocked={} (tx has NOT committed yet — afterCommit is what the coroutine must wait for)",
                    context.gameId,
                    nightPhase.dayNumber,
                    Thread.currentThread().name,
                    TransactionSynchronizationManager.isActualTransactionActive(),
                    target,
                    isWerewolf,
                    blocked,
                )

                // Result is returned as an event — caller (NightOrchestrator) sends it privately
                GameActionResult.Success(
                    listOf(
                        DomainEvent.SeerResult(context.gameId, target, isWerewolf)
                    )
                )
            }

            ActionType.SEER_CONFIRM -> {
                if (nightPhase.subPhase != NightSubPhase.SEER_RESULT)
                    return GameActionResult.Rejected("Not in SEER_RESULT sub-phase")
                GameActionResult.Success()
            }

            else -> GameActionResult.Rejected("Unknown seer action: ${action.actionType}")
        }
    }
}
