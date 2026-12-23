package com.werewolf.model

import jakarta.persistence.*
import org.hibernate.annotations.CreationTimestamp
import java.time.LocalDateTime

@Entity
@Table(
    name = "sheriff_elections",
    uniqueConstraints = [UniqueConstraint(name = "uq_se_game", columnNames = ["game_id"])],
)
class SheriffElection(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Int? = null,

    @Column(name = "game_id", nullable = false)
    val gameId: Int,

    @Enumerated(EnumType.STRING)
    @Column(name = "sub_phase", nullable = false, length = 10)
    var subPhase: ElectionSubPhase = ElectionSubPhase.SIGNUP,

    // Comma-separated userIds of the SPEECH candidates: seat order until the host
    // sets the speech order, then rotated to the host's start + direction
    @Column(name = "speaking_order", columnDefinition = "TEXT")
    var speakingOrder: String? = null,

    // SheriffService.NO_SPEAKER until the host sets the speech order
    @Column(name = "current_speaker_idx", nullable = false)
    var currentSpeakerIdx: Int = 0,

    // Round 2 (after a tie): comma-separated userIds of the re-vote's candidates in seat order,
    // also its speech order. Null in round 1. speakingOrder keeps the round-1 order.
    @Column(name = "pk_candidate_user_ids", columnDefinition = "TEXT")
    var pkCandidateUserIds: String? = null,

    @Column(name = "elected_sheriff_user_id", length = 128)
    var electedSheriffUserId: String? = null,

    @Column(name = "started_at", nullable = false, updatable = false)
    @CreationTimestamp
    val startedAt: LocalDateTime? = null,

    @Column(name = "completed_at")
    var completedAt: LocalDateTime? = null,
) {
    init {
        require(gameId > 0) { "gameId must be a valid ID, got $gameId" }
    }
}

/** The re-vote's candidates (round 2), or empty in round 1. */
fun SheriffElection.pkCandidates(): List<String> = pkCandidateUserIds?.split(",")?.filter { it.isNotBlank() }.orEmpty()

/** Who speaks now, in order: the campaign order in round 1, the tied candidates in round 2. */
fun SheriffElection.currentSpeechOrder(): List<String> =
    (pkCandidateUserIds ?: speakingOrder)?.split(",")?.filter { it.isNotBlank() }.orEmpty()
