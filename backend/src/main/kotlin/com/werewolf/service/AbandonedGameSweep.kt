package com.werewolf.service

import com.werewolf.audio.AudioReplayCache
import com.werewolf.game.GameActivityTracker
import com.werewolf.game.night.NightOrchestrator
import com.werewolf.game.timer.HostTimerService
import com.werewolf.repository.GameRepository
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.LocalDateTime

/**
 * Cancels in-flight games nobody has acted in for [abandonAfterMinutes] (2 hours, owner
 * decision 2026-11-14; set in application.yml under `werewolf.games`). Before this, a game
 * the players walked away from hung until the next restart — on production that was 4–6
 * days, half of all games — holding its room and its players' perk coins. Activity = the
 * last accepted action ([GameActivityTracker]), or the game's start when there has been none.
 *
 * Each run also drops the in-memory state of games that have ended (audit #19): a normal game end
 * left its activity time, last night's kill lock and turn claims behind until the next restart.
 */
@Component
class AbandonedGameSweep(
    private val gameRepository: GameRepository,
    private val activityTracker: GameActivityTracker,
    private val gameCanceller: GameCanceller,
    private val nightOrchestrator: NightOrchestrator,
    private val hostTimerService: HostTimerService,
    private val audioReplayCache: AudioReplayCache,
    @Value("\${werewolf.games.abandon-after-minutes}") private val abandonAfterMinutes: Long,
) {
    private val log = LoggerFactory.getLogger(AbandonedGameSweep::class.java)

    @Scheduled(
        fixedDelayString = "\${werewolf.games.abandon-sweep-interval-ms}",
        initialDelayString = "\${werewolf.games.abandon-sweep-interval-ms}",
    )
    fun sweep() {
        cancelAbandoned(LocalDateTime.now())
        forgetEndedGames()
    }

    /**
     * Clears the in-memory state of every game that has ended. Only games whose committed row has
     * endedAt set are touched: a running game (endedAt null) never is, endedAt is never cleared
     * again, and game ids are never reused.
     */
    fun forgetEndedGames() {
        try {
            val ids = activityTracker.gameIds() + audioReplayCache.gameIds() + nightOrchestrator.trackedGameIds()
            if (ids.isEmpty()) return
            gameRepository.findAllById(ids).filter { it.endedAt != null }.mapNotNull { it.gameId }.forEach { gameId ->
                nightOrchestrator.cancelNightPhase(gameId)
                audioReplayCache.clear(gameId)
                activityTracker.forget(gameId)
            }
        } catch (e: Exception) {
            log.error("[abandoned-games] failed to forget ended games", e)
        }
    }

    /** Cancels every in-flight game idle for the limit at [now]; returns their ids. */
    fun cancelAbandoned(now: LocalDateTime): List<Int> {
        val limit = Duration.ofMinutes(abandonAfterMinutes)
        return gameRepository.findByEndedAtIsNull().mapNotNull { game ->
            val gameId = game.gameId ?: return@mapNotNull null
            val last = activityTracker.lastActivity(gameId) ?: game.startedAt ?: return@mapNotNull null
            if (Duration.between(last, now) < limit) return@mapNotNull null
            try {
                // Stop the in-memory jobs first so nothing advances the game while it is ended.
                nightOrchestrator.cancelNightPhase(gameId)
                hostTimerService.cancel(gameId)
                if (!gameCanceller.cancel(gameId, "abandoned")) return@mapNotNull null
                activityTracker.forget(gameId)
                log.warn("[abandoned-games] game={} cancelled: no action since {}", gameId, last)
                gameId
            } catch (e: Exception) {
                log.error("[abandoned-games] failed to cancel game $gameId", e)
                null
            }
        }
    }
}
