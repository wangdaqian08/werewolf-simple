package com.werewolf.controller

import com.werewolf.service.InsufficientCreditsException
import com.werewolf.service.PerkNotFoundException
import com.werewolf.service.PerkService
import com.werewolf.service.PerkChoiceException
import com.werewolf.service.PerkRequestInvalidException
import com.werewolf.service.PerkNotOwnedException
import com.werewolf.service.PerksDisabledException
import com.werewolf.service.PlayerNotInRoomException
import com.werewolf.service.RolePickLockedException
import com.werewolf.service.RolePickService
import com.werewolf.service.RolePickUnavailableException
import com.werewolf.service.RoomNotFoundException
import com.werewolf.service.RoomNotOpenException
import com.werewolf.model.RolePickChoice
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.ResponseEntity
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.*

data class PerkActionRequest(val roomId: Int, val perkCode: String, val requestId: String)
data class PerkChooseRequest(val roomId: Int, val perkCodes: List<String>)
data class RolePickRequest(val roomId: Int, val choice: RolePickChoice)

@RestController
class PerkController(private val perkService: PerkService, private val rolePickService: RolePickService) {

    @GetMapping("/api/perks")
    fun catalog(): ResponseEntity<Any> = ResponseEntity.ok(perkService.catalog())

    /** The caller's history; with [gameId], only the caller's rows of that game. */
    @GetMapping("/api/perks/my")
    fun myActivations(@RequestParam(required = false) gameId: Int?, authentication: Authentication): ResponseEntity<Any> {
        val userId = authentication.principal as String
        return ResponseEntity.ok(perkService.myActivations(userId, gameId))
    }

    /** The caller's cards: OWNED counts per kind, and the kinds chosen for [roomId] when given. */
    @GetMapping("/api/perks/inventory")
    fun inventory(@RequestParam(required = false) roomId: Int?, authentication: Authentication): ResponseEntity<Any> =
        ResponseEntity.ok(perkService.inventory(authentication.principal as String, roomId))

    @PostMapping("/api/room/perk/buy")
    fun buy(@RequestBody body: PerkActionRequest, authentication: Authentication): ResponseEntity<Any> =
        coded {
            val userId = authentication.principal as String
            try {
                perkService.buy(userId, body.roomId, body.perkCode, body.requestId)
            } catch (e: DataIntegrityViolationException) {
                // The same request id again: that buy went through once already, so answer as for it.
                val bought = perkService.cardBoughtWith(userId, body.requestId) ?: throw e
                if (bought != body.perkCode) throw PerkRequestInvalidException("requestId was used for $bought")
            }
            perkService.inventory(userId, body.roomId)
        }

    @PostMapping("/api/room/perk/choose")
    fun choose(@RequestBody body: PerkChooseRequest, authentication: Authentication): ResponseEntity<Any> =
        coded {
            val userId = authentication.principal as String
            perkService.choose(userId, body.roomId, body.perkCodes)
            perkService.inventory(userId, body.roomId)
        }

    @GetMapping("/api/room/{roomId}/role-pick")
    fun myRolePick(@PathVariable roomId: Int, authentication: Authentication): ResponseEntity<Any> =
        coded { rolePickService.myPick(authentication.principal as String, roomId) }

    @PostMapping("/api/room/role-pick")
    fun chooseRolePick(@RequestBody body: RolePickRequest, authentication: Authentication): ResponseEntity<Any> =
        coded { rolePickService.choose(authentication.principal as String, body.roomId, body.choice) }

    // Every domain failure is a 400 {"error": message, "code": CODE}; the client translates the code
    // (the message is English, for logs). Unparseable bodies are already 400 from Spring.
    private fun coded(block: () -> Any): ResponseEntity<Any> = try {
        ResponseEntity.ok(block())
    } catch (e: RuntimeException) {
        val code = when (e) {
            is RoomNotFoundException -> "ROOM_NOT_FOUND"
            is RoomNotOpenException -> "ROOM_NOT_OPEN"
            is PerksDisabledException -> "PERKS_DISABLED"
            is PlayerNotInRoomException -> "NOT_IN_ROOM"
            is InsufficientCreditsException -> "INSUFFICIENT_CREDITS"
            is RolePickLockedException -> "ROLE_PICK_LOCKED"
            is RolePickUnavailableException -> "ROLE_PICK_UNAVAILABLE"
            is PerkNotFoundException -> "PERK_NOT_FOUND"
            is PerkNotOwnedException -> "PERK_NOT_OWNED"
            is PerkChoiceException -> "PERK_CHOICE"
            is PerkRequestInvalidException -> "PERK_REQUEST_INVALID"
            else -> throw e
        }
        ResponseEntity.badRequest().body(mapOf("error" to e.message, "code" to code))
    }
}
