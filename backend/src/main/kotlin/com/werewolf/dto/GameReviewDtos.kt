package com.werewolf.dto

import com.werewolf.model.GameTask

import com.fasterxml.jackson.annotation.JsonTypeInfo
import com.fasterxml.jackson.annotation.JsonTypeName
import com.werewolf.model.GravekeeperResult
import com.werewolf.model.PlayerRole
import com.werewolf.model.RolePickChoice
import com.werewolf.model.WinnerSide

/** God's-eye replay (上帝视角复盘) of a finished game, every player's true role shown. */
data class GameReview(
    val winner: WinnerSide?,
    val players: List<ReviewPlayer>,
    val rounds: List<ReviewRound>,
    val rewards: List<ReviewReward>,
    /** Every 点将卡 bought, by seat; players with no card are absent. */
    val rolePicks: List<ReviewRolePick>,
    /** Every seat's 单局任务, by seat; seats dealt no task are absent. */
    val tasks: List<ReviewTask> = emptyList(),
    /** The 混血兒's camp and result; null when the game had none. */
    val mixedBloodResult: ReviewMixedBlood? = null,
)

/** [wolfSide] is the mentor's camp; [won] is null for a game with no winner. */
data class ReviewMixedBlood(val player: ReviewPlayer, val wolfSide: Boolean, val won: Boolean?)

/**
 * One seat's task; [done] and [earned] are null when the game was never settled (cancelled).
 * [score] is per night when [perNight]; [earned] is what it actually paid.
 */
data class ReviewTask(
    val player: ReviewPlayer, val task: GameTask, val score: Int, val done: Boolean?,
    val perNight: Boolean = false, val earned: Int? = null,
)

/** Credits a player earned from this game, read back from the ledger. Empty when the game was never settled. */
data class ReviewReward(val player: ReviewPlayer, val amount: Int)

data class ReviewRolePick(val player: ReviewPlayer, val choice: RolePickChoice, val tookEffect: Boolean)

data class ReviewPlayer(val userId: String, val nickname: String, val seatIndex: Int, val role: PlayerRole)

/** One day number: the night that opens it (null when not completed) and that day's events in order. */
data class ReviewRound(val day: Int, val night: ReviewNight?, val events: List<ReviewDayEvent>)

/** [seer], [mech], [medium], [witch], [guard], [gravekeeper], [gargoyle] and [wolfBeauty] are null when the role is not in the game. */
data class ReviewNight(
    val wolf: WolfTurn,
    val seer: SeerTurn?,
    val mech: MechWolfTurn?,
    val medium: MediumTurn?,
    val witch: WitchTurn?,
    val guard: GuardTurn?,
    val dawn: Dawn,
    val gravekeeper: GravekeeperTurn? = null,
    val gargoyle: GargoyleTurn? = null,
    val wolfBeauty: WolfBeautyTurn? = null,
    val mixedBlood: MixedBloodTurn? = null,
)

enum class WolfAction { KILL, SKIP, SELF_KILL }

data class WolfTurn(val actors: List<ReviewPlayer>, val action: WolfAction, val target: ReviewPlayer?)
data class SeerTurn(val actor: ReviewPlayer, val dead: Boolean, val target: ReviewPlayer?, val isWerewolf: Boolean?)
data class MediumTurn(val actor: ReviewPlayer, val dead: Boolean, val target: ReviewPlayer?, val role: PlayerRole?)
/** [exiled] = yesterday's vote-out, null when there was none; [result] is null for a dead gravekeeper. */
data class GravekeeperTurn(val actor: ReviewPlayer, val dead: Boolean, val exiled: ReviewPlayer?, val result: GravekeeperResult?)
/** [target] null = the gargoyle skipped or was dead; [role] is the exact role it was told. */
data class GargoyleTurn(val actor: ReviewPlayer, val dead: Boolean, val target: ReviewPlayer?, val role: PlayerRole?)
/** Night 1 only; [target] is the mentor with its true role, null = it never picked. */
data class MixedBloodTurn(val actor: ReviewPlayer, val target: ReviewPlayer?)
/** [target] null = no charm (night 1, a skip, or dead). */
data class WolfBeautyTurn(val actor: ReviewPlayer, val dead: Boolean, val target: ReviewPlayer?)
data class MechWolfTurn(
    val actor: ReviewPlayer, val dead: Boolean, val learned: ReviewPlayer?, val learnedRole: PlayerRole?,
    val check: ReviewPlayer?, val poison: ReviewPlayer?, val protect: ReviewPlayer?,
    /** What the check told it: [checkRole] under a learned role check, [checkIsWerewolf] under an alignment check. */
    val checkRole: PlayerRole?, val checkIsWerewolf: Boolean?,
)
data class WitchTurn(val actor: ReviewPlayer, val dead: Boolean, val antidote: ReviewPlayer?, val poison: ReviewPlayer?)
data class GuardTurn(val actor: ReviewPlayer, val dead: Boolean, val target: ReviewPlayer?)

/** CHARM = 殉情: taken along by the 狼美人. */
enum class DeathCause { WOLF, POISON, BOTH_SAVES, CHARM }
enum class SaveSource { GUARD, ANTIDOTE, PERK }

data class NightDeath(val player: ReviewPlayer, val cause: DeathCause)
data class NightSave(val player: ReviewPlayer, val by: SaveSource)
data class Dawn(val deaths: List<NightDeath>, val saved: NightSave?, val poisonSaved: NightSave? = null)

enum class VoteKind { SHERIFF, EXILE }

/** PUSH = 冲票, BUS = 倒钩 */
enum class WolfPlay { PUSH, BUS }

data class TallyEntry(val target: ReviewPlayer, val votes: Double, val voters: List<ReviewPlayer>)

@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
sealed interface ReviewDayEvent {
    /**
     * [round] 2 = PK re-vote. [result] = exiled player / sheriff, null = tie or no sheriff.
     * [appointed] = the host picked the sheriff after a tie or a vote nobody won (sheriff votes only).
     */
    @JsonTypeName("VOTE")
    data class Vote(
        val kind: VoteKind,
        val round: Int,
        val tally: List<TallyEntry>,
        val abstain: List<ReviewPlayer>,
        val result: ReviewPlayer?,
        val appointed: Boolean,
        val wolfPlay: WolfPlay?,
    ) : ReviewDayEvent

    @JsonTypeName("HUNTER_SHOT")
    data class HunterShot(val hunter: ReviewPlayer, val target: ReviewPlayer) : ReviewDayEvent

    @JsonTypeName("SELF_DESTRUCT")
    data class SelfDestruct(val player: ReviewPlayer, val taken: ReviewPlayer?) : ReviewDayEvent

    @JsonTypeName("KNIGHT_DUEL")
    data class KnightDuel(val knight: ReviewPlayer, val target: ReviewPlayer, val targetIsWolf: Boolean) : ReviewDayEvent

    @JsonTypeName("IDIOT_REVEAL")
    data class IdiotReveal(val player: ReviewPlayer) : ReviewDayEvent

    /** The host declared [player] out: they left the game. */
    @JsonTypeName("DECLARED_OUT")
    data class DeclaredOut(val player: ReviewPlayer) : ReviewDayEvent

    /** [to] null = the badge was destroyed. */
    @JsonTypeName("BADGE_HANDOVER")
    data class BadgeHandover(val from: ReviewPlayer, val to: ReviewPlayer?) : ReviewDayEvent

    /** A day 殉情: [beauty] went out and took [victim] along. A night 殉情 is a [DeathCause.CHARM] at dawn instead. */
    @JsonTypeName("CHARM_DEATH")
    data class CharmDeath(val beauty: ReviewPlayer, val victim: ReviewPlayer) : ReviewDayEvent
}
