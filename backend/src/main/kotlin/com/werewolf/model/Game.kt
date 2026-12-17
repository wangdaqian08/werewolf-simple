package com.werewolf.model

import jakarta.persistence.*
import org.hibernate.annotations.CreationTimestamp
import java.time.LocalDateTime

@Entity
@Table(name = "games")
class Game(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "game_id")
    val gameId: Int? = null,

    @Column(name = "room_id", nullable = false)
    val roomId: Int,

    @Column(name = "host_user_id", nullable = false, length = 128)
    val hostUserId: String,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var phase: GamePhase = GamePhase.ROLE_REVEAL,

    @Column(name = "day_number", nullable = false)
    var dayNumber: Int = 1,

    @Column(name = "sheriff_user_id", length = 128)
    var sheriffUserId: String? = null,

    @Enumerated(EnumType.STRING)
    @Column(length = 10)
    var winner: WinnerSide? = null,

    // Sub-phase for DAY (RESULT_HIDDEN, RESULT_REVEALED) and VOTING (VOTING, VOTE_RESULT, HUNTER_SHOOT, BADGE_HANDOVER).
    // NULL when phase is NIGHT or SHERIFF_ELECTION (those entities own sub-phase).
    @Column(name = "sub_phase", length = 25)
    var subPhase: String? = null,

    @Column(name = "started_at", nullable = false, updatable = false)
    @CreationTimestamp
    val startedAt: LocalDateTime? = null,

    @Column(name = "ended_at")
    var endedAt: LocalDateTime? = null,

    @Column(name = "day_skip_voting", nullable = false)
    var daySkipVoting: Boolean = false,

    // The wolf who self-destructed (自爆) this day; surfaced in the day death
    // banner. Reset to null at night-init (parallel to daySkipVoting).
    @Column(name = "self_destruct_user_id", length = 128)
    var selfDestructUserId: String? = null,

    // The player a White Wolf King took with it (same lifetime as selfDestructUserId).
    @Column(name = "self_destruct_taken_user_id", length = 128)
    var selfDestructTakenUserId: String? = null,

    // The knight's duel target (one per game) and the day it was fired. The target is
    // kept so a dueled wolf's death can be told apart from a self-destruct.
    @Column(name = "knight_duel_target_user_id", length = 128)
    var knightDuelTargetUserId: String? = null,

    @Column(name = "knight_duel_day")
    var knightDuelDay: Int? = null,

    // The dead shooter (hunter / black wolf king) who may fire now. Private: only
    // that player's state shows it. Set at the night reveal, a vote-out or a
    // chained shot; cleared by the shot or pass, or when the host moves on
    // (start of the vote, start of the night) — the unused shot is lost.
    @Column(name = "pending_shooter_user_id", length = 128)
    var pendingShooterUserId: String? = null,

    // PK re-vote (平票PK): the players tied in the day's first round, comma-separated.
    // Only they can be voted for and they cannot vote. Reset at night-init.
    @Column(name = "pk_candidate_user_ids", length = 1024)
    var pkCandidateUserIds: String? = null,

    @Column(name = "timer_started_at")
    var timerStartedAt: Long? = null,

    @Column(name = "timer_duration_ms", nullable = false)
    var timerDurationMs: Long = 0,

    @Column(name = "timer_running", nullable = false)
    var timerRunning: Boolean = false,

    // What is left of a paused speech countdown; null when it is not paused.
    @Column(name = "timer_paused_remaining_ms")
    var timerPausedRemainingMs: Long? = null,

    // Day-discussion and PK speeches: the speakers in order (comma-separated userIds) and
    // the index of the current one. speechIdx == size means every speech is done.
    // Null until the order is set. Reset at night-init. (The sheriff campaign keeps its
    // own order in SheriffElection.)
    @Column(name = "speech_order", length = 2048)
    var speechOrder: String? = null,

    @Column(name = "speech_idx")
    var speechIdx: Int? = null,

    // The day 殉情 victim, for the banner; cleared at night-init.
    @Column(name = "charm_death_user_id", length = 128)
    var charmDeathUserId: String? = null,
) {
    init {
        require(roomId > 0) { "roomId must be a valid ID, got $roomId" }
        require(hostUserId.isNotBlank()) { "hostUserId must not be blank" }
    }
}

/** The PK re-vote candidates; empty outside a PK re-vote. */
fun Game.pkCandidates(): Set<String> =
    pkCandidateUserIds?.split(',')?.filter { it.isNotBlank() }?.toSet().orEmpty()
