package com.werewolf.unit.service

import com.werewolf.config.HostTimerProperties
import com.werewolf.game.DomainEvent
import com.werewolf.game.action.GameActionResult
import com.werewolf.game.timer.HostTimerService
import com.werewolf.game.timer.SpeechTimerExpired
import com.werewolf.model.Game
import com.werewolf.model.GamePhase
import com.werewolf.repository.GameRepository
import com.werewolf.service.StompPublisher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.timeout
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.context.ApplicationEventPublisher
import java.util.Optional

/**
 * The countdown clock only. Who may press what, and where, is SpeechService's job
 * (see SpeechServiceTest).
 */
@ExtendWith(MockitoExtension::class)
@org.mockito.junit.jupiter.MockitoSettings(strictness = org.mockito.quality.Strictness.LENIENT)
class HostTimerServiceTest {

    @Mock lateinit var gameRepository: GameRepository
    @Mock lateinit var stompPublisher: StompPublisher
    @Mock lateinit var events: ApplicationEventPublisher

    private lateinit var service: HostTimerService
    private lateinit var game: Game

    private val gameId = 1

    @BeforeEach
    fun setUp() {
        service = HostTimerService(
            gameRepository, stompPublisher, CoroutineScope(Dispatchers.Default), events,
            HostTimerProperties(presetsSeconds = listOf(75L, 180L), vipPresetsSeconds = listOf(180L)),
        )
        game = Game(roomId = 1, hostUserId = "host:001").also {
            val f = Game::class.java.getDeclaredField("gameId"); f.isAccessible = true; f.set(it, gameId)
            it.phase = GamePhase.DAY_DISCUSSION
        }
        whenever(gameRepository.findById(gameId)).thenReturn(Optional.of(game))
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
    }

    @AfterEach
    fun tearDown() = service.cancel(gameId) // no job may outlive its test

    private fun timerEvents(): List<DomainEvent.TimerUpdated> {
        val captor = argumentCaptor<Any>()
        verify(stompPublisher, atLeastOnce()).broadcastGame(eq(gameId), captor.capture())
        return captor.allValues.filterIsInstance<DomainEvent.TimerUpdated>()
    }

    /** Puts the game [elapsedMs] into a running [durationMs] countdown. */
    private fun running(durationMs: Long, elapsedMs: Long) {
        game.timerDurationMs = durationMs
        game.timerRunning = true
        game.timerStartedAt = System.currentTimeMillis() - elapsedMs
    }

    // ── Start ─────────────────────────────────────────────────────────────────

    @Test
    fun `start - accepts the configured presets only`() {
        assertThat(service.presetsSeconds).containsExactly(75L, 180L)
        assertThat(service.start(gameId, 60L)).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat(service.start(gameId, 0L)).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat(game.timerRunning).isFalse()
        assertThat(service.start(gameId, 75L)).isInstanceOf(GameActionResult.Success::class.java)
    }

    @Test
    fun `start - runs the clock and broadcasts the full duration`() {
        service.start(gameId, 75L)

        assertThat(game.timerRunning).isTrue()
        assertThat(game.timerDurationMs).isEqualTo(75_000L)
        assertThat(game.timerStartedAt).isNotNull()
        val event = timerEvents().single()
        assertThat(event.running).isTrue()
        assertThat(event.paused).isFalse()
        assertThat(event.remainingMs).isEqualTo(75_000L)
        assertThat(event.durationMs).isEqualTo(75_000L)
    }

    @Test
    fun `start - a second start while running is rejected (the first one wins)`() {
        service.start(gameId, 75L)
        val startedAt = game.timerStartedAt

        val second = service.start(gameId, 180L)

        assertThat(second).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat(game.timerDurationMs).isEqualTo(75_000L)
        assertThat(game.timerStartedAt).isEqualTo(startedAt)
    }

    @Test
    fun `start - rejected while paused`() {
        game.timerDurationMs = 75_000L
        game.timerPausedRemainingMs = 30_000L
        assertThat(service.start(gameId, 75L)).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat(game.timerPausedRemainingMs).isEqualTo(30_000L)
    }

    // ── Pause / resume ────────────────────────────────────────────────────────

    @Test
    fun `pause - freezes the clock and keeps what is left`() {
        running(durationMs = 75_000L, elapsedMs = 20_000L)

        assertThat(service.pause(gameId)).isInstanceOf(GameActionResult.Success::class.java)

        assertThat(game.timerRunning).isFalse()
        assertThat(game.timerPausedRemainingMs).isBetween(54_000L, 55_000L)
        val event = timerEvents().single()
        assertThat(event.running).isFalse()
        assertThat(event.paused).isTrue()
        assertThat(event.remainingMs).isBetween(54_000L, 55_000L)
    }

    @Test
    fun `pause - a second pause is rejected and does not resume (not a toggle)`() {
        running(durationMs = 75_000L, elapsedMs = 20_000L)
        service.pause(gameId)
        val left = game.timerPausedRemainingMs

        assertThat(service.pause(gameId)).isInstanceOf(GameActionResult.Rejected::class.java)

        assertThat(game.timerRunning).isFalse()
        assertThat(game.timerPausedRemainingMs).isEqualTo(left)
    }

    @Test
    fun `resume - continues from what was left`() {
        game.timerDurationMs = 75_000L
        game.timerPausedRemainingMs = 30_000L

        assertThat(service.resume(gameId)).isInstanceOf(GameActionResult.Success::class.java)

        assertThat(game.timerRunning).isTrue()
        assertThat(game.timerPausedRemainingMs).isNull()
        assertThat(service.snapshot(gameId).remainingMs).isBetween(29_000L, 30_000L)
        val event = timerEvents().single()
        assertThat(event.running).isTrue()
        assertThat(event.remainingMs).isEqualTo(30_000L)
        assertThat(event.durationMs).isEqualTo(75_000L)
    }

    @Test
    fun `resume - rejected when not paused`() {
        assertThat(service.resume(gameId)).isInstanceOf(GameActionResult.Rejected::class.java)
        running(durationMs = 75_000L, elapsedMs = 1_000L)
        assertThat(service.resume(gameId)).isInstanceOf(GameActionResult.Rejected::class.java)
    }

    // ── Cancel ────────────────────────────────────────────────────────────────

    @Test
    fun `cancel - clears a running clock and broadcasts it stopped`() {
        running(durationMs = 75_000L, elapsedMs = 5_000L)

        service.cancel(gameId)

        assertThat(game.timerRunning).isFalse()
        val event = timerEvents().single()
        assertThat(event.running).isFalse()
        assertThat(event.paused).isFalse()
        assertThat(event.remainingMs).isEqualTo(0L)
    }

    @Test
    fun `cancel - clears a paused clock`() {
        game.timerDurationMs = 75_000L
        game.timerPausedRemainingMs = 30_000L

        service.cancel(gameId)

        assertThat(game.timerPausedRemainingMs).isNull()
        assertThat(timerEvents().single().paused).isFalse()
    }

    @Test
    fun `cancel - no broadcast when nothing was on the clock`() {
        service.cancel(gameId)
        verify(stompPublisher, never()).broadcastGame(any(), any())
    }

    // ── Snapshot ──────────────────────────────────────────────────────────────

    @Test
    fun `snapshot - running, paused and idle`() {
        assertThat(service.snapshot(gameId)).extracting("running", "paused", "remainingMs").containsExactly(false, false, 0L)

        running(durationMs = 60_000L, elapsedMs = 5_000L)
        val run = service.snapshot(gameId)
        assertThat(run.running).isTrue()
        assertThat(run.remainingMs).isBetween(54_000L, 55_000L)

        service.pause(gameId)
        val paused = service.snapshot(gameId)
        assertThat(paused.running).isFalse()
        assertThat(paused.paused).isTrue()
        assertThat(paused.remainingMs).isBetween(54_000L, 55_000L)
        assertThat(paused.durationMs).isEqualTo(60_000L)
    }

    // ── Expiry and the warning cue ────────────────────────────────────────────

    @Test
    fun `expiry - publishes SpeechTimerExpired for the run that ran out`() {
        game.timerDurationMs = 75_000L
        game.timerPausedRemainingMs = 50L // resume with 50 ms left: expires at once

        service.resume(gameId)
        val startedAt = game.timerStartedAt ?: error("not started")

        verify(events, timeout(2_000)).publishEvent(SpeechTimerExpired(gameId, startedAt))
    }

    @Test
    fun `expiry - a paused clock never expires`() {
        game.timerDurationMs = 75_000L
        game.timerPausedRemainingMs = 150L
        service.resume(gameId)
        service.pause(gameId)

        Thread.sleep(400) // longer than what was left
        verify(events, never()).publishEvent(any<SpeechTimerExpired>())
    }

    @Test
    fun `warning - resuming inside the last 10 seconds does not replay the cue`() {
        game.timerDurationMs = 75_000L
        game.timerPausedRemainingMs = 100L

        service.resume(gameId)

        verify(events, timeout(2_000)).publishEvent(any<SpeechTimerExpired>())
        val captor = argumentCaptor<Any>()
        verify(stompPublisher, atLeastOnce()).broadcastGame(eq(gameId), captor.capture())
        assertThat(captor.allValues.none { it is DomainEvent.AudioSequence }).isTrue()
    }
}
