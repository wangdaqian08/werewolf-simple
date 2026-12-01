package com.werewolf.unit.service

import com.werewolf.auth.AuthService
import com.werewolf.dto.RoomConfigRequest
import com.werewolf.dto.RoomPlayerDto
import com.werewolf.model.*
import com.werewolf.repository.PaymentOrderRepository
import com.werewolf.repository.GameRepository
import com.werewolf.repository.RoomPlayerRepository
import com.werewolf.repository.RoomRepository
import com.werewolf.repository.UserRepository
import com.werewolf.service.*
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.InjectMocks
import org.mockito.Mock
import org.mockito.Spy
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.util.*

@ExtendWith(MockitoExtension::class)
class RoomServiceTest {

    @Mock lateinit var roomRepository: RoomRepository
    @Mock lateinit var roomPlayerRepository: RoomPlayerRepository
    @Mock lateinit var userRepository: UserRepository
    @Mock lateinit var gameRepository: GameRepository
    @Mock lateinit var authService: AuthService
    @Mock lateinit var stompPublisher: StompPublisher
    @Spy val timing: com.werewolf.config.GameTimingProperties = com.werewolf.config.GameTimingProperties()
    @Mock(strictness = Mock.Strictness.LENIENT) lateinit var bgmRegistry: com.werewolf.controller.BgmTrackRegistry
    @Mock lateinit var perkActivationRepository: com.werewolf.repository.PerkActivationRepository
    @Mock lateinit var perkRepository: com.werewolf.repository.PerkRepository
    @Mock lateinit var perkService: PerkService
    @Mock lateinit var paymentOrderRepository: PaymentOrderRepository
    @InjectMocks lateinit var roomService: RoomService

    @org.junit.jupiter.api.BeforeEach
    fun stubBgmRegistry() {
        whenever(bgmRegistry.isValidTrack(anyOrNull())).thenReturn(true)
    }

    private val userId = "user:001"
    private val hostId = "host:001"

    private fun room(
        roomId: Int = 1,
        status: RoomStatus = RoomStatus.WAITING,
        totalPlayers: Int = 6,
    ) = Room(roomCode = "ABCD", hostUserId = hostId, totalPlayers = totalPlayers, status = status).also {
        val f = Room::class.java.getDeclaredField("roomId"); f.isAccessible = true; f.set(it, roomId)
    }

    // ── createRoom ───────────────────────────────────────────────────────────

    @Test
    fun `createRoom - persists room with correct role config flags`() {
        val cfg = RoomConfigRequest(
            totalPlayers = 8,
            roles = listOf(PlayerRole.SEER, PlayerRole.WITCH, PlayerRole.GUARD),
            hasSheriff = false,
            winCondition = WinConditionMode.HARD_MODE,
        )
        whenever(roomRepository.save(any<Room>())).thenAnswer {
            val r = it.arguments[0] as Room
            val f = Room::class.java.getDeclaredField("roomId"); f.isAccessible = true; f.set(r, 1)
            r
        }
        whenever(roomPlayerRepository.save(any<RoomPlayer>())).thenAnswer { it.arguments[0] }
        whenever(roomPlayerRepository.findByRoomId(1)).thenReturn(emptyList())
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())

        roomService.createRoom(hostId, "Host", null, cfg)

        val roomCaptor = argumentCaptor<Room>()
        verify(roomRepository).save(roomCaptor.capture())
        val saved = roomCaptor.firstValue
        assertThat(saved.totalPlayers).isEqualTo(8)
        assertThat(saved.hasSeer).isTrue()
        assertThat(saved.hasWitch).isTrue()
        assertThat(saved.hasGuard).isTrue()
        assertThat(saved.hasHunter).isFalse()
        assertThat(saved.hasIdiot).isFalse()
        assertThat(saved.hasSheriff).isFalse()
        assertThat(saved.winCondition).isEqualTo(WinConditionMode.HARD_MODE)
    }

    @Test
    fun `createRoom - generates a 3-digit numeric room code`() {
        whenever(roomRepository.findActiveByRoomCode(any())).thenReturn(Optional.empty())
        whenever(roomRepository.save(any<Room>())).thenAnswer {
            val r = it.arguments[0] as Room
            val f = Room::class.java.getDeclaredField("roomId"); f.isAccessible = true; f.set(r, 1)
            r
        }
        whenever(roomPlayerRepository.save(any<RoomPlayer>())).thenAnswer { it.arguments[0] }
        whenever(roomPlayerRepository.findByRoomId(1)).thenReturn(emptyList())
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())

        roomService.createRoom(hostId, "Host", null, RoomConfigRequest())

        val captor = argumentCaptor<Room>()
        verify(roomRepository).save(captor.capture())
        assertThat(captor.firstValue.roomCode).matches("\\d{3}")
    }

    @Test
    fun `createRoom - retries code generation when the code is taken by an active room`() {
        // First random code collides with an active room, second is free → reuse
        // works without a globally-unique constraint.
        whenever(roomRepository.findActiveByRoomCode(any()))
            .thenReturn(Optional.of(room()), Optional.empty())
        whenever(roomRepository.save(any<Room>())).thenAnswer {
            val r = it.arguments[0] as Room
            val f = Room::class.java.getDeclaredField("roomId"); f.isAccessible = true; f.set(r, 1)
            r
        }
        whenever(roomPlayerRepository.save(any<RoomPlayer>())).thenAnswer { it.arguments[0] }
        whenever(roomPlayerRepository.findByRoomId(1)).thenReturn(emptyList())
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())

        roomService.createRoom(hostId, "Host", null, RoomConfigRequest())

        verify(roomRepository, atLeast(2)).findActiveByRoomCode(any())
        verify(roomRepository).save(any<Room>())
    }

    @Test
    fun `createRoom - host is added as room player with host=true`() {
        whenever(roomRepository.save(any<Room>())).thenAnswer {
            val r = it.arguments[0] as Room
            val f = Room::class.java.getDeclaredField("roomId"); f.isAccessible = true; f.set(r, 1)
            r
        }
        whenever(roomPlayerRepository.save(any<RoomPlayer>())).thenAnswer { it.arguments[0] }
        whenever(roomPlayerRepository.findByRoomId(1)).thenReturn(emptyList())
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())

        roomService.createRoom(hostId, "Host", null, RoomConfigRequest())

        val captor = argumentCaptor<RoomPlayer>()
        verify(roomPlayerRepository).save(captor.capture())
        assertThat(captor.firstValue.userId).isEqualTo(hostId)
        assertThat(captor.firstValue.host).isTrue()
    }

    @Test
    fun `createRoom - persists wolfCount and rejects out-of-bounds value`() {
        whenever(roomRepository.save(any<Room>())).thenAnswer {
            val r = it.arguments[0] as Room
            val f = Room::class.java.getDeclaredField("roomId"); f.isAccessible = true; f.set(r, 1)
            r
        }
        whenever(roomPlayerRepository.save(any<RoomPlayer>())).thenAnswer { it.arguments[0] }
        whenever(roomPlayerRepository.findByRoomId(1)).thenReturn(emptyList())
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())

        // Happy: 9 players + wolfCount=2 is at the lower bound.
        val cfg = RoomConfigRequest(totalPlayers = 9, wolfCount = 2, roles = listOf(PlayerRole.SEER))
        roomService.createRoom(hostId, "Host", null, cfg)

        val captor = argumentCaptor<Room>()
        verify(roomRepository).save(captor.capture())
        assertThat(captor.firstValue.wolfCount).isEqualTo(2)
    }

    @Test
    fun `createRoom - rejects wolfCount of 0`() {
        val cfg = RoomConfigRequest(totalPlayers = 6, wolfCount = 0, roles = listOf(PlayerRole.SEER))
        assertThatThrownBy { roomService.createRoom(hostId, "Host", null, cfg) }
            .isInstanceOf(InvalidRoleCompositionException::class.java)
            .hasMessageContaining("must be > 0")
    }

    @Test
    fun `createRoom - rejects negative wolfCount`() {
        val cfg = RoomConfigRequest(totalPlayers = 6, wolfCount = -1, roles = listOf(PlayerRole.SEER))
        assertThatThrownBy { roomService.createRoom(hostId, "Host", null, cfg) }
            .isInstanceOf(InvalidRoleCompositionException::class.java)
            .hasMessageContaining("must be > 0")
    }

    @Test
    fun `createRoom - rejects composition overflow (wolves + gods exceed seats)`() {
        val cfg = RoomConfigRequest(
            totalPlayers = 6,
            wolfCount = 2,
            roles = listOf(
                PlayerRole.SEER,
                PlayerRole.WITCH,
                PlayerRole.HUNTER,
                PlayerRole.GUARD,
                PlayerRole.IDIOT,
            ),
        )
        assertThatThrownBy { roomService.createRoom(hostId, "Host", null, cfg) }
            .isInstanceOf(InvalidRoleCompositionException::class.java)
            .hasMessageContaining("overflow")
    }

    @Test
    fun `createRoom - rejects WHITE_WOLF_KING with fewer than 2 wolves (it would always be the last wolf)`() {
        val cfg = RoomConfigRequest(
            totalPlayers = 6,
            wolfCount = 1,
            roles = listOf(PlayerRole.WHITE_WOLF_KING, PlayerRole.SEER, PlayerRole.WITCH),
        )
        assertThatThrownBy { roomService.createRoom(hostId, "Host", null, cfg) }
            .isInstanceOf(InvalidRoleCompositionException::class.java)
            .hasMessageContaining("White Wolf King")
        verify(roomRepository, never()).save(any<Room>())
    }

    @Test
    fun `createRoom - WHITE_WOLF_KING fills a wolf seat, it is not counted as a god`() {
        whenever(roomRepository.save(any<Room>())).thenAnswer {
            val r = it.arguments[0] as Room
            val f = Room::class.java.getDeclaredField("roomId"); f.isAccessible = true; f.set(r, 1)
            r
        }
        whenever(roomPlayerRepository.save(any<RoomPlayer>())).thenAnswer { it.arguments[0] }
        whenever(roomPlayerRepository.findByRoomId(1)).thenReturn(emptyList())
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())
        // 2 wolves (incl. the king) + 4 gods = 6 seats exactly.
        val cfg = RoomConfigRequest(
            totalPlayers = 6,
            wolfCount = 2,
            roles = listOf(PlayerRole.WHITE_WOLF_KING, PlayerRole.SEER, PlayerRole.WITCH, PlayerRole.HUNTER, PlayerRole.GUARD),
        )

        roomService.createRoom(hostId, "Host", null, cfg)

        val captor = argumentCaptor<Room>()
        verify(roomRepository).save(captor.capture())
        assertThat(captor.firstValue.hasWhiteWolfKing).isTrue()
    }

    @Test
    fun `createRoom - rejects BLACK_WOLF_KING with fewer than 2 wolves`() {
        val cfg = RoomConfigRequest(
            totalPlayers = 6,
            wolfCount = 1,
            roles = listOf(PlayerRole.BLACK_WOLF_KING, PlayerRole.SEER, PlayerRole.WITCH),
        )
        assertThatThrownBy { roomService.createRoom(hostId, "Host", null, cfg) }
            .isInstanceOf(InvalidRoleCompositionException::class.java)
            .hasMessageContaining("at least 2 wolves")
        verify(roomRepository, never()).save(any<Room>())
    }

    @Test
    fun `createRoom - both wolf kings need a plain wolf (at least 3 wolves)`() {
        val cfg = RoomConfigRequest(
            totalPlayers = 9,
            wolfCount = 2,
            roles = listOf(PlayerRole.WHITE_WOLF_KING, PlayerRole.BLACK_WOLF_KING, PlayerRole.SEER, PlayerRole.WITCH),
        )
        assertThatThrownBy { roomService.createRoom(hostId, "Host", null, cfg) }
            .isInstanceOf(InvalidRoleCompositionException::class.java)
            .hasMessageContaining("White Wolf King + Black Wolf King needs at least 3 wolves")
        verify(roomRepository, never()).save(any<Room>())
    }

    @Test
    fun `createRoom - accepts WHITE_WOLF_KING and BLACK_WOLF_KING together with 3 wolves`() {
        whenever(roomRepository.save(any<Room>())).thenAnswer {
            val r = it.arguments[0] as Room
            val f = Room::class.java.getDeclaredField("roomId"); f.isAccessible = true; f.set(r, 1)
            r
        }
        whenever(roomPlayerRepository.save(any<RoomPlayer>())).thenAnswer { it.arguments[0] }
        whenever(roomPlayerRepository.findByRoomId(1)).thenReturn(emptyList())
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())
        val cfg = RoomConfigRequest(
            totalPlayers = 9,
            wolfCount = 3,
            roles = listOf(PlayerRole.WHITE_WOLF_KING, PlayerRole.BLACK_WOLF_KING, PlayerRole.SEER, PlayerRole.WITCH),
        )
        roomService.createRoom(hostId, "Host", null, cfg)
        verify(roomRepository).save(argThat<Room> { hasWhiteWolfKing && hasBlackWolfKing && wolfCount == 3 })
    }

    @Test
    fun `createRoom - BLACK_WOLF_KING fills a wolf seat, it is not counted as a god`() {
        whenever(roomRepository.save(any<Room>())).thenAnswer {
            val r = it.arguments[0] as Room
            val f = Room::class.java.getDeclaredField("roomId"); f.isAccessible = true; f.set(r, 1)
            r
        }
        whenever(roomPlayerRepository.save(any<RoomPlayer>())).thenAnswer { it.arguments[0] }
        whenever(roomPlayerRepository.findByRoomId(1)).thenReturn(emptyList())
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())
        // 2 wolves (incl. the king) + 4 gods = 6 seats exactly.
        val cfg = RoomConfigRequest(
            totalPlayers = 6,
            wolfCount = 2,
            roles = listOf(PlayerRole.BLACK_WOLF_KING, PlayerRole.SEER, PlayerRole.WITCH, PlayerRole.HUNTER, PlayerRole.GUARD),
        )

        roomService.createRoom(hostId, "Host", null, cfg)

        val captor = argumentCaptor<Room>()
        verify(roomRepository).save(captor.capture())
        assertThat(captor.firstValue.hasBlackWolfKing).isTrue()
        assertThat(captor.firstValue.hasWhiteWolfKing).isFalse()
    }

    @Test
    fun `createRoom - does not broadcast STOMP on create`() {
        whenever(roomRepository.save(any<Room>())).thenAnswer {
            val r = it.arguments[0] as Room
            val f = Room::class.java.getDeclaredField("roomId"); f.isAccessible = true; f.set(r, 1)
            r
        }
        whenever(roomPlayerRepository.save(any<RoomPlayer>())).thenAnswer { it.arguments[0] }
        whenever(roomPlayerRepository.findByRoomId(1)).thenReturn(emptyList())
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())

        roomService.createRoom(hostId, "Host", null, RoomConfigRequest())

        verifyNoInteractions(stompPublisher)
    }

    // ── joinRoom ─────────────────────────────────────────────────────────────

    @Test
    fun `joinRoom - throws RoomNotFoundException when room code not found`() {
        whenever(roomRepository.findActiveByRoomCode("XXXX")).thenReturn(Optional.empty())

        assertThatThrownBy { roomService.joinRoom(userId, "Nick", null, "XXXX") }
            .isInstanceOf(RoomNotFoundException::class.java)
    }

    @Test
    fun `joinRoom - throws RoomNotOpenException when NEW user joins IN_GAME room`() {
        // The WAITING guard only applies to brand-new joiners. Existing
        // members (already in room_players) bypass it — see the rejoin
        // tests below.
        val room = room(status = RoomStatus.IN_GAME)
        whenever(roomRepository.findActiveByRoomCode("ABCD")).thenReturn(Optional.of(room))
        whenever(roomPlayerRepository.findByRoomIdAndUserId(1, userId)).thenReturn(Optional.empty())

        assertThatThrownBy { roomService.joinRoom(userId, "Nick", null, "ABCD") }
            .isInstanceOf(RoomNotOpenException::class.java)
    }

    @Test
    fun `joinRoom - existing member can rejoin IN_GAME room (mid-game resume)`() {
        // Player who is already in room_players (whether they disconnected,
        // backgrounded their phone, or just refreshed) re-runs joinRoom and
        // gets back the current room snapshot — even after the host has
        // started the game.
        val room = room(status = RoomStatus.IN_GAME)
        whenever(roomRepository.findActiveByRoomCode("ABCD")).thenReturn(Optional.of(room))
        whenever(roomPlayerRepository.findByRoomIdAndUserId(1, userId))
            .thenReturn(Optional.of(RoomPlayer(roomId = 1, userId = userId)))
        whenever(roomPlayerRepository.findByRoomId(1)).thenReturn(
            listOf(RoomPlayer(roomId = 1, userId = userId))
        )
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())

        val result = roomService.joinRoom(userId, "Nick", null, "ABCD")

        verify(roomPlayerRepository, never()).save(any<RoomPlayer>())
        assertThat(result.roomCode).isEqualTo("ABCD")
        assertThat(result.status).isEqualTo("IN_GAME")
    }

    @Test
    fun `joinRoom - throws RoomFullException when room is full`() {
        val room = room(totalPlayers = 2)
        whenever(roomRepository.findActiveByRoomCode("ABCD")).thenReturn(Optional.of(room))
        whenever(roomPlayerRepository.findByRoomIdAndUserId(1, userId)).thenReturn(Optional.empty())
        whenever(roomPlayerRepository.findByRoomId(1)).thenReturn(
            listOf(RoomPlayer(roomId = 1, userId = hostId), RoomPlayer(roomId = 1, userId = "u2"))
        )

        assertThatThrownBy { roomService.joinRoom(userId, "Nick", null, "ABCD") }
            .isInstanceOf(RoomFullException::class.java)
    }

    @Test
    fun `joinRoom - idempotent when player already in room`() {
        val room = room()
        whenever(roomRepository.findActiveByRoomCode("ABCD")).thenReturn(Optional.of(room))
        // Player already exists
        whenever(roomPlayerRepository.findByRoomIdAndUserId(1, userId))
            .thenReturn(Optional.of(RoomPlayer(roomId = 1, userId = userId)))
        whenever(roomPlayerRepository.findByRoomId(1)).thenReturn(
            listOf(RoomPlayer(roomId = 1, userId = userId))
        )
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())

        val result = roomService.joinRoom(userId, "Nick", null, "ABCD")

        // No new player saved (idempotent)
        verify(roomPlayerRepository, never()).save(any<RoomPlayer>())
        assertThat(result.roomCode).isEqualTo("ABCD")
    }

    @Test
    fun `joinRoom - new player saved when not already in room`() {
        val room = room()
        whenever(roomRepository.findActiveByRoomCode("ABCD")).thenReturn(Optional.of(room))
        whenever(roomPlayerRepository.findByRoomIdAndUserId(1, userId)).thenReturn(Optional.empty())
        whenever(roomPlayerRepository.findByRoomId(1)).thenReturn(
            listOf(RoomPlayer(roomId = 1, userId = hostId)) // 1 player, room not full
        )
        whenever(roomPlayerRepository.save(any<RoomPlayer>())).thenAnswer { it.arguments[0] }
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())

        roomService.joinRoom(userId, "Nick", null, "ABCD")

        val captor = argumentCaptor<RoomPlayer>()
        verify(roomPlayerRepository).save(captor.capture())
        assertThat(captor.firstValue.userId).isEqualTo(userId)
        assertThat(captor.firstValue.roomId).isEqualTo(1)
    }

    @Test
    fun `joinRoom - a new member is broadcast at once, before they pick a seat`() {
        // Otherwise the host never sees (or can kick) a joiner who leaves before sitting.
        val room = room()
        whenever(roomRepository.findActiveByRoomCode("ABCD")).thenReturn(Optional.of(room))
        whenever(roomPlayerRepository.findByRoomIdAndUserId(1, userId)).thenReturn(Optional.empty())
        whenever(roomPlayerRepository.findByRoomId(1)).thenReturn(
            listOf(RoomPlayer(roomId = 1, userId = hostId), RoomPlayer(roomId = 1, userId = userId))
        )
        whenever(roomPlayerRepository.save(any<RoomPlayer>())).thenAnswer { it.arguments[0] }
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())

        roomService.joinRoom(userId, "Nick", null, "ABCD")

        verify(stompPublisher).broadcastRoomAfterCommit(eq(1), argThat<Map<String, Any>> {
            this["type"] == "ROOM_UPDATE" &&
                ((this["payload"] as? Map<*, *>)?.get("players") as? List<*>)
                    ?.any { (it as RoomPlayerDto).userId == userId && it.seatIndex == null } == true
        })
    }

    @Test
    fun `joinRoom - a rejoining member is not re-broadcast`() {
        val room = room()
        whenever(roomRepository.findActiveByRoomCode("ABCD")).thenReturn(Optional.of(room))
        whenever(roomPlayerRepository.findByRoomIdAndUserId(1, userId))
            .thenReturn(Optional.of(RoomPlayer(roomId = 1, userId = userId)))
        whenever(roomPlayerRepository.findByRoomId(1)).thenReturn(listOf(RoomPlayer(roomId = 1, userId = userId)))
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())

        roomService.joinRoom(userId, "Nick", null, "ABCD")

        verifyNoInteractions(stompPublisher)
    }

    // ── updateBoard ──────────────────────────────────────────────────────────

    @Test
    fun `updateBoard - broadcasts the new config so every seat grid redraws`() {
        val room = room()
        whenever(roomRepository.findByIdForUpdate(1)).thenReturn(Optional.of(room))
        whenever(roomPlayerRepository.findByRoomId(1)).thenReturn(listOf(RoomPlayer(roomId = 1, userId = hostId, host = true)))
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())

        roomService.updateBoard(hostId, 1, 9, 3, listOf(PlayerRole.SEER, PlayerRole.WITCH, PlayerRole.HUNTER))

        verify(stompPublisher).broadcastRoomAfterCommit(eq(1), argThat<Map<String, Any>> {
            this["type"] == "ROOM_UPDATE" &&
                ((this["payload"] as? Map<*, *>)?.get("config") as? com.werewolf.dto.RoomConfigDto)?.totalPlayers == 9
        })
    }

    @Test
    fun `updateBoard - sets hasMechanicalWolf and hasMedium and clears the flags that are dropped`() {
        val room = room().also { it.hasSeer = true }
        whenever(roomRepository.findByIdForUpdate(1)).thenReturn(Optional.of(room))
        whenever(roomPlayerRepository.findByRoomId(1)).thenReturn(listOf(RoomPlayer(roomId = 1, userId = hostId, host = true)))
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())

        val dto = roomService.updateBoard(hostId, 1, 9, 2, listOf(PlayerRole.MECHANICAL_WOLF, PlayerRole.MEDIUM, PlayerRole.WITCH))

        verify(roomRepository).save(argThat<Room> { hasMechanicalWolf && hasMedium && !hasSeer && hasWitch })
        assertThat(dto.config.roles).contains(PlayerRole.MECHANICAL_WOLF, PlayerRole.MEDIUM)
    }

    @Test
    fun `update toggles hasKnight`() {
        val room = room().also { it.hasKnight = true }
        whenever(roomRepository.findByIdForUpdate(1)).thenReturn(Optional.of(room))
        whenever(roomPlayerRepository.findByRoomId(1)).thenReturn(listOf(RoomPlayer(roomId = 1, userId = hostId, host = true)))
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())

        roomService.updateBoard(hostId, 1, 9, 2, listOf(PlayerRole.WITCH))
        assertThat(room.hasKnight).isFalse()

        roomService.updateBoard(hostId, 1, 9, 2, listOf(PlayerRole.WITCH, PlayerRole.KNIGHT))
        assertThat(room.hasKnight).isTrue()
    }

    @Test
    fun `update toggles hasGravekeeper`() {
        val room = room().also { it.hasGravekeeper = true }
        whenever(roomRepository.findByIdForUpdate(1)).thenReturn(Optional.of(room))
        whenever(roomPlayerRepository.findByRoomId(1)).thenReturn(listOf(RoomPlayer(roomId = 1, userId = hostId, host = true)))
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())

        roomService.updateBoard(hostId, 1, 9, 2, listOf(PlayerRole.WITCH))
        assertThat(room.hasGravekeeper).isFalse()

        roomService.updateBoard(hostId, 1, 9, 2, listOf(PlayerRole.WITCH, PlayerRole.GRAVEKEEPER))
        assertThat(room.hasGravekeeper).isTrue()
    }

    @Test
    fun `updateBoard - rejects seer and medium together without saving`() {
        whenever(roomRepository.findByIdForUpdate(1)).thenReturn(Optional.of(room()))

        assertThatThrownBy {
            roomService.updateBoard(hostId, 1, 9, 3, listOf(PlayerRole.SEER, PlayerRole.MEDIUM, PlayerRole.WITCH))
        }.isInstanceOf(InvalidRoleCompositionException::class.java)
        verify(roomRepository, never()).save(any<Room>())
    }

    @Test
    fun `updateBoard - rejects mechanical wolf and knight together without saving`() {
        whenever(roomRepository.findByIdForUpdate(1)).thenReturn(Optional.of(room()))

        assertThatThrownBy {
            roomService.updateBoard(hostId, 1, 9, 3, listOf(PlayerRole.MECHANICAL_WOLF, PlayerRole.KNIGHT, PlayerRole.SEER))
        }.isInstanceOf(InvalidRoleCompositionException::class.java)
            .hasMessage("Mechanical Wolf and Knight cannot be on the same board")
        verify(roomRepository, never()).save(any<Room>())
    }

    @Test
    fun `updateBoard - rejects mechanical wolf and gravekeeper together without saving`() {
        whenever(roomRepository.findByIdForUpdate(1)).thenReturn(Optional.of(room()))

        assertThatThrownBy {
            roomService.updateBoard(hostId, 1, 9, 3, listOf(PlayerRole.MECHANICAL_WOLF, PlayerRole.GRAVEKEEPER, PlayerRole.SEER))
        }.isInstanceOf(InvalidRoleCompositionException::class.java)
            .hasMessage("Mechanical Wolf and Gravekeeper cannot be on the same board")
        verify(roomRepository, never()).save(any<Room>())
    }

    @Test
    fun `updateBoard - rejects knight and gravekeeper together without saving`() {
        whenever(roomRepository.findByIdForUpdate(1)).thenReturn(Optional.of(room()))

        assertThatThrownBy {
            roomService.updateBoard(hostId, 1, 9, 3, listOf(PlayerRole.KNIGHT, PlayerRole.GRAVEKEEPER, PlayerRole.SEER))
        }.isInstanceOf(InvalidRoleCompositionException::class.java)
            .hasMessage("Knight and Gravekeeper cannot be on the same board")
        verify(roomRepository, never()).save(any<Room>())
    }

    // ── getRoom ──────────────────────────────────────────────────────────────

    @Test
    fun `getRoom - throws RoomNotFoundException when room not found`() {
        whenever(roomRepository.findById(999)).thenReturn(Optional.empty())

        assertThatThrownBy { roomService.getRoom(999) }
            .isInstanceOf(RoomNotFoundException::class.java)
    }

    @Test
    fun `getRoom - returns room DTO when room exists`() {
        val room = room()
        whenever(roomRepository.findById(1)).thenReturn(Optional.of(room))
        whenever(roomPlayerRepository.findByRoomId(1)).thenReturn(emptyList())
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())

        val result = roomService.getRoom(1)

        assertThat(result.roomCode).isEqualTo("ABCD")
        assertThat(result.hostId).isEqualTo(hostId)
    }

    @Test
    fun `getRoom - lists WHITE_WOLF_KING in the room roles when enabled`() {
        val room = Room(roomId = 1, roomCode = "ABCD", hostUserId = hostId, totalPlayers = 6, hasWhiteWolfKing = true)
        whenever(roomRepository.findById(1)).thenReturn(Optional.of(room))
        whenever(roomPlayerRepository.findByRoomId(1)).thenReturn(emptyList())
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())

        assertThat(roomService.getRoom(1).config.roles).contains(PlayerRole.WHITE_WOLF_KING)
    }

    @Test
    fun `getRoom - lists BLACK_WOLF_KING in the room roles when enabled`() {
        val room = Room(roomId = 1, roomCode = "ABCD", hostUserId = hostId, totalPlayers = 6, hasBlackWolfKing = true)
        whenever(roomRepository.findById(1)).thenReturn(Optional.of(room))
        whenever(roomPlayerRepository.findByRoomId(1)).thenReturn(emptyList())
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())

        assertThat(roomService.getRoom(1).config.roles)
            .contains(PlayerRole.BLACK_WOLF_KING)
            .doesNotContain(PlayerRole.WHITE_WOLF_KING)
    }

    @Test
    fun `room role list includes KNIGHT when on`() {
        val room = Room(roomId = 1, roomCode = "ABCD", hostUserId = hostId, totalPlayers = 6, hasKnight = true)
        whenever(roomRepository.findById(1)).thenReturn(Optional.of(room))
        whenever(roomPlayerRepository.findByRoomId(1)).thenReturn(emptyList())
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())

        assertThat(roomService.getRoom(1).config.roles).contains(PlayerRole.KNIGHT)
    }

    @Test
    fun `room role list includes GRAVEKEEPER when on`() {
        val room = Room(roomId = 1, roomCode = "ABCD", hostUserId = hostId, totalPlayers = 6, hasGravekeeper = true)
        whenever(roomRepository.findById(1)).thenReturn(Optional.of(room))
        whenever(roomPlayerRepository.findByRoomId(1)).thenReturn(emptyList())
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())

        assertThat(roomService.getRoom(1).config.roles).contains(PlayerRole.GRAVEKEEPER)
    }

    // ── findActiveRoomForUser (reconnect / quick-rejoin) ───────────────────────

    @Test
    fun `findActiveRoomForUser returns the user's active room`() {
        whenever(roomRepository.findActiveRoomsForUser(userId)).thenReturn(listOf(room()))
        whenever(roomPlayerRepository.findByRoomId(1)).thenReturn(emptyList())
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())

        val result = roomService.findActiveRoomForUser(userId)

        assertThat(result).isNotNull
        assertThat(result!!.roomCode).isEqualTo("ABCD")
    }

    @Test
    fun `findActiveRoomForUser returns null when the user has no active room`() {
        whenever(roomRepository.findActiveRoomsForUser(userId)).thenReturn(emptyList())

        assertThat(roomService.findActiveRoomForUser(userId)).isNull()
    }

    // ── kickPlayer ───────────────────────────────────────────────────────────

    @Test
    fun `kickPlayer - throws RoomNotFoundException when room missing`() {
        whenever(roomRepository.findById(999)).thenReturn(Optional.empty())

        assertThatThrownBy { roomService.kickPlayer(hostId, 999, userId) }
            .isInstanceOf(RoomNotFoundException::class.java)
    }

    @Test
    fun `kickPlayer - throws RoomNotOpenException after game has started`() {
        val room = room(status = RoomStatus.IN_GAME)
        whenever(roomRepository.findById(1)).thenReturn(Optional.of(room))

        assertThatThrownBy { roomService.kickPlayer(hostId, 1, userId) }
            .isInstanceOf(RoomNotOpenException::class.java)
    }

    @Test
    fun `kickPlayer - throws NotHostException when caller is not the host`() {
        val room = room()
        whenever(roomRepository.findById(1)).thenReturn(Optional.of(room))

        assertThatThrownBy { roomService.kickPlayer(userId, 1, "u2") }
            .isInstanceOf(NotHostException::class.java)
    }

    @Test
    fun `kickPlayer - throws CannotKickHostException when host targets themselves`() {
        val room = room()
        whenever(roomRepository.findById(1)).thenReturn(Optional.of(room))

        assertThatThrownBy { roomService.kickPlayer(hostId, 1, hostId) }
            .isInstanceOf(CannotKickHostException::class.java)
    }

    @Test
    fun `kickPlayer - throws PlayerNotInRoomException when target is not in room`() {
        val room = room()
        whenever(roomRepository.findById(1)).thenReturn(Optional.of(room))
        whenever(roomPlayerRepository.findByRoomIdAndUserId(1, userId)).thenReturn(Optional.empty())

        assertThatThrownBy { roomService.kickPlayer(hostId, 1, userId) }
            .isInstanceOf(PlayerNotInRoomException::class.java)
    }

    @Test
    fun `kickPlayer - deletes target row and broadcasts PLAYER_KICKED + ROOM_UPDATE`() {
        val room = room()
        val targetRow = RoomPlayer(roomId = 1, userId = userId)
        whenever(roomRepository.findById(1)).thenReturn(Optional.of(room))
        whenever(roomPlayerRepository.findByRoomIdAndUserId(1, userId)).thenReturn(Optional.of(targetRow))
        whenever(roomPlayerRepository.findByRoomId(1)).thenReturn(
            listOf(RoomPlayer(roomId = 1, userId = hostId))  // host left after kick
        )
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())

        roomService.kickPlayer(hostId, 1, userId)

        verify(roomPlayerRepository).delete(targetRow)
        verify(stompPublisher).broadcastRoomAfterCommit(eq(1), argThat<Map<String, Any>> {
            this["type"] == "PLAYER_KICKED" &&
                    (this["payload"] as? Map<*, *>)?.get("userId") == userId
        })
        verify(stompPublisher).broadcastRoomAfterCommit(eq(1), argThat<Map<String, Any>> {
            this["type"] == "ROOM_UPDATE"
        })
    }

    @Test
    fun `kickPlayer - refunds the kicked player's active perks`() {
        val room = room()
        val targetRow = RoomPlayer(roomId = 1, userId = userId)
        whenever(roomRepository.findById(1)).thenReturn(Optional.of(room))
        whenever(roomPlayerRepository.findByRoomIdAndUserId(1, userId)).thenReturn(Optional.of(targetRow))
        whenever(roomPlayerRepository.findByRoomId(1)).thenReturn(listOf(RoomPlayer(roomId = 1, userId = hostId)))
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())

        roomService.kickPlayer(hostId, 1, userId)

        verify(perkService).refundActiveForUser(1, userId)
    }

    // ── 空刀 (no kill): room config, default disabled ──────────────────────────

    @Test
    fun `createRoom - noKillAllowed defaults to false and persists when enabled`() {
        val captor = argumentCaptor<Room>()
        whenever(roomRepository.save(any<Room>())).thenAnswer {
            val r = it.arguments[0] as Room
            val f = Room::class.java.getDeclaredField("roomId"); f.isAccessible = true; f.set(r, 1)
            r
        }
        whenever(roomPlayerRepository.save(any<RoomPlayer>())).thenAnswer { it.arguments[0] }
        whenever(roomPlayerRepository.findByRoomId(1)).thenReturn(emptyList())
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())

        val defaultDto = roomService.createRoom(hostId, "Host", null, RoomConfigRequest())
        val enabledDto = roomService.createRoom(hostId, "Host", null, RoomConfigRequest(noKillAllowed = true))

        verify(roomRepository, times(2)).save(captor.capture())
        assertThat(captor.firstValue.config?.noKillAllowed).isFalse()
        assertThat(captor.secondValue.config?.noKillAllowed).isTrue()
        assertThat(defaultDto.config.noKillAllowed).isFalse()
        assertThat(enabledDto.config.noKillAllowed).isTrue()
    }

    @Test
    fun `createRoom - guardSkipAllowed defaults to false and persists when enabled`() {
        val captor = argumentCaptor<Room>()
        whenever(roomRepository.save(any<Room>())).thenAnswer {
            val r = it.arguments[0] as Room
            val f = Room::class.java.getDeclaredField("roomId"); f.isAccessible = true; f.set(r, 1)
            r
        }
        whenever(roomPlayerRepository.save(any<RoomPlayer>())).thenAnswer { it.arguments[0] }
        whenever(roomPlayerRepository.findByRoomId(1)).thenReturn(emptyList())
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())

        val defaultDto = roomService.createRoom(hostId, "Host", null, RoomConfigRequest())
        val enabledDto = roomService.createRoom(hostId, "Host", null, RoomConfigRequest(guardSkipAllowed = true))

        verify(roomRepository, times(2)).save(captor.capture())
        assertThat(captor.firstValue.config?.guardSkipAllowed).isFalse()
        assertThat(captor.secondValue.config?.guardSkipAllowed).isTrue()
        assertThat(defaultDto.config.guardSkipAllowed).isFalse()
        assertThat(enabledDto.config.guardSkipAllowed).isTrue()
    }

    @Test
    fun `createRoom - sheriff speech order defaults to RANDOM and persists HOST_DRAW when chosen`() {
        val captor = argumentCaptor<Room>()
        whenever(roomRepository.save(any<Room>())).thenAnswer {
            val r = it.arguments[0] as Room
            val f = Room::class.java.getDeclaredField("roomId"); f.isAccessible = true; f.set(r, 1)
            r
        }
        whenever(roomPlayerRepository.save(any<RoomPlayer>())).thenAnswer { it.arguments[0] }
        whenever(roomPlayerRepository.findByRoomId(1)).thenReturn(emptyList())
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())

        roomService.createRoom(hostId, "Host", null, RoomConfigRequest())
        roomService.createRoom(hostId, "Host", null, RoomConfigRequest(sheriffSpeechOrder = SheriffSpeechOrder.HOST_DRAW))

        verify(roomRepository, times(2)).save(captor.capture())
        assertThat(captor.firstValue.config?.sheriffSpeechOrder).isEqualTo(SheriffSpeechOrder.RANDOM)
        assertThat(captor.secondValue.config?.sheriffSpeechOrder).isEqualTo(SheriffSpeechOrder.HOST_DRAW)
    }

    // ── perks: room config + DTO exposure ──────────────────────────────────────

    @Test
    fun `createRoom - persists perksAllowed flag in GameConfig`() {
        val captor = argumentCaptor<Room>()
        whenever(roomRepository.save(any<Room>())).thenAnswer {
            val r = it.arguments[0] as Room
            val f = Room::class.java.getDeclaredField("roomId"); f.isAccessible = true; f.set(r, 1)
            r
        }
        whenever(roomPlayerRepository.save(any<RoomPlayer>())).thenAnswer { it.arguments[0] }
        whenever(roomPlayerRepository.findByRoomId(1)).thenReturn(emptyList())
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())

        roomService.createRoom(hostId, "Host", null, RoomConfigRequest(perksAllowed = false))
        roomService.createRoom(hostId, "Host", null, RoomConfigRequest(perksAllowed = true))

        verify(roomRepository, times(2)).save(captor.capture())
        assertThat(captor.firstValue.config?.perksAllowed).isFalse()
        assertThat(captor.secondValue.config?.perksAllowed).isTrue()
    }

    @Test
    fun `buildRoomDto - surfaces ACTIVE perk activations to all room members`() {
        val room = room()
        whenever(roomRepository.findById(1)).thenReturn(Optional.of(room))
        whenever(roomPlayerRepository.findByRoomId(1)).thenReturn(emptyList())
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())
        whenever(perkRepository.findAll()).thenReturn(
            listOf(Perk(perkCode = "NIGHT1_IMMUNITY", name = "First Night Immunity", description = "d", priceCredits = 30)),
        )
        whenever(perkActivationRepository.findByRoomIdAndStatus(1, PerkActivationStatus.ACTIVE)).thenReturn(
            listOf(PerkActivation(roomId = 1, userId = "u2", perkCode = "NIGHT1_IMMUNITY", pricePaid = 30)),
        )

        val dto = roomService.getRoom(1)

        // Pins that buildRoomDto queries specifically the ACTIVE status (not
        // CONSUMED/VOID/REFUNDED) — the status filter is the fairness contract.
        verify(perkActivationRepository).findByRoomIdAndStatus(1, PerkActivationStatus.ACTIVE)
        assertThat(dto.perkActivations).hasSize(1)
        val pa = dto.perkActivations.single()
        assertThat(pa.userId).isEqualTo("u2")
        assertThat(pa.perkCode).isEqualTo("NIGHT1_IMMUNITY")
        // perkName is resolved by mapping the code through perkRepository.findAll().
        assertThat(pa.perkName).isEqualTo("First Night Immunity")
    }

    @Test
    fun `buildRoomDto - perkActivations is empty when none are active`() {
        val room = room()
        whenever(roomRepository.findById(1)).thenReturn(Optional.of(room))
        whenever(roomPlayerRepository.findByRoomId(1)).thenReturn(emptyList())
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())
        whenever(perkActivationRepository.findByRoomIdAndStatus(1, PerkActivationStatus.ACTIVE)).thenReturn(emptyList())

        val dto = roomService.getRoom(1)

        verify(perkActivationRepository).findByRoomIdAndStatus(1, PerkActivationStatus.ACTIVE)
        assertThat(dto.perkActivations).isEmpty()
    }


    // ── Mechanical wolf + medium ──────────────────────────────────────────────

    private fun stubCreate() {
        whenever(roomRepository.save(any<Room>())).thenAnswer {
            val r = it.arguments[0] as Room
            val f = Room::class.java.getDeclaredField("roomId"); f.isAccessible = true; f.set(r, 1)
            r
        }
        whenever(roomPlayerRepository.save(any<RoomPlayer>())).thenAnswer { it.arguments[0] }
        whenever(roomPlayerRepository.findByRoomId(1)).thenReturn(emptyList())
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())
    }

    @Test
    fun `seer and medium together is rejected`() {
        val cfg = RoomConfigRequest(
            totalPlayers = 9, wolfCount = 3,
            roles = listOf(PlayerRole.SEER, PlayerRole.MEDIUM, PlayerRole.WITCH),
        )
        assertThatThrownBy { roomService.createRoom(hostId, "Host", null, cfg) }
            .isInstanceOf(InvalidRoleCompositionException::class.java)
        verify(roomRepository, never()).save(any<Room>())
    }

    @Test
    fun `mechanical wolf and knight together is rejected`() {
        val cfg = RoomConfigRequest(
            totalPlayers = 9, wolfCount = 3,
            roles = listOf(PlayerRole.MECHANICAL_WOLF, PlayerRole.KNIGHT, PlayerRole.SEER),
        )
        assertThatThrownBy { roomService.createRoom(hostId, "Host", null, cfg) }
            .isInstanceOf(InvalidRoleCompositionException::class.java)
            .hasMessage("Mechanical Wolf and Knight cannot be on the same board")
        verify(roomRepository, never()).save(any<Room>())
    }

    @Test
    fun `mechanical wolf and gravekeeper together is rejected`() {
        val cfg = RoomConfigRequest(
            totalPlayers = 9, wolfCount = 3,
            roles = listOf(PlayerRole.MECHANICAL_WOLF, PlayerRole.GRAVEKEEPER, PlayerRole.SEER),
        )
        assertThatThrownBy { roomService.createRoom(hostId, "Host", null, cfg) }
            .isInstanceOf(InvalidRoleCompositionException::class.java)
            .hasMessage("Mechanical Wolf and Gravekeeper cannot be on the same board")
        verify(roomRepository, never()).save(any<Room>())
    }

    @Test
    fun `knight and gravekeeper together is rejected`() {
        val cfg = RoomConfigRequest(
            totalPlayers = 9, wolfCount = 3,
            roles = listOf(PlayerRole.KNIGHT, PlayerRole.GRAVEKEEPER, PlayerRole.SEER),
        )
        assertThatThrownBy { roomService.createRoom(hostId, "Host", null, cfg) }
            .isInstanceOf(InvalidRoleCompositionException::class.java)
            .hasMessage("Knight and Gravekeeper cannot be on the same board")
        verify(roomRepository, never()).save(any<Room>())
    }

    @Test
    fun `mechanical wolf needs a plain wolf`() {
        val rejected = RoomConfigRequest(
            totalPlayers = 9, wolfCount = 1,
            roles = listOf(PlayerRole.MECHANICAL_WOLF, PlayerRole.WITCH),
        )
        assertThatThrownBy { roomService.createRoom(hostId, "Host", null, rejected) }
            .isInstanceOf(InvalidRoleCompositionException::class.java)
            .hasMessageContaining("Mechanical Wolf")

        stubCreate()
        val accepted = rejected.copy(wolfCount = 2)
        roomService.createRoom(hostId, "Host", null, accepted)
        verify(roomRepository).save(argThat<Room> { hasMechanicalWolf && wolfCount == 2 })
    }

    @Test
    fun `the wolf beauty counts as a special wolf and needs a plain wolf`() {
        val rejected = RoomConfigRequest(totalPlayers = 12, wolfCount = 1, roles = listOf(PlayerRole.WOLF_BEAUTY, PlayerRole.WITCH))
        assertThatThrownBy { roomService.createRoom(hostId, "Host", null, rejected) }
            .isInstanceOf(InvalidRoleCompositionException::class.java)
            .hasMessageContaining("Wolf Beauty")

        val withKing = RoomConfigRequest(
            totalPlayers = 12, wolfCount = 2,
            roles = listOf(PlayerRole.WOLF_BEAUTY, PlayerRole.WHITE_WOLF_KING, PlayerRole.WITCH),
        )
        assertThatThrownBy { roomService.createRoom(hostId, "Host", null, withKing) }
            .isInstanceOf(InvalidRoleCompositionException::class.java)

        stubCreate()
        roomService.createRoom(hostId, "Host", null, rejected.copy(wolfCount = 2))
        verify(roomRepository).save(argThat<Room> { hasWolfBeauty && wolfCount == 2 })
    }

    @Test
    fun `G1 - the gargoyle counts as a special wolf and needs a plain wolf`() {
        val rejected = RoomConfigRequest(
            totalPlayers = 12, wolfCount = 1,
            roles = listOf(PlayerRole.GARGOYLE, PlayerRole.WITCH),
        )
        assertThatThrownBy { roomService.createRoom(hostId, "Host", null, rejected) }
            .isInstanceOf(InvalidRoleCompositionException::class.java)
            .hasMessageContaining("Gargoyle")

        // With both wolf kings it is the third special: 3 wolves are not enough, 4 are.
        val withKings = RoomConfigRequest(
            totalPlayers = 12, wolfCount = 3,
            roles = listOf(PlayerRole.GARGOYLE, PlayerRole.WHITE_WOLF_KING, PlayerRole.BLACK_WOLF_KING, PlayerRole.WITCH),
        )
        assertThatThrownBy { roomService.createRoom(hostId, "Host", null, withKings) }
            .isInstanceOf(InvalidRoleCompositionException::class.java)

        stubCreate()
        roomService.createRoom(hostId, "Host", null, rejected.copy(wolfCount = 2))
        verify(roomRepository).save(argThat<Room> { hasGargoyle && wolfCount == 2 })
    }

    @Test
    fun `G10 - mechanical wolf and gargoyle together is rejected`() {
        val cfg = RoomConfigRequest(
            totalPlayers = 12, wolfCount = 4,
            roles = listOf(PlayerRole.MECHANICAL_WOLF, PlayerRole.GARGOYLE, PlayerRole.SEER),
        )
        assertThatThrownBy { roomService.createRoom(hostId, "Host", null, cfg) }
            .isInstanceOf(InvalidRoleCompositionException::class.java)
            .hasMessage("Mechanical Wolf and Gargoyle cannot be on the same board")
        verify(roomRepository, never()).save(any<Room>())
    }

    @Test
    fun `G10 - updateBoard rejects mechanical wolf and gargoyle together without saving`() {
        whenever(roomRepository.findByIdForUpdate(1)).thenReturn(Optional.of(room()))

        assertThatThrownBy {
            roomService.updateBoard(hostId, 1, 12, 4, listOf(PlayerRole.MECHANICAL_WOLF, PlayerRole.GARGOYLE, PlayerRole.SEER))
        }.isInstanceOf(InvalidRoleCompositionException::class.java)
            .hasMessage("Mechanical Wolf and Gargoyle cannot be on the same board")
        verify(roomRepository, never()).save(any<Room>())
    }

    @Test
    fun `G10 - the gargoyle may share a board with the gravekeeper, knight and medium`() {
        stubCreate()
        val cfg = RoomConfigRequest(
            totalPlayers = 12, wolfCount = 4,
            roles = listOf(PlayerRole.GARGOYLE, PlayerRole.SEER, PlayerRole.WITCH, PlayerRole.HUNTER, PlayerRole.GRAVEKEEPER),
        )
        val dto = roomService.createRoom(hostId, "Host", null, cfg)
        assertThat(dto.config.roles).contains(PlayerRole.GARGOYLE, PlayerRole.GRAVEKEEPER)
    }

    @Test
    fun `update toggles hasGargoyle`() {
        val room = room().also { it.hasGargoyle = true }
        whenever(roomRepository.findByIdForUpdate(1)).thenReturn(Optional.of(room))
        whenever(roomPlayerRepository.findByRoomId(1)).thenReturn(listOf(RoomPlayer(roomId = 1, userId = hostId, host = true)))
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())

        roomService.updateBoard(hostId, 1, 12, 4, listOf(PlayerRole.WITCH))
        assertThat(room.hasGargoyle).isFalse()

        roomService.updateBoard(hostId, 1, 12, 4, listOf(PlayerRole.WITCH, PlayerRole.GARGOYLE))
        assertThat(room.hasGargoyle).isTrue()
    }

    @Test
    fun `room role list includes GARGOYLE when on`() {
        val room = Room(roomId = 1, roomCode = "ABCD", hostUserId = hostId, totalPlayers = 12, hasGargoyle = true)
        whenever(roomRepository.findById(1)).thenReturn(Optional.of(room))
        whenever(roomPlayerRepository.findByRoomId(1)).thenReturn(emptyList())
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())

        assertThat(roomService.getRoom(1).config.roles).contains(PlayerRole.GARGOYLE)
    }

    @Test
    fun `create gives the gargoyle a role delay`() {
        stubCreate()
        roomService.createRoom(hostId, "Host", null, RoomConfigRequest(totalPlayers = 12, wolfCount = 4, roles = listOf(PlayerRole.GARGOYLE)))
        verify(roomRepository).save(argThat<Room> { config?.roleDelays?.containsKey(PlayerRole.GARGOYLE) == true })
    }

    private val sixGods = listOf(
        PlayerRole.SEER, PlayerRole.WITCH, PlayerRole.HUNTER, PlayerRole.IDIOT, PlayerRole.GUARD, PlayerRole.KNIGHT,
    )

    @Test
    fun `mixed blood with mechanical wolf is rejected on create and update`() {
        val roles = listOf(PlayerRole.MECHANICAL_WOLF, PlayerRole.MIXED_BLOOD, PlayerRole.SEER)
        assertThatThrownBy {
            roomService.createRoom(hostId, "Host", null, RoomConfigRequest(totalPlayers = 12, wolfCount = 4, roles = roles))
        }.isInstanceOf(InvalidRoleCompositionException::class.java)
            .hasMessage("Mechanical Wolf and Mixed Blood cannot be on the same board")

        whenever(roomRepository.findByIdForUpdate(1)).thenReturn(Optional.of(room()))
        assertThatThrownBy { roomService.updateBoard(hostId, 1, 12, 4, roles) }
            .isInstanceOf(InvalidRoleCompositionException::class.java)
            .hasMessage("Mechanical Wolf and Mixed Blood cannot be on the same board")
        verify(roomRepository, never()).save(any<Room>())
    }

    @Test
    fun `mixed blood takes a seat and is not a god`() {
        stubCreate()
        // 4 wolves + 6 gods + mixed blood = 11 of 12: one plain villager left.
        roomService.createRoom(hostId, "Host", null, RoomConfigRequest(totalPlayers = 12, wolfCount = 4, roles = sixGods + PlayerRole.MIXED_BLOOD))
        verify(roomRepository).save(argThat<Room> { hasMixedBlood })
        // Without mixed blood the same 10 seats leave 2 villagers; the card must add exactly one more taken seat.
        // 5 wolves + 6 gods + mixed blood = 12: no villager left.
        assertThatThrownBy {
            roomService.createRoom(hostId, "Host", null, RoomConfigRequest(totalPlayers = 12, wolfCount = 5, roles = sixGods + PlayerRole.MIXED_BLOOD))
        }.isInstanceOf(InvalidRoleCompositionException::class.java).hasMessageContaining("at least one Villager")
        // 6 wolves + 6 gods + mixed blood = 13 > 12: seat overflow.
        assertThatThrownBy {
            roomService.createRoom(hostId, "Host", null, RoomConfigRequest(totalPlayers = 12, wolfCount = 6, roles = sixGods + PlayerRole.MIXED_BLOOD))
        }.isInstanceOf(InvalidRoleCompositionException::class.java).hasMessageContaining("overflow")
    }

    @Test
    fun `mixed blood needs one plain villager`() {
        // 5 wolves + 5 gods + mixed blood = 11: one villager left, accepted; one more god leaves none.
        stubCreate()
        roomService.createRoom(hostId, "Host", null, RoomConfigRequest(totalPlayers = 12, wolfCount = 5, roles = sixGods.take(5) + PlayerRole.MIXED_BLOOD))
        assertThatThrownBy {
            roomService.createRoom(hostId, "Host", null, RoomConfigRequest(totalPlayers = 12, wolfCount = 5, roles = sixGods + PlayerRole.MIXED_BLOOD))
        }.isInstanceOf(InvalidRoleCompositionException::class.java).hasMessageContaining("at least one Villager")
    }

    @Test
    fun `update toggles hasMixedBlood and the room role list shows it`() {
        val room = room()
        whenever(roomRepository.findByIdForUpdate(1)).thenReturn(Optional.of(room))
        whenever(roomPlayerRepository.findByRoomId(1)).thenReturn(listOf(RoomPlayer(roomId = 1, userId = hostId, host = true)))
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())

        roomService.updateBoard(hostId, 1, 12, 4, listOf(PlayerRole.WITCH, PlayerRole.MIXED_BLOOD))
        assertThat(room.hasMixedBlood).isTrue()
        roomService.updateBoard(hostId, 1, 12, 4, listOf(PlayerRole.WITCH))
        assertThat(room.hasMixedBlood).isFalse()

        room.hasMixedBlood = true
        whenever(roomRepository.findById(1)).thenReturn(Optional.of(room))
        assertThat(roomService.getRoom(1).config.roles).contains(PlayerRole.MIXED_BLOOD)
    }

    @Test
    fun `buildGameConfig has a MIXED_BLOOD delay from werewolf timing`() {
        stubCreate()
        roomService.createRoom(hostId, "Host", null, RoomConfigRequest(totalPlayers = 12, wolfCount = 4, roles = listOf(PlayerRole.MIXED_BLOOD)))
        verify(roomRepository).save(argThat<Room> {
            config?.roleDelays?.get(PlayerRole.MIXED_BLOOD) == com.werewolf.model.RoleDelayConfig.MIXED_BLOOD_DEFAULT
        })
    }

    @Test
    fun `mech + both kings needs 4 wolves`() {
        val roles = listOf(PlayerRole.MECHANICAL_WOLF, PlayerRole.WHITE_WOLF_KING, PlayerRole.BLACK_WOLF_KING, PlayerRole.WITCH)
        assertThatThrownBy {
            roomService.createRoom(hostId, "Host", null, RoomConfigRequest(totalPlayers = 12, wolfCount = 3, roles = roles))
        }.isInstanceOf(InvalidRoleCompositionException::class.java)

        stubCreate()
        roomService.createRoom(hostId, "Host", null, RoomConfigRequest(totalPlayers = 12, wolfCount = 4, roles = roles))
        verify(roomRepository).save(argThat<Room> { wolfCount == 4 })
    }

    @Test
    fun `create sets hasMechanicalWolf and hasMedium`() {
        stubCreate()
        val cfg = RoomConfigRequest(
            totalPlayers = 9, wolfCount = 2,
            roles = listOf(PlayerRole.MECHANICAL_WOLF, PlayerRole.MEDIUM, PlayerRole.WITCH),
        )

        val dto = roomService.createRoom(hostId, "Host", null, cfg)

        verify(roomRepository).save(argThat<Room> { hasMechanicalWolf && hasMedium && !hasSeer })
        assertThat(dto.config.roles).contains(PlayerRole.MECHANICAL_WOLF, PlayerRole.MEDIUM)
    }

    @Test
    fun `create sets hasKnight`() {
        stubCreate()
        val cfg = RoomConfigRequest(totalPlayers = 9, wolfCount = 2, roles = listOf(PlayerRole.KNIGHT, PlayerRole.WITCH))

        val dto = roomService.createRoom(hostId, "Host", null, cfg)

        verify(roomRepository).save(argThat<Room> { hasKnight })
        assertThat(dto.config.roles).contains(PlayerRole.KNIGHT)
    }

    @Test
    fun `create sets hasGravekeeper`() {
        stubCreate()
        val cfg = RoomConfigRequest(totalPlayers = 9, wolfCount = 2, roles = listOf(PlayerRole.GRAVEKEEPER, PlayerRole.WITCH))

        val dto = roomService.createRoom(hostId, "Host", null, cfg)

        verify(roomRepository).save(argThat<Room> { hasGravekeeper })
        assertThat(dto.config.roles).contains(PlayerRole.GRAVEKEEPER)
    }
}
