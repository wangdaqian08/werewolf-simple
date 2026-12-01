package com.werewolf.model

import jakarta.persistence.*

@Entity
@Table(
    name = "game_players",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_game_user", columnNames = ["game_id", "user_id"]),
        UniqueConstraint(name = "uq_game_seat", columnNames = ["game_id", "seat_index"]),
    ],
)
class GamePlayer(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Int? = null,

    @Column(name = "game_id", nullable = false)
    val gameId: Int,

    @Column(name = "user_id", nullable = false, length = 128)
    val userId: String,

    @Column(name = "seat_index", nullable = false)
    val seatIndex: Int,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    val role: PlayerRole,

    @Column(name = "is_alive", nullable = false)
    var alive: Boolean = true,

    @Column(name = "is_sheriff", nullable = false)
    var sheriff: Boolean = false,

    @Column(name = "confirmed_role", nullable = false)
    var confirmedRole: Boolean = false,

    @Column(name = "can_vote", nullable = false)
    var canVote: Boolean = true,

    @Column(name = "idiot_revealed", nullable = false)
    var idiotRevealed: Boolean = false,

    // Day the player died (NULL = survived to the end); drives wolf survival-scaled rewards
    @Column(name = "died_day")
    var diedDay: Int? = null,

    // The host declared this player out (they left the game); see HostDeclareOutService
    @Column(name = "removed_by_host", nullable = false)
    var removedByHost: Boolean = false,

    // 戰績分 this seat earned when the game was settled; 0 until then, and for cancelled games
    @Column(name = "score_earned", nullable = false)
    var scoreEarned: Int = 0,

    // 单局任务 dealt with the role (null: no task, e.g. under six players); private until the game ends
    @Enumerated(EnumType.STRING)
    @Column(name = "task_code", length = 30)
    var taskCode: GameTask? = null,

    // Judged at settlement; null until then and for cancelled games
    @Column(name = "task_done")
    var taskDone: Boolean? = null,

    // 戰績分 the task paid (0 when not done); null until judged
    @Column(name = "task_score")
    var taskScore: Int? = null,

    // Mechanical wolf only: the role it learned from its target (fixed once set)
    @Enumerated(EnumType.STRING)
    @Column(name = "learned_role", length = 20)
    var learnedRole: PlayerRole? = null,

    // Mixed blood only: the player it picked as mentor, and the camp it joined (true = wolf side)
    @Column(name = "mentor_user_id", length = 128)
    var mentorUserId: String? = null,

    @Column(name = "wolf_side")
    var wolfSide: Boolean? = null,
) {
    init {
        require(gameId > 0) { "gameId must be a valid ID, got $gameId" }
        require(userId.isNotBlank()) { "userId must not be blank" }
        require(seatIndex >= 0) { "seatIndex must be >= 0, got $seatIndex" }
    }
}
