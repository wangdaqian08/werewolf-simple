package com.werewolf.game

import com.fasterxml.jackson.annotation.JsonTypeInfo
import com.fasterxml.jackson.annotation.JsonTypeName
import com.werewolf.model.GamePhase
import com.werewolf.model.NightSubPhase
import com.werewolf.model.PlayerRole
import com.werewolf.model.WinnerSide

@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
sealed class DomainEvent {
    // subPhase is String? because it carries DaySubPhase, VotingSubPhase, ElectionSubPhase, or NightSubPhase
    @JsonTypeName("PhaseChanged")
    data class PhaseChanged(val gameId: Int, val phase: GamePhase, val subPhase: String? = null) : DomainEvent()
    @JsonTypeName("NightSubPhaseChanged")
    data class NightSubPhaseChanged(val gameId: Int, val subPhase: NightSubPhase) : DomainEvent()
    /** The night loop gave up after its automatic restarts (stalled) or the host restarted it. */
    @JsonTypeName("NightLoopStatus")
    data class NightLoopStatus(val gameId: Int, val stalled: Boolean) : DomainEvent()
    @JsonTypeName("RoleAssigned")
    data class RoleAssigned(val gameId: Int, val userId: String, val role: PlayerRole) : DomainEvent()
    @JsonTypeName("NightResult")
    data class NightResult(val gameId: Int, val kills: List<String>) : DomainEvent()
    @JsonTypeName("SeerResult")
    data class SeerResult(val gameId: Int, val checkedUserId: String, val isWerewolf: Boolean?) : DomainEvent()
    @JsonTypeName("MediumResult")
    data class MediumResult(val gameId: Int, val checkedUserId: String, val role: PlayerRole) : DomainEvent()
    // Private to the gargoyle: the exact role of the player it checked.
    @JsonTypeName("GargoyleResult")
    data class GargoyleResult(val gameId: Int, val targetUserId: String, val role: PlayerRole) : DomainEvent()
    // Ping only: the client refetches state to see what the mechanical wolf learned or did.
    @JsonTypeName("MechWolfResult")
    data class MechWolfResult(val gameId: Int) : DomainEvent()
    @JsonTypeName("VoteSubmitted")
    data class VoteSubmitted(val gameId: Int, val voterUserId: String) : DomainEvent()
    @JsonTypeName("VoteTally")
    data class VoteTally(val gameId: Int, val eliminatedUserId: String?, val tally: Map<String, Double>) : DomainEvent()
    @JsonTypeName("PlayerEliminated")
    data class PlayerEliminated(val gameId: Int, val userId: String) : DomainEvent()
    @JsonTypeName("HunterShot")
    data class HunterShot(val gameId: Int, val hunterUserId: String, val targetUserId: String) : DomainEvent()
    @JsonTypeName("BadgeHandover")
    data class BadgeHandover(val gameId: Int, val fromUserId: String, val toUserId: String?) : DomainEvent()
    @JsonTypeName("SheriffElected")
    data class SheriffElected(val gameId: Int, val sheriffUserId: String?) : DomainEvent()
    @JsonTypeName("GameOver")
    data class GameOver(val gameId: Int, val winner: WinnerSide?) : DomainEvent()
    // Per-user credit rewards granted at game end (userId → amount)
    @JsonTypeName("GameSettled")
    data class GameSettled(val gameId: Int, val rewards: Map<String, Int>) : DomainEvent()
    @JsonTypeName("RoleConfirmed")
    data class RoleConfirmed(val gameId: Int, val userId: String) : DomainEvent()
    @JsonTypeName("IdiotRevealed")
    data class IdiotRevealed(val gameId: Int, val userId: String) : DomainEvent()
    @JsonTypeName("WolfSelectionChanged")
    data class WolfSelectionChanged(val gameId: Int, val selectedTargetUserId: String) : DomainEvent()
    @JsonTypeName("AudioSequence")
    data class AudioSequence(
        val gameId: Int,
        val audioSequence: com.werewolf.model.AudioSequence
    ) : DomainEvent()

    // Night phase events (ADR-010 compliant)
    @JsonTypeName("OpenEyes")
    data class OpenEyes(
        val gameId: Int,
        val role: PlayerRole,
        val phase: GamePhase,
        val nightNumber: Int
    ) : DomainEvent()

    @JsonTypeName("CloseEyes")
    data class CloseEyes(
        val gameId: Int,
        val role: PlayerRole,
        val phase: GamePhase,
        val nightNumber: Int
    ) : DomainEvent()

    @JsonTypeName("WolfSelfDestructed")
    data class WolfSelfDestructed(
        val gameId: Int,
        val userId: String,
        val seatIndex: Int,
        val nickname: String,
    ) : DomainEvent()

    @JsonTypeName("KnightDuel")
    data class KnightDuel(
        val gameId: Int,
        val knightUserId: String,
        val knightSeatIndex: Int,
        val targetUserId: String,
        val targetSeatIndex: Int,
        val targetIsWolf: Boolean,
    ) : DomainEvent()

    @JsonTypeName("PlayerDeclaredOut")
    data class PlayerDeclaredOut(
        val gameId: Int,
        val userId: String,
        val seatIndex: Int,
        val nickname: String,
    ) : DomainEvent()

    @JsonTypeName("PlayerCharmDeath")
    data class PlayerCharmDeath(
        val gameId: Int,
        val wolfBeautyUserId: String,
        val victimUserId: String,
    ) : DomainEvent()

    @JsonTypeName("RoleAction")
    data class RoleAction(
        val gameId: Int,
        val userId: String,
        val role: PlayerRole,
        val actionType: String,
        val targets: List<String>,
        val canHeal: Boolean? = null,
        val canPoison: Boolean? = null,
        val timeoutMs: Long
    ) : DomainEvent()

    @JsonTypeName("TimerUpdated")
    data class TimerUpdated(
        val gameId: Int,
        val remainingMs: Long,
        val durationMs: Long,
        val running: Boolean,
        /** True while the countdown is frozen; remainingMs is then what is left. */
        val paused: Boolean = false,
    ) : DomainEvent()
}
