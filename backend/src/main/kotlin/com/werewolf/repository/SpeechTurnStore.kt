package com.werewolf.repository

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component

/**
 * What a speech countdown writes when it runs out. The expiry fires from a timer, outside
 * any action, so it holds no game lock. Every write here is one SQL statement that carries
 * all its conditions: it either finds the run it expects and changes it, or changes nothing
 * (a pause, a force-end or another action was first). No transaction, no row lock.
 */
@Component
class SpeechTurnStore(private val jdbc: JdbcClient) {

    /** Stops the countdown run started at [startedAt] if it is still the live one. True if this call stopped it. */
    fun stopExpired(gameId: Int, startedAt: Long): Boolean = jdbc.sql(
        """
        UPDATE games SET timer_running = FALSE, timer_started_at = NULL
         WHERE game_id = :gameId AND timer_running = TRUE AND timer_started_at = :startedAt
        """,
    ).param("gameId", gameId).param("startedAt", startedAt).update() == 1

    /**
     * Day and PK speeches: stops that run and passes the turn from [fromIdx] to [toIdx] in
     * the same statement, if the game is still at that speaker in that phase. [newSubPhase]
     * differs from [subPhase] when the last PK speaker ends and the re-vote opens.
     */
    fun passTurnOnExpiry(
        gameId: Int, startedAt: Long, fromIdx: Int, toIdx: Int, phase: String, subPhase: String, newSubPhase: String,
    ): Boolean = jdbc.sql(
        """
        UPDATE games SET timer_running = FALSE, timer_started_at = NULL, speech_idx = :toIdx, sub_phase = :newSubPhase
         WHERE game_id = :gameId AND timer_running = TRUE AND timer_started_at = :startedAt
           AND speech_idx = :fromIdx AND phase = :phase AND sub_phase = :subPhase
        """,
    )
        .param("gameId", gameId).param("startedAt", startedAt).param("fromIdx", fromIdx).param("toIdx", toIdx)
        .param("phase", phase).param("subPhase", subPhase).param("newSubPhase", newSubPhase)
        .update() == 1

    /**
     * Sheriff campaign: passes the turn from [fromIdx] to [toIdx], or opens the vote
     * ([newSubPhase]), if the campaign is still at that speaker.
     */
    fun passSheriffTurn(electionId: Int, fromIdx: Int, toIdx: Int, subPhase: String, newSubPhase: String): Boolean = jdbc.sql(
        """
        UPDATE sheriff_elections SET current_speaker_idx = :toIdx, sub_phase = :newSubPhase
         WHERE id = :electionId AND sub_phase = :subPhase AND current_speaker_idx = :fromIdx
        """,
    )
        .param("electionId", electionId).param("fromIdx", fromIdx).param("toIdx", toIdx)
        .param("subPhase", subPhase).param("newSubPhase", newSubPhase)
        .update() == 1
}
