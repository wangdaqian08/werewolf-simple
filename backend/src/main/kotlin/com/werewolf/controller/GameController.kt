package com.werewolf.controller

import com.werewolf.dto.GameActionRequestDto
import com.werewolf.dto.StartGameRequest
import com.werewolf.game.action.GameActionDispatcher
import com.werewolf.game.action.GameActionRequest
import com.werewolf.game.action.GameActionResult
import com.werewolf.game.timer.HostTimerService
import com.werewolf.service.ActionLogService
import com.werewolf.service.GameNotFoundException
import com.werewolf.service.GameNotesService
import com.werewolf.service.InsufficientCreditsException
import com.werewolf.service.NoteRejectedException
import com.werewolf.service.PerksDisabledException
import com.werewolf.service.RoomNotOpenException
import com.werewolf.service.VoteInsightService
import com.werewolf.service.GameReviewService
import com.werewolf.service.GameService
import com.werewolf.service.ReviewForbiddenException
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.http.ResponseEntity
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.*

data class TimerStartRequest(val durationSeconds: Long)
/** [dayNumber]: the day the text was written on. */
data class NoteRequest(val targetUserId: String, val text: String, val dayNumber: Int)

@RestController
@RequestMapping("/api/game")
class GameController(
    private val gameService: GameService,
    private val gameActionDispatcher: GameActionDispatcher,
    private val actionLogService: ActionLogService,
    private val hostTimerService: HostTimerService,
    private val gameReviewService: GameReviewService,
    private val gameNotesService: GameNotesService,
    private val voteInsightService: VoteInsightService,
) {
    val log: Logger = LoggerFactory.getLogger(GameController::class.java)
    @PostMapping("/start")
    fun startGame(
        @RequestBody body: StartGameRequest,
        authentication: Authentication,
    ): ResponseEntity<Map<String, Any?>> {
        val userId = authentication.principal as String
        return when (val result = gameService.startGame(userId, body.roomId)) {
            is GameActionResult.Success -> {
                log.info("action.startGame user={} room={} -> SUCCESS", userId, body.roomId)
                ResponseEntity.ok(mapOf("success" to true))
            }
            is GameActionResult.Rejected -> {
                log.warn("action.startGame user={} room={} -> REJECTED reason=\"{}\"", userId, body.roomId, result.reason)
                ResponseEntity.badRequest().body(mapOf("success" to false, "error" to result.reason))
            }
        }
    }

    @PostMapping("/action")
    fun submitAction(
        @RequestBody body: GameActionRequestDto,
        authentication: Authentication,
    ): ResponseEntity<Map<String, Any?>> {
        val userId = authentication.principal as String
        val request = GameActionRequest(
            gameId = body.gameId,
            actorUserId = userId,
            actionType = body.actionType,
            targetUserId = body.targetUserId,
            payload = body.payload ?: emptyMap(),
        )
        return when (val result = gameActionDispatcher.dispatch(request)) {
            is GameActionResult.Success -> {
                log.info(
                    "action.submit user={} game={} type={} target={} payload={} -> SUCCESS",
                    userId, body.gameId, body.actionType, body.targetUserId, body.payload,
                )
                ResponseEntity.ok(mapOf("success" to true))
            }
            is GameActionResult.Rejected -> {
                log.warn(
                    "action.submit user={} game={} type={} target={} payload={} -> REJECTED reason=\"{}\"",
                    userId, body.gameId, body.actionType, body.targetUserId, body.payload, result.reason,
                )
                ResponseEntity.badRequest().body(mapOf("success" to false, "error" to result.reason))
            }
        }
    }

    @GetMapping("/{gameId}/state")
    fun getGameState(
        @PathVariable gameId: Int,
        authentication: Authentication,
    ): ResponseEntity<Map<String, Any?>> {
        val userId = authentication.principal as String
        return ResponseEntity.ok(gameService.getGameState(gameId, userId))
    }

    @GetMapping("/{gameId}/events")
    fun getActionLog(
        @PathVariable gameId: Int,
        authentication: Authentication,
    ): ResponseEntity<Any> = try {
        ResponseEntity.ok(actionLogService.getLog(gameId, authentication.principal as String))
    } catch (e: ReviewForbiddenException) {
        ResponseEntity.status(403).body(mapOf("error" to e.message))
    }

    @GetMapping("/{gameId}/review")
    fun getReview(
        @PathVariable gameId: Int,
        authentication: Authentication,
    ): ResponseEntity<Any> {
        val userId = authentication.principal as String
        return try {
            ResponseEntity.ok(gameReviewService.getReview(gameId, userId))
        } catch (e: GameNotFoundException) {
            ResponseEntity.status(404).body(mapOf("error" to e.message))
        } catch (e: ReviewForbiddenException) {
            ResponseEntity.status(403).body(mapOf("error" to e.message))
        }
    }

    @GetMapping("/{gameId}/review/me")
    fun getPlayerReview(
        @PathVariable gameId: Int,
        authentication: Authentication,
    ): ResponseEntity<Any> {
        val userId = authentication.principal as String
        return try {
            ResponseEntity.ok(gameReviewService.getPlayerReview(gameId, userId))
        } catch (e: GameNotFoundException) {
            ResponseEntity.status(404).body(mapOf("error" to e.message))
        } catch (e: ReviewForbiddenException) {
            ResponseEntity.status(403).body(mapOf("error" to e.message))
        }
    }

    @GetMapping("/{gameId}/notes")
    fun getNotes(@PathVariable gameId: Int, authentication: Authentication): ResponseEntity<Any> =
        playerOnly { gameNotesService.list(gameId, authentication.principal as String) }

    @PutMapping("/{gameId}/notes")
    fun saveNote(
        @PathVariable gameId: Int,
        @RequestBody body: NoteRequest,
        authentication: Authentication,
    ): ResponseEntity<Any> =
        playerOnly {
            gameNotesService.save(gameId, authentication.principal as String, body.targetUserId, body.text, body.dayNumber)
        }

    @GetMapping("/{gameId}/vote-insight")
    fun getVoteInsight(@PathVariable gameId: Int, authentication: Authentication): ResponseEntity<Any> =
        playerOnly { voteInsightService.view(gameId, authentication.principal as String) }

    /** Buys 投票倾向 for this game, then returns the unlocked view. */
    @PostMapping("/{gameId}/vote-insight/unlock")
    fun unlockVoteInsight(@PathVariable gameId: Int, authentication: Authentication): ResponseEntity<Any> =
        playerOnly {
            val userId = authentication.principal as String
            voteInsightService.unlock(gameId, userId)
            voteInsightService.view(gameId, userId)
        }

    // 400 bodies carry a code the client translates; the message is English, for logs.
    private fun playerOnly(block: () -> Any): ResponseEntity<Any> = try {
        ResponseEntity.ok(block())
    } catch (e: GameNotFoundException) {
        ResponseEntity.status(404).body(mapOf("error" to e.message))
    } catch (e: ReviewForbiddenException) {
        ResponseEntity.status(403).body(mapOf("error" to e.message))
    } catch (e: RuntimeException) {
        val code = when (e) {
            is InsufficientCreditsException -> "INSUFFICIENT_CREDITS"
            is PerksDisabledException -> "PERKS_DISABLED"
            is RoomNotOpenException -> "GAME_OVER"
            is NoteRejectedException -> "NOTE_REJECTED"
            else -> throw e
        }
        ResponseEntity.badRequest().body(mapOf("error" to e.message, "code" to code))
    }

    @PostMapping("/{gameId}/timer/start")
    fun startTimer(
        @PathVariable gameId: Int,
        @RequestBody req: TimerStartRequest,
        authentication: Authentication,
    ): ResponseEntity<Map<String, Any?>> {
        val userId = authentication.principal as String
        return when (val result = hostTimerService.start(userId, gameId, req.durationSeconds)) {
            is GameActionResult.Success ->
                ResponseEntity.ok(mapOf("success" to true))
            is GameActionResult.Rejected ->
                ResponseEntity.badRequest().body(mapOf("success" to false, "error" to result.reason))
        }
    }

    @PostMapping("/{gameId}/timer/stop")
    fun stopTimer(
        @PathVariable gameId: Int,
        authentication: Authentication,
    ): ResponseEntity<Map<String, Any?>> {
        val userId = authentication.principal as String
        return when (val result = hostTimerService.stop(userId, gameId)) {
            is GameActionResult.Success ->
                ResponseEntity.ok(mapOf("success" to true))
            is GameActionResult.Rejected ->
                ResponseEntity.badRequest().body(mapOf("success" to false, "error" to result.reason))
        }
    }
}
