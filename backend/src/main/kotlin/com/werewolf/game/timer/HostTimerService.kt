package com.werewolf.game.timer

import com.werewolf.config.HostTimerProperties
import com.werewolf.game.DomainEvent
import com.werewolf.game.action.GameActionResult
import com.werewolf.model.AudioSequence
import com.werewolf.model.Game
import com.werewolf.repository.GameRepository
import com.werewolf.service.StompPublisher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.milliseconds

data class TimerSnapshot(
    val remainingMs: Long,
    val durationMs: Long,
    val running: Boolean,
    val paused: Boolean = false,
)

/**
 * The speech countdown ran to zero. [startedAt] names the run that expired, so a
 * listener can drop an expiry that lost a race with a pause, a resume or a cancel.
 */
data class SpeechTimerExpired(val gameId: Int, val startedAt: Long)

/**
 * The speech countdown clock: start, pause, resume, cancel. It knows nothing about who
 * may press what or whose turn it is — [com.werewolf.game.speech.SpeechService] checks
 * that and is the only caller of start / pause / resume. Those calls come from player
 * commands, which GameActionDispatcher runs one at a time per game. The expiry is the
 * exception: it only publishes [SpeechTimerExpired] and writes nothing here.
 */
@Service
class HostTimerService(
    private val gameRepository: GameRepository,
    private val stompPublisher: StompPublisher,
    private val coroutineScope: CoroutineScope,
    private val events: ApplicationEventPublisher,
    hostTimerProperties: HostTimerProperties,
) {
    private val log = LoggerFactory.getLogger(HostTimerService::class.java)

    companion object {
        const val COUNTDOWN_WARNING_FILE = "countdown_warning.mp3"
        const val WARNING_LEAD_MS = 10_000L
    }

    /** Allowed countdown durations, in seconds, as configured in application.yml. */
    val presetsSeconds: List<Long> = hostTimerProperties.presetsSeconds

    /** The lengths only a VIP speaker may have; SpeechService checks who that is. */
    val vipPresetsSeconds: List<Long> = hostTimerProperties.vipPresetsSeconds

    private val expirationJobs = ConcurrentHashMap<Int, Job>()
    private val warningJobs    = ConcurrentHashMap<Int, Job>()

    /** Starts a fresh countdown. Rejected while one is running or paused: the first start wins. */
    fun start(gameId: Int, durationSeconds: Long): GameActionResult {
        if (durationSeconds !in presetsSeconds)
            return GameActionResult.Rejected("durationSeconds must be one of $presetsSeconds")
        val game = gameRepository.findById(gameId).orElse(null)
            ?: return GameActionResult.Rejected("Game not found")
        if (game.timerRunning || game.timerPausedRemainingMs != null)
            return GameActionResult.Rejected("The countdown has already started")

        val durationMs = durationSeconds * 1_000L
        game.timerDurationMs = durationMs
        run(game, durationMs)
        log.info("[HostTimerService] start game=$gameId duration=${durationMs}ms")
        return GameActionResult.Success()
    }

    /** Freezes a running countdown and keeps what is left. */
    fun pause(gameId: Int): GameActionResult {
        val game = gameRepository.findById(gameId).orElse(null)
            ?: return GameActionResult.Rejected("Game not found")
        if (!game.timerRunning) return GameActionResult.Rejected("The countdown is not running")

        val remaining = remainingMs(game)
        cancelJobs(gameId)
        game.timerRunning = false
        game.timerStartedAt = null
        game.timerPausedRemainingMs = remaining
        gameRepository.save(game)
        log.info("[HostTimerService] pause game=$gameId remaining=${remaining}ms")
        stompPublisher.broadcastGame(gameId, DomainEvent.TimerUpdated(gameId, remaining, game.timerDurationMs, false, paused = true))
        return GameActionResult.Success()
    }

    /** Continues a paused countdown from where it stopped. */
    fun resume(gameId: Int): GameActionResult {
        val game = gameRepository.findById(gameId).orElse(null)
            ?: return GameActionResult.Rejected("Game not found")
        val remaining = game.timerPausedRemainingMs
            ?: return GameActionResult.Rejected("The countdown is not paused")
        run(game, remaining)
        log.info("[HostTimerService] resume game=$gameId remaining=${remaining}ms")
        return GameActionResult.Success()
    }

    /** Clears any countdown, running or paused. No auth check — called when a speech or a phase ends. */
    fun cancel(gameId: Int) {
        val hadJobs = expirationJobs.containsKey(gameId) || warningJobs.containsKey(gameId)
        cancelJobs(gameId)

        val game = gameRepository.findById(gameId).orElse(null) ?: return
        if (game.timerRunning || game.timerPausedRemainingMs != null) {
            game.timerRunning = false
            game.timerStartedAt = null
            game.timerPausedRemainingMs = null
            gameRepository.save(game)
            log.info("[HostTimerService] cancel game=$gameId (was active)")
            stompPublisher.broadcastGame(gameId, DomainEvent.TimerUpdated(gameId, 0L, game.timerDurationMs, false))
        } else if (hadJobs) {
            log.info("[HostTimerService] cancel game=$gameId (jobs cleared, was not active)")
        }
    }

    fun snapshot(gameId: Int): TimerSnapshot {
        val game = gameRepository.findById(gameId).orElse(null)
            ?: return TimerSnapshot(0L, 0L, false)
        game.timerPausedRemainingMs?.let { return TimerSnapshot(it, game.timerDurationMs, running = false, paused = true) }
        if (!game.timerRunning || game.timerStartedAt == null) return TimerSnapshot(0L, game.timerDurationMs, false)
        return TimerSnapshot(remainingMs(game), game.timerDurationMs, true)
    }

    // ── Private helpers ────────────────────────────────────────────────────────

    private fun remainingMs(game: Game): Long =
        maxOf(0L, (game.timerStartedAt ?: 0L) + game.timerDurationMs - System.currentTimeMillis())

    /** Runs the clock with [remaining] ms left: saves, broadcasts, schedules the warning and the expiry. */
    private fun run(game: Game, remaining: Long) {
        val gameId = game.gameId ?: error("Game has no ID")
        // startedAt is back-dated so that startedAt + duration is always the deadline.
        val startedAt = System.currentTimeMillis() - (game.timerDurationMs - remaining)
        game.timerStartedAt = startedAt
        game.timerRunning = true
        game.timerPausedRemainingMs = null
        gameRepository.save(game)

        cancelJobs(gameId)
        stompPublisher.broadcastGame(gameId, DomainEvent.TimerUpdated(gameId, remaining, game.timerDurationMs, true))

        // Warning cue at T-10 s. A countdown resumed inside its last 10 s does not replay it.
        if (remaining > WARNING_LEAD_MS) {
            warningJobs[gameId] = coroutineScope.launch {
                delay((remaining - WARNING_LEAD_MS).milliseconds)
                broadcastWarningCue(gameId, startedAt)
            }
        }
        expirationJobs[gameId] = coroutineScope.launch {
            delay(remaining.milliseconds)
            expirationJobs.remove(gameId)
            log.info("[HostTimerService] expired game=$gameId")
            events.publishEvent(SpeechTimerExpired(gameId, startedAt))
        }
    }

    private fun cancelJobs(gameId: Int) {
        warningJobs.remove(gameId)?.cancel()
        expirationJobs.remove(gameId)?.cancel()
    }

    private fun broadcastWarningCue(gameId: Int, startedAt: Long) {
        val game = gameRepository.findById(gameId).orElse(null) ?: return
        if (!game.timerRunning || game.timerStartedAt != startedAt) return  // paused, stopped or restarted since
        val seq = AudioSequence(
            id          = "timer-warning-$gameId-$startedAt",
            phase       = game.phase,
            subPhase    = game.subPhase,
            audioFiles  = listOf(COUNTDOWN_WARNING_FILE),
            priority    = 0,
            timestamp   = System.currentTimeMillis(),
        )
        log.info("[HostTimerService] broadcasting warning cue game=$gameId remaining=${remainingMs(game)}ms")
        stompPublisher.broadcastGame(gameId, DomainEvent.AudioSequence(gameId, seq))
    }
}
