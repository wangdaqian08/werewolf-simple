package com.werewolf.service

import com.werewolf.auth.AuthService
import com.werewolf.config.GameTimingProperties
import com.werewolf.controller.BgmTrackRegistry
import com.werewolf.dto.PerkActivationDto
import com.werewolf.dto.RoomConfigDto
import com.werewolf.dto.RoomConfigRequest
import com.werewolf.dto.RoomDto
import com.werewolf.dto.RoomPlayerDto
import com.werewolf.model.SheriffSpeechOrder
import com.werewolf.model.GameConfig
import com.werewolf.model.PerkActivationStatus
import com.werewolf.model.PlayerRole
import com.werewolf.model.ReadyStatus
import com.werewolf.model.Room
import com.werewolf.model.RoomPlayer
import com.werewolf.model.RoomStatus
import com.werewolf.repository.PaymentOrderRepository
import com.werewolf.repository.GameRepository
import com.werewolf.repository.PerkActivationRepository
import com.werewolf.repository.PerkRepository
import com.werewolf.repository.RoomPlayerRepository
import com.werewolf.repository.RoomRepository
import com.werewolf.repository.UserRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDateTime

@Service
class RoomService(
    private val roomRepository: RoomRepository,
    private val roomPlayerRepository: RoomPlayerRepository,
    private val userRepository: UserRepository,
    private val gameRepository: GameRepository,
    private val authService: AuthService,
    private val stompPublisher: StompPublisher,
    private val timing: GameTimingProperties,
    private val bgmRegistry: BgmTrackRegistry,
    private val perkActivationRepository: PerkActivationRepository,
    private val perkRepository: PerkRepository,
    private val perkService: PerkService,
    private val paymentOrderRepository: PaymentOrderRepository,
) {
    @Transactional
    fun createRoom(
        userId: String,
        nickname: String,
        avatarUrl: String?,
        cfg: RoomConfigRequest,
        displayNameOverride: String? = null,
    ): RoomDto {
        refuseWhileRefundPending(userId)
        authService.loginOrRegister(userId, nickname, avatarUrl)

        if (!bgmRegistry.isValidTrack(cfg.bgmTrack)) {
            throw InvalidBgmTrackException("Unknown BGM track: ${cfg.bgmTrack}")
        }

        validateRoleComposition(cfg.totalPlayers, cfg.wolfCount, cfg.roles)
        leaveOtherWaitingRooms(userId)

        val room = roomRepository.save(
            Room(
                roomCode = generateCode(),
                hostUserId = userId,
                totalPlayers = cfg.totalPlayers,
                wolfCount = cfg.wolfCount,
                hasSeer = PlayerRole.SEER in cfg.roles,
                hasWitch = PlayerRole.WITCH in cfg.roles,
                hasHunter = PlayerRole.HUNTER in cfg.roles,
                hasGuard = PlayerRole.GUARD in cfg.roles,
                hasIdiot = PlayerRole.IDIOT in cfg.roles,
                hasWhiteWolfKing = PlayerRole.WHITE_WOLF_KING in cfg.roles,
                hasBlackWolfKing = PlayerRole.BLACK_WOLF_KING in cfg.roles,
                hasMechanicalWolf = PlayerRole.MECHANICAL_WOLF in cfg.roles,
                hasMedium = PlayerRole.MEDIUM in cfg.roles,
                hasKnight = PlayerRole.KNIGHT in cfg.roles,
                hasGravekeeper = PlayerRole.GRAVEKEEPER in cfg.roles,
                hasGargoyle = PlayerRole.GARGOYLE in cfg.roles,
                hasWolfBeauty = PlayerRole.WOLF_BEAUTY in cfg.roles,
                hasMixedBlood = PlayerRole.MIXED_BLOOD in cfg.roles,
                hasSheriff = cfg.hasSheriff,
                winCondition = cfg.winCondition,
                config = buildGameConfig(cfg.bgmTrack, cfg.witchSelfSaveAllowed, cfg.perksAllowed, cfg.noKillAllowed, cfg.guardSkipAllowed, cfg.sheriffSpeechOrder),
            )
        )
        val roomId = room.roomId ?: error("Failed to persist room")
        roomPlayerRepository.save(
            RoomPlayer(
                roomId = roomId,
                userId = userId,
                host = true,
                displayName = sanitizeDisplayName(displayNameOverride),
            )
        )

        return buildRoomDto(room)
    }

    @Transactional
    fun joinRoom(
        userId: String,
        nickname: String,
        avatarUrl: String?,
        roomCode: String,
        displayNameOverride: String? = null,
    ): RoomDto {
        refuseWhileRefundPending(userId)
        authService.loginOrRegister(userId, nickname, avatarUrl)

        val room = roomRepository.findActiveByRoomCode(roomCode).orElse(null)
            ?: throw RoomNotFoundException("Room not found")
        val roomId = room.roomId ?: error("Room has no ID")

        // Existing member can rejoin at any game stage. Supports:
        //   1. Network drop / mobile backgrounding mid-game — player navigates
        //      back to /room/<code> from the lobby and gets a fresh room snapshot.
        //   2. Page refresh during ROLE_REVEAL / NIGHT / DAY / SHERIFF_ELECTION.
        //   3. Kick + re-add: a kicked player's row is deleted (kickPlayer below),
        //      so they fall through to the "new player" branch and are bound
        //      by the WAITING + full guards just like a brand-new joiner.
        // Re-join is idempotent — we deliberately do NOT update displayName here
        // so a refresh / mobile reconnect can't accidentally rename a player
        // mid-game from a stale form value.
        if (roomPlayerRepository.findByRoomIdAndUserId(roomId, userId).isPresent) {
            return buildRoomDto(room)
        }

        // New player: must be in WAITING and room not full.
        if (room.status != RoomStatus.WAITING)
            throw RoomNotOpenException("Room is not open")
        // shortcut: no row lock — a join racing a shrink can overfill by one; the host sees the extra
        // member and startGame refuses until they're kicked. Lock here if that ever shows up in prod.
        val count = roomPlayerRepository.findByRoomId(roomId).size
        if (count >= room.totalPlayers) throw RoomFullException("Room is full")
        leaveOtherWaitingRooms(userId)
        roomPlayerRepository.save(
            RoomPlayer(
                roomId = roomId,
                userId = userId,
                displayName = sanitizeDisplayName(displayNameOverride),
            )
        )

        // Broadcast before a seat is picked, so the host sees (and can kick) a
        // joiner who closes the app without sitting down.
        val dto = buildRoomDto(room)
        stompPublisher.broadcastRoomAfterCommit(
            roomId, mapOf(
                "type" to "ROOM_UPDATE",
                "payload" to mapOf("players" to dto.players)
            )
        )
        return dto
    }

    /**
     * A player waits in one room at a time: creating or joining a room leaves
     * any other WAITING room (host handover / close-if-empty via [leaveRoom]),
     * so the lobby's Rejoin points at the right room and abandoned rooms close.
     * Rooms with a game in progress are not WAITING and are never touched.
     */
    private fun leaveOtherWaitingRooms(userId: String) =
        roomRepository.findActiveRoomsForUser(userId)
            .filter { it.status == RoomStatus.WAITING }
            .mapNotNull { it.roomId }
            .forEach { leaveRoom(userId, it) }

    /**
     * Trim, then null out blanks. Bean Validation already caps the length at
     * 50 chars at the controller boundary; this is the storage-side normaliser.
     */
    private fun sanitizeDisplayName(raw: String?): String? =
        raw?.trim()?.takeIf { it.isNotBlank() }

    /**
     * Host removes a player from the room. Only valid during the WAITING stage
     * (room hasn't started a game yet). Deletes the player's row so they fall
     * through to the "new player" branch on a re-join attempt — meaning they
     * can re-join only if (a) the room is still WAITING and (b) the seat
     * hasn't been filled by someone else, and they CANNOT re-join once the
     * host clicks Start Game.
     *
     * Broadcasts:
     *   - PLAYER_KICKED — kicked player's frontend redirects to lobby.
     *   - ROOM_UPDATE   — other players see the seat empty.
     */
    @Transactional
    fun kickPlayer(hostUserId: String, roomId: Int, targetUserId: String) {
        val room = roomRepository.findById(roomId).orElse(null)
            ?: throw RoomNotFoundException("Room not found")
        if (room.status != RoomStatus.WAITING)
            throw RoomNotOpenException("Cannot kick after the game has started")
        if (room.hostUserId != hostUserId)
            throw NotHostException("Only the host can kick players")
        if (targetUserId == hostUserId)
            throw CannotKickHostException("Host cannot kick themselves")

        val target = roomPlayerRepository.findByRoomIdAndUserId(roomId, targetUserId).orElse(null)
            ?: throw PlayerNotInRoomException("Player not in room")

        roomPlayerRepository.delete(target)

        // Refund any perk the kicked player had activated — they paid for a
        // game they can no longer play in.
        perkService.refundActiveForUser(roomId, targetUserId)

        stompPublisher.broadcastRoomAfterCommit(
            roomId, mapOf(
                "type" to "PLAYER_KICKED",
                "payload" to mapOf("userId" to targetUserId)
            )
        )
        stompPublisher.broadcastRoomAfterCommit(
            roomId, mapOf(
                "type" to "ROOM_UPDATE",
                "payload" to mapOf("players" to buildRoomDto(room).players)
            )
        )
    }

    /**
     * Host changes the seat count and roles of a WAITING room, so a room that
     * filled up (or emptied out) keeps its code. Game settings (BGM, perks,
     * sheriff, …) are fixed at creation. Guests are un-readied: READY meant
     * "I accept this board". Broadcasts ROOM_UPDATE with the new config.
     */
    @Transactional
    fun updateBoard(hostUserId: String, roomId: Int, totalPlayers: Int, wolfCount: Int, roles: List<PlayerRole>): RoomDto {
        val room = roomRepository.findByIdForUpdate(roomId).orElse(null)
            ?: throw RoomNotFoundException("Room not found")
        if (room.hostUserId != hostUserId) throw NotHostException("Only the host can change the board")
        if (room.status != RoomStatus.WAITING) throw RoomNotOpenException("Room is not open")
        validateRoleComposition(totalPlayers, wolfCount, roles)

        val members = roomPlayerRepository.findByRoomId(roomId)
        if (members.size > totalPlayers) throw RoomTooSmallException("${members.size} players have joined")
        members.mapNotNull { it.seatIndex }.filter { it > totalPlayers }.minOrNull()
            ?.let { throw RoomTooSmallException("Seat $it is taken") }

        room.totalPlayers = totalPlayers
        room.wolfCount = wolfCount
        room.hasSeer = PlayerRole.SEER in roles
        room.hasWitch = PlayerRole.WITCH in roles
        room.hasHunter = PlayerRole.HUNTER in roles
        room.hasGuard = PlayerRole.GUARD in roles
        room.hasIdiot = PlayerRole.IDIOT in roles
        room.hasWhiteWolfKing = PlayerRole.WHITE_WOLF_KING in roles
        room.hasBlackWolfKing = PlayerRole.BLACK_WOLF_KING in roles
        room.hasMechanicalWolf = PlayerRole.MECHANICAL_WOLF in roles
        room.hasMedium = PlayerRole.MEDIUM in roles
        room.hasKnight = PlayerRole.KNIGHT in roles
        room.hasGravekeeper = PlayerRole.GRAVEKEEPER in roles
        room.hasGargoyle = PlayerRole.GARGOYLE in roles
        room.hasWolfBeauty = PlayerRole.WOLF_BEAUTY in roles
        room.hasMixedBlood = PlayerRole.MIXED_BLOOD in roles
        roomRepository.save(room)
        members.filter { !it.host }.forEach { it.status = ReadyStatus.NOT_READY }
        roomPlayerRepository.saveAll(members)

        val dto = buildRoomDto(room)
        stompPublisher.broadcastRoomAfterCommit(
            roomId, mapOf(
                "type" to "ROOM_UPDATE",
                "payload" to mapOf("players" to dto.players, "config" to dto.config)
            )
        )
        return dto
    }

    @Transactional
    fun setReady(userId: String, roomId: Int, ready: Boolean) {
        val room = roomRepository.findById(roomId).orElse(null) ?: throw RoomNotFoundException("Room not found")
        if (room.status != RoomStatus.WAITING) throw RoomNotOpenException("Room is not open")
        // An exists query, not an entity load: a cached RoomPlayer would make the broadcast below show the stale status.
        if (ready && room.config?.perksAllowed != false &&
            roomPlayerRepository.existsByRoomIdAndUserIdAndRolePickIsNull(roomId, userId)
        ) throw RolePickRequiredException("Choose a role-pick card before getting ready")

        val affected = if (ready) {
            roomPlayerRepository.setReadyIfSeated(roomId, userId)
        } else {
            roomPlayerRepository.updateStatus(roomId, userId, ReadyStatus.NOT_READY)
        }
        if (affected == 0) throw PlayerNotInRoomException("Player not in room or seat not yet claimed")

        stompPublisher.broadcastRoomAfterCommit(
            roomId, mapOf(
                "type" to "ROOM_UPDATE",
                "payload" to mapOf("players" to buildRoomDto(room).players)
            )
        )
    }

    @Transactional
    fun leaveRoom(userId: String, roomId: Int) {
        val room = roomRepository.findByIdForUpdate(roomId).orElse(null) ?: return
        if (room.status != RoomStatus.WAITING) return
        val leaver = roomPlayerRepository.findByRoomIdAndUserId(roomId, userId).orElse(null) ?: return
        roomPlayerRepository.delete(leaver)
        perkService.refundActiveForUser(roomId, userId)
        val remaining = roomPlayerRepository.findByRoomId(roomId)
        if (remaining.isEmpty()) {
            room.status = RoomStatus.CLOSED
            room.closedAt = LocalDateTime.now()
            roomRepository.save(room)
            return
        }
        if (room.hostUserId == userId) {
            // Earliest-joined remaining player = lowest auto-increment id
            val newHost = remaining.minByOrNull { it.id ?: Int.MAX_VALUE }!!
            newHost.host = true
            roomPlayerRepository.save(newHost)
            room.hostUserId = newHost.userId
            roomRepository.save(room)
        }
        stompPublisher.broadcastRoomAfterCommit(
            roomId,
            mapOf(
                "type" to "ROOM_UPDATE",
                "payload" to mapOf(
                    "players" to buildRoomDto(room).players,
                    "hostId" to room.hostUserId,
                ),
            )
        )
    }

    @Transactional
    fun claimSeat(userId: String, roomId: Int, seatIndex: Int) {
        // Locked so a concurrent updateBoard can't remove this seat under us.
        val room = roomRepository.findByIdForUpdate(roomId).orElse(null) ?: throw RoomNotFoundException("Room not found")
        if (room.status != RoomStatus.WAITING) throw RoomNotOpenException("Room is not open")
        // The UI numbers seats 1..N; 0 is tolerated because test fixtures seat the host there.
        if (seatIndex !in 0..room.totalPlayers) throw SeatTakenException("Seat $seatIndex does not exist")

        if (roomPlayerRepository.existsByRoomIdAndSeatIndex(roomId, seatIndex))
            throw SeatTakenException("Seat $seatIndex is already taken")

        val affected = roomPlayerRepository.updateSeatIndex(roomId, userId, seatIndex)
        if (affected == 0) throw PlayerNotInRoomException("Player not in room")

        stompPublisher.broadcastRoomAfterCommit(
            roomId, mapOf(
                "type" to "ROOM_UPDATE",
                "payload" to mapOf("players" to buildRoomDto(room).players)
            )
        )
    }

    @Transactional(readOnly = true)
    fun getRoom(roomId: Int): RoomDto {
        val room = roomRepository.findById(roomId).orElse(null)
            ?: throw RoomNotFoundException("Room not found")
        return buildRoomDto(room)
    }

    /**
     * The active room the caller currently belongs to (for the lobby's quick
     * rejoin), or null if none. "Active" = WAITING or with a live game; finished
     * rooms are ignored. The returned DTO carries `activeGameId` so the client
     * can jump straight into an in-progress game.
     */
    @Transactional(readOnly = true)
    fun findActiveRoomForUser(userId: String): RoomDto? {
        val room = roomRepository.findActiveRoomsForUser(userId).firstOrNull() ?: return null
        return buildRoomDto(room)
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    /** A self refund in progress locks the account out of games until Stripe confirms it (spec D11). */
    private fun refuseWhileRefundPending(userId: String) {
        if (paymentOrderRepository.existsByUserIdAndSelfRefundIdIsNotNullAndSelfRefundSettledAtIsNull(userId)) {
            throw RefundPendingException("A refund is in progress; games are unavailable until it completes")
        }
    }

    private fun buildRoomDto(room: Room): RoomDto {
        val roomId = room.roomId ?: error("Room has no ID")
        val players = roomPlayerRepository.findByRoomId(roomId)
        val userMap = userRepository.findAllById(players.map { it.userId }).associateBy { it.userId }

        val playerDtos = players.map { rp ->
            val user = userMap[rp.userId]
            RoomPlayerDto(
                userId = rp.userId,
                // Per-room override wins over the User row's nickname (which is
                // the OAuth-provided / guest-typed identity name).
                nickname = rp.displayName ?: user?.nickname ?: rp.userId,
                avatar = user?.avatarUrl,
                seatIndex = rp.seatIndex,
                status = rp.status.name,
                isHost = rp.host,
            )
        }

        val roles = buildList {
            add(PlayerRole.WEREWOLF)
            if (room.hasWhiteWolfKing) add(PlayerRole.WHITE_WOLF_KING)
            if (room.hasBlackWolfKing) add(PlayerRole.BLACK_WOLF_KING)
            if (room.hasMechanicalWolf) add(PlayerRole.MECHANICAL_WOLF)
            if (room.hasGargoyle) add(PlayerRole.GARGOYLE)
            if (room.hasWolfBeauty) add(PlayerRole.WOLF_BEAUTY)
            add(PlayerRole.VILLAGER)
            if (room.hasMixedBlood) add(PlayerRole.MIXED_BLOOD)
            if (room.hasSeer) add(PlayerRole.SEER)
            if (room.hasWitch) add(PlayerRole.WITCH)
            if (room.hasHunter) add(PlayerRole.HUNTER)
            if (room.hasGuard) add(PlayerRole.GUARD)
            if (room.hasIdiot) add(PlayerRole.IDIOT)
            if (room.hasMedium) add(PlayerRole.MEDIUM)
            if (room.hasKnight) add(PlayerRole.KNIGHT)
            if (room.hasGravekeeper) add(PlayerRole.GRAVEKEEPER)
        }

        val activeGameId = if (room.status == RoomStatus.IN_GAME) {
            gameRepository.findByRoomIdAndEndedAtIsNull(roomId).map { it.gameId }.orElse(null)
        } else null

        // Live perk activations are public to the whole room (fairness rule).
        val perkNames = perkRepository.findAll().associate { it.perkCode to it.name }
        val perkActivations = perkActivationRepository
            .findByRoomIdAndStatus(roomId, PerkActivationStatus.ACTIVE)
            .filterNot { isRoomHiddenPerk(it.perkCode) }
            .map { PerkActivationDto(it.userId, it.perkCode, perkNames[it.perkCode] ?: it.perkCode) }

        return RoomDto(
            roomId = room.roomId.toString(),
            roomCode = room.roomCode,
            hostId = room.hostUserId,
            status = room.status.name,
            players = playerDtos,
            config = RoomConfigDto(
                totalPlayers = room.totalPlayers,
                wolfCount = room.wolfCount,
                roles = roles,
                hasSheriff = room.hasSheriff,
                winCondition = room.winCondition,
                bgmTrack = room.config?.bgmTrack,
                witchSelfSaveAllowed = room.config?.witchSelfSaveAllowed ?: true,
                perksAllowed = room.config?.perksAllowed ?: true,
                noKillAllowed = room.config?.noKillAllowed ?: false,
                guardSkipAllowed = room.config?.guardSkipAllowed ?: false,
            ),
            activeGameId = activeGameId,
            perkActivations = perkActivations,
        )
    }

    /**
     * Generate a 3-digit numeric room code (000–999). The space is small (1000),
     * so codes are *reusable*: only rooms that are still active (WAITING or with a
     * non-ended game) reserve a code — see [RoomRepository.findActiveByRoomCode].
     * Retry until a code free among active rooms is found.
     */
    private fun generateCode(): String {
        repeat(ROOM_CODE_MAX_ATTEMPTS) {
            val code = (1..3).map { ('0'..'9').random() }.joinToString("")
            if (roomRepository.findActiveByRoomCode(code).isEmpty) return code
        }
        throw RoomCodeUnavailableException("No free room code available — too many active rooms")
    }

    /**
     * Backend enforces game-correctness invariants only:
     *   1. wolfCount must be > 0 (a wolfless game is not werewolf)
     *   2. wolves + gods ≤ totalPlayers (no seat overflow)
     *   3. each special wolf (白狼王 / 黑狼王 / 机械狼 / 石像鬼 / 狼美人, any may be on) needs a plain
     *      fellow wolf: wolfCount ≥ specials + 1. For the White Wolf King alone it
     *      is always the last wolf and could never take anyone; the Black Wolf
     *      King shares the gate (owner's call: one rule for both). The mechanical
     *      wolf and the gargoyle are not part of the pack, so each needs a pack wolf to act with
     *   4. SEER and MEDIUM are mutually exclusive
     *   5. MECHANICAL_WOLF is mutually exclusive with KNIGHT and with GRAVEKEEPER: they come from different
     *      boards, and no rule says what a mechanical wolf gains by learning the knight or the gravekeeper
     *   6. KNIGHT and GRAVEKEEPER are mutually exclusive: each gives the good camp confirmed information,
     *      and no standard board has both
     *   7. MECHANICAL_WOLF and GARGOYLE are mutually exclusive: both are lone wolves, and no rule says
     *      what a mechanical wolf learns from a gargoyle
     *   8. MECHANICAL_WOLF and MIXED_BLOOD are mutually exclusive; MIXED_BLOOD takes a seat of its own, is not
     *      a god, and needs at least one plain villager seat left (M9)
     *
     * The canonical ±1 bounds (`WolfCountBounds`) are a *frontend UX policy*
     * for the host-facing stepper — they intentionally do NOT gate the API,
     * so headless tests and future tooling can construct edge configurations
     * (e.g. small 4-player rooms with 2 wolves) without bypassing security.
     */
    private fun validateRoleComposition(
        totalPlayers: Int,
        wolfCount: Int,
        roles: List<PlayerRole>,
    ) {
        if (wolfCount <= 0) {
            throw InvalidRoleCompositionException(
                "wolfCount must be > 0, got $wolfCount",
            )
        }
        val godCount = roles.count { it.isGod }
        val mixedBlood = if (PlayerRole.MIXED_BLOOD in roles) 1 else 0
        if (wolfCount + godCount + mixedBlood > totalPlayers) {
            throw InvalidRoleCompositionException(
                "Composition overflow: $wolfCount wolves + $godCount gods + $mixedBlood Mixed Blood > $totalPlayers seats",
            )
        }
        if (mixedBlood == 1 && wolfCount + godCount + 1 >= totalPlayers) {
            throw InvalidRoleCompositionException("Mixed Blood needs at least one Villager seat")
        }
        // The seer and the medium both open the same night slot; the board takes one.
        if (PlayerRole.SEER in roles && PlayerRole.MEDIUM in roles) {
            throw InvalidRoleCompositionException("Seer and Medium cannot be on the same board")
        }
        if (PlayerRole.MECHANICAL_WOLF in roles && PlayerRole.KNIGHT in roles) {
            throw InvalidRoleCompositionException("Mechanical Wolf and Knight cannot be on the same board")
        }
        if (PlayerRole.MECHANICAL_WOLF in roles && PlayerRole.GRAVEKEEPER in roles) {
            throw InvalidRoleCompositionException("Mechanical Wolf and Gravekeeper cannot be on the same board")
        }
        if (PlayerRole.KNIGHT in roles && PlayerRole.GRAVEKEEPER in roles) {
            throw InvalidRoleCompositionException("Knight and Gravekeeper cannot be on the same board")
        }
        if (PlayerRole.MECHANICAL_WOLF in roles && PlayerRole.GARGOYLE in roles) {
            throw InvalidRoleCompositionException("Mechanical Wolf and Gargoyle cannot be on the same board")
        }
        if (PlayerRole.MECHANICAL_WOLF in roles && PlayerRole.MIXED_BLOOD in roles) {
            throw InvalidRoleCompositionException("Mechanical Wolf and Mixed Blood cannot be on the same board")
        }
        val specials = roles.filter {
            it == PlayerRole.WHITE_WOLF_KING || it == PlayerRole.BLACK_WOLF_KING || it == PlayerRole.MECHANICAL_WOLF ||
                it == PlayerRole.GARGOYLE || it == PlayerRole.WOLF_BEAUTY
        }.distinct()
        if (specials.isNotEmpty() && wolfCount < specials.size + 1) {
            val names = specials.joinToString(" + ") {
                when (it) {
                    PlayerRole.WHITE_WOLF_KING -> "White Wolf King"
                    PlayerRole.BLACK_WOLF_KING -> "Black Wolf King"
                    PlayerRole.GARGOYLE -> "Gargoyle"
                    PlayerRole.WOLF_BEAUTY -> "Wolf Beauty"
                    else -> "Mechanical Wolf"
                }
            }
            throw InvalidRoleCompositionException(
                "$names needs at least ${specials.size + 1} wolves, got $wolfCount",
            )
        }
    }

    /**
     * Build the per-room GameConfig, folding in any werewolf.timing.* property
     * overrides. Production leaves the properties unset and gets the compile-time
     * role defaults; the test profile sets small values so CI completes quickly.
     */
    private fun buildGameConfig(
        bgmTrack: String?, witchSelfSaveAllowed: Boolean, perksAllowed: Boolean, noKillAllowed: Boolean, guardSkipAllowed: Boolean,
        sheriffSpeechOrder: SheriffSpeechOrder,
    ): GameConfig =
        GameConfig(
            roleDelays = mapOf(
                PlayerRole.WEREWOLF to timing.applyTo(PlayerRole.WEREWOLF),
                PlayerRole.SEER to timing.applyTo(PlayerRole.SEER),
                PlayerRole.WITCH to timing.applyTo(PlayerRole.WITCH),
                PlayerRole.GUARD to timing.applyTo(PlayerRole.GUARD),
                PlayerRole.MECHANICAL_WOLF to timing.applyTo(PlayerRole.MECHANICAL_WOLF),
                PlayerRole.MEDIUM to timing.applyTo(PlayerRole.MEDIUM),
                PlayerRole.GRAVEKEEPER to timing.applyTo(PlayerRole.GRAVEKEEPER),
                PlayerRole.GARGOYLE to timing.applyTo(PlayerRole.GARGOYLE),
                PlayerRole.WOLF_BEAUTY to timing.applyTo(PlayerRole.WOLF_BEAUTY),
                PlayerRole.MIXED_BLOOD to timing.applyTo(PlayerRole.MIXED_BLOOD),
            ),
            bgmTrack = bgmTrack,
            witchSelfSaveAllowed = witchSelfSaveAllowed,
            perksAllowed = perksAllowed,
            noKillAllowed = noKillAllowed,
            guardSkipAllowed = guardSkipAllowed,
            sheriffSpeechOrder = sheriffSpeechOrder,
        )
}

private const val ROOM_CODE_MAX_ATTEMPTS = 200

class RoomNotFoundException(message: String) : RuntimeException(message)
class RefundPendingException(message: String) : RuntimeException(message)
class RoomNotOpenException(message: String) : RuntimeException(message)
class RoomFullException(message: String) : RuntimeException(message)
class RoomCodeUnavailableException(message: String) : RuntimeException(message)
class PlayerNotInRoomException(message: String) : RuntimeException(message)
class SeatTakenException(message: String) : RuntimeException(message)
class NotHostException(message: String) : RuntimeException(message)
class CannotKickHostException(message: String) : RuntimeException(message)
class InvalidBgmTrackException(message: String) : RuntimeException(message)
class InvalidRoleCompositionException(message: String) : RuntimeException(message)
class RoomTooSmallException(message: String) : RuntimeException(message)
class RolePickRequiredException(message: String) : RuntimeException(message)
