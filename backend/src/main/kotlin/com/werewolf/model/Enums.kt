package com.werewolf.model

enum class RoomStatus { WAITING, IN_GAME, CLOSED }

enum class ReadyStatus { NOT_READY, READY }

enum class GamePhase {
    ROLE_REVEAL,        // 角色揭示阶段
    SHERIFF_ELECTION,   // 警长选举阶段
    WAITING,            // 等待进入夜阶段
    NIGHT,              // 夜阶段
    DAY_PENDING,        // 夜结束，等待公布结果
    DAY_DISCUSSION,     // 白天讨论阶段
    DAY_VOTING,         // 白天投票阶段
    GAME_OVER           // 游戏结束
}


// isWolf = wolf camp: wakes with the wolves, seer sees "wolf", counts as a wolf for win checks.
// isGod = 神职: every good-camp role except the plain villager and the 混血兒 (the 屠边 "gods" side).
// shootsOnDeath = fires one shot when killed (not poisoned) — the shared HUNTER_SHOOT flow.
// isPackWolf = wolf camp minus the lone wolves (mechanical wolf, gargoyle): they never wake with the pack.
// learnedSkill = what a mechanical wolf gains by learning this role (NONE = nothing).
enum class PlayerRole(val isWolf: Boolean = false) {
    WEREWOLF(isWolf = true), VILLAGER, SEER, WITCH, HUNTER, GUARD, IDIOT,
    WHITE_WOLF_KING(isWolf = true), BLACK_WOLF_KING(isWolf = true), MECHANICAL_WOLF(isWolf = true), MEDIUM, KNIGHT, GRAVEKEEPER,
    GARGOYLE(isWolf = true), WOLF_BEAUTY(isWolf = true), MIXED_BLOOD;

    val isGod: Boolean get() = !isWolf && this != VILLAGER && this != MIXED_BLOOD
    val shootsOnDeath: Boolean get() = this == HUNTER || this == BLACK_WOLF_KING
    val isPackWolf: Boolean get() = isWolf && this != MECHANICAL_WOLF && this != GARGOYLE
    val learnedSkill: LearnedSkill
        get() = when (this) {
            MEDIUM -> LearnedSkill.CHECK_ROLE
            SEER -> LearnedSkill.CHECK_ALIGNMENT
            WITCH -> LearnedSkill.POISON
            GUARD -> LearnedSkill.PROTECT
            HUNTER, BLACK_WOLF_KING -> LearnedSkill.SHOOT
            else -> LearnedSkill.NONE
        }
}

enum class RolePickChoice(val perkCode: String?) {
    NONE(null), WOLF("ROLE_PICK_WOLF"), GOD("ROLE_PICK_GOD"), VILLAGER("ROLE_PICK_VILLAGER"), MIXED_BLOOD("ROLE_PICK_MIXED_BLOOD");

    fun matches(role: PlayerRole): Boolean = this != NONE && campOf(role) == this

    companion object {
        fun fromPerkCode(code: String): RolePickChoice? = entries.firstOrNull { it.perkCode != null && it.perkCode == code }
        fun campOf(role: PlayerRole): RolePickChoice = when {
            role.isWolf -> WOLF
            role == PlayerRole.MIXED_BLOOD -> MIXED_BLOOD
            role.isGod -> GOD
            else -> VILLAGER
        }
    }
}

enum class LearnedSkill { NONE, CHECK_ROLE, CHECK_ALIGNMENT, POISON, PROTECT, SHOOT }

// What the gravekeeper is told about yesterday's vote-out. NONE = nobody was voted out (always on night 1).
enum class GravekeeperResult { GOOD, WOLF, NONE }


enum class NightSubPhase {
    WAITING, MIXED_BLOOD_PICK, GARGOYLE_PICK, GARGOYLE_RESULT, WEREWOLF_PICK, WOLF_BEAUTY_PICK, MECH_WOLF_PICK, MECH_WOLF_RESULT, SEER_PICK, SEER_RESULT,
    MEDIUM_PICK, MEDIUM_RESULT, GRAVEKEEPER_RESULT, WITCH_ACT, GUARD_PICK, COMPLETE
}

enum class ElectionSubPhase { SIGNUP, SPEECH, VOTING, RESULT, TIED }

enum class CandidateStatus { RUNNING, QUIT }

enum class VoteContext { SHERIFF_ELECTION, ELIMINATION }

enum class WinnerSide { WEREWOLF, VILLAGER }

enum class DaySubPhase { RESULT_HIDDEN, RESULT_REVEALED, BADGE_HANDOVER }

// PK_SPEECH: the tied players speak in seat order; then RE_VOTING starts by itself.
enum class VotingSubPhase { VOTING, PK_SPEECH, RE_VOTING, VOTE_RESULT, BADGE_HANDOVER }

enum class WinConditionMode { CLASSIC, HARD_MODE }

enum class CreditTxType { PURCHASE, GAME_REWARD, PERK_SPEND, REFUND, ADMIN_GRANT, PURCHASE_REVERSAL, PURCHASE_REINSTATED, DISPUTE_REVERSAL }

/**
 * OWNED: a bought card, in no room. ACTIVE: chosen for a room (then bound to its game). VOID: bound, but
 * another player won the draw (or, before V52, the holder was a wolf). CONSUMED: it saved its holder.
 * RETURNED: the game ended without it saving anyone; a new OWNED row gives the card back.
 * REFUNDED: coins paid back (role picks, 本局VIP, and cards before V52).
 */
enum class PerkActivationStatus { ACTIVE, CONSUMED, VOID, REFUNDED, OWNED, RETURNED }

enum class PaymentOrderStatus {
    CREATED, COMPLETED, EXPIRED, FAILED, REFUNDED, DISPUTED, DISPUTE_LOST;

    companion object {
        // A Checkout Session stays paid after a refund or dispute, so these must never be re-fulfilled.
        val SETTLED = setOf(COMPLETED, REFUNDED, DISPUTED, DISPUTE_LOST)
    }
}

enum class PaymentEventStatus { RECEIVED, PROCESSED, FAILED }

enum class ActionType {
    // Role reveal
    CONFIRM_ROLE, START_NIGHT,

    // Day phase
    REVEAL_NIGHT_RESULT, DAY_ADVANCE,

    // Voting
    SUBMIT_VOTE, VOTING_UNVOTE, VOTING_REVEAL_TALLY, VOTING_CONTINUE,

    // Hunter + badge (post-elimination)
    HUNTER_SHOOT, HUNTER_PASS, BADGE_PASS, BADGE_DESTROY,

    // Night: werewolf (WOLF_SKIP = 空刀: the wolves kill no one tonight)
    WOLF_KILL, WOLF_SELECT, WOLF_SKIP,

    // Night: seer
    SEER_CHECK, SEER_CONFIRM,

    // Night: witch
    WITCH_ACT,

    // Night: guard
    GUARD_PROTECT, GUARD_SKIP,

    // Night: mechanical wolf (MECH_LEARN once; then the learned skill's action) and medium
    MECH_LEARN, MECH_CHECK, MECH_POISON, MECH_PROTECT, MECH_SKIP, MECH_CONFIRM,
    MEDIUM_CHECK, MEDIUM_CONFIRM,

    // Night: gravekeeper
    GRAVEKEEPER_CONFIRM,

    // Night: gargoyle (CHECK or SKIP in GARGOYLE_PICK, then CONFIRM in GARGOYLE_RESULT)
    GARGOYLE_CHECK, GARGOYLE_SKIP, GARGOYLE_CONFIRM,
    // Night: mixed blood picks a mentor (first night only)
    MIXED_BLOOD_PICK,

    // Night: wolf beauty (CHARM or SKIP in WOLF_BEAUTY_PICK)
    WOLF_BEAUTY_CHARM, WOLF_BEAUTY_SKIP,

    // Idiot reveal (day)
    IDIOT_REVEAL,

    // Sheriff election
    SHERIFF_CAMPAIGN, SHERIFF_QUIT, SHERIFF_START_SPEECH, SHERIFF_REVEAL_RESULT,
    SHERIFF_PASS, SHERIFF_QUIT_CAMPAIGN, SHERIFF_VOTE, SHERIFF_CONFIRM_VOTE, SHERIFF_ABSTAIN,
    SHERIFF_APPOINT,
    // Host picks the first speaker (targetUserId) and payload.direction = CLOCKWISE|COUNTER_CLOCKWISE
    SHERIFF_SET_SPEECH_ORDER,
    // Host dismisses the SHERIFF_ELECTION/RESULT screen and advances to
    // DAY_DISCUSSION/RESULT_HIDDEN. Replaces the old 60s auto-timer so the
    // host controls when the camera shifts off the elected sheriff back to
    // the day cadence.
    SHERIFF_END_RESULT,

    // Wolf self-destruction (day action)
    WOLF_SELF_DESTRUCT,

    // The knight's one-shot duel (day action)
    KNIGHT_DUEL,

    // Speech countdown (sheriff campaign, day discussion, PK speeches). START takes
    // payload.durationSeconds. START / PAUSE / RESUME: the current speaker or the host.
    // END (force-end, moves to the next speaker): the host only.
    SPEECH_START, SPEECH_PAUSE, SPEECH_RESUME, SPEECH_END,
    // The badge holder (or the host) picks the first day speaker (targetUserId) and
    // payload.direction = ASC|DESC by seat number; the sheriff always speaks last.
    DAY_SET_SPEECH_ORDER,

    // Host declares a player out (they had to leave the game)
    HOST_DECLARE_OUT,
    HOST_RESUME_NIGHT,
}

/** How the sheriff campaign's speaking order is decided (host's choice at room creation). */
enum class SheriffSpeechOrder {
    /** The candidates are shuffled and the first speaks at once. */
    RANDOM,
    /** The host draws the first speaker, then picks clockwise or counter-clockwise. */
    HOST_DRAW,
}
