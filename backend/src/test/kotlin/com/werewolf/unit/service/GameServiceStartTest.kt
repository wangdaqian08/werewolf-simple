package com.werewolf.unit.service

import com.werewolf.audio.AudioReplayCache
import com.werewolf.game.action.GameActionResult
import com.werewolf.game.night.NightOrchestrator
import com.werewolf.game.timer.HostTimerService
import com.werewolf.model.*
import com.werewolf.repository.*
import com.werewolf.service.GameService
import com.werewolf.service.SheriffService
import com.werewolf.service.StompPublisher
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.InjectMocks
import org.mockito.Mock
import org.mockito.Mockito.lenient
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.util.*

@ExtendWith(MockitoExtension::class)
class GameServiceStartTest {

    @Mock lateinit var gameRepository: GameRepository
    @Mock lateinit var roomRepository: RoomRepository
    @Mock lateinit var roomPlayerRepository: RoomPlayerRepository
    @Mock lateinit var gamePlayerRepository: GamePlayerRepository
    @Mock lateinit var stompPublisher: StompPublisher
    @Mock lateinit var nightOrchestrator: NightOrchestrator
    @Mock lateinit var userRepository: UserRepository
    @Mock lateinit var sheriffService: SheriffService
    @Mock lateinit var nightPhaseRepository: NightPhaseRepository
    @Mock lateinit var voteRepository: VoteRepository
    @Mock lateinit var eliminationHistoryRepository: EliminationHistoryRepository
    @Mock lateinit var audioReplayCache: AudioReplayCache
    @Mock lateinit var hostTimerService: HostTimerService
    @Mock lateinit var speechService: com.werewolf.game.speech.SpeechService
    @Mock lateinit var sheriffElectionRepository: com.werewolf.repository.SheriffElectionRepository
    @Mock lateinit var creditTransactionRepository: CreditTransactionRepository
    @Mock lateinit var walletService: com.werewolf.service.WalletService
    @Mock lateinit var perkService: com.werewolf.service.PerkService
    @InjectMocks lateinit var gameService: GameService

    private val hostId = "host:001"
    private val roomId = 42

    private fun waitingRoom() = Room(
        roomId = roomId,
        roomCode = "XYZW",
        hostUserId = hostId,
        totalPlayers = 4, // = fourReadyGuests(); startGame needs every seat filled
    ).also { it.status = RoomStatus.WAITING }

    private fun hostPlayer() = RoomPlayer(roomId = roomId, userId = hostId, host = true, status = ReadyStatus.NOT_READY)
        .also { it.seatIndex = 0; it.rolePick = RolePickChoice.NONE }

    private fun readyGuest(id: String, seat: Int) = RoomPlayer(roomId = roomId, userId = id, host = false, status = ReadyStatus.READY)
        .also { it.seatIndex = seat; it.rolePick = RolePickChoice.NONE }

    private fun notReadyGuest(id: String, seat: Int) = RoomPlayer(roomId = roomId, userId = id, host = false, status = ReadyStatus.NOT_READY)
        .also { it.seatIndex = seat; it.rolePick = RolePickChoice.NONE }

    private fun fourReadyGuests() = listOf(
        hostPlayer(),
        readyGuest("guest:1", 1),
        readyGuest("guest:2", 2),
        readyGuest("guest:3", 3),
    )

    // ── startGame ─────────────────────────────────────────────────────────────

    @Test
    fun `startGame rejects when a guest is NOT_READY`() {
        val room = waitingRoom()
        whenever(roomRepository.findByIdForUpdate(roomId)).thenReturn(Optional.of(room))
        whenever(roomPlayerRepository.findByRoomId(roomId)).thenReturn(
            listOf(hostPlayer(), readyGuest("guest:1", 1), notReadyGuest("guest:2", 2), readyGuest("guest:3", 3))
        )

        val result = gameService.startGame(hostId, roomId)

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat((result as GameActionResult.Rejected).reason).contains("Not all players are ready")
        verifyNoInteractions(gameRepository)
    }

    @Test
    fun `startGame succeeds when all guests are READY`() {
        val room = waitingRoom()
        val players = fourReadyGuests()
        val assignedGameId = 99

        whenever(roomRepository.findByIdForUpdate(roomId)).thenReturn(Optional.of(room))
        whenever(roomPlayerRepository.findByRoomId(roomId)).thenReturn(players)
        // Simulate Hibernate assigning the generated ID to the entity in-place via reflection
        whenever(gameRepository.save(any<Game>())).thenAnswer { invocation ->
            val game = invocation.getArgument<Game>(0)
            val field = Game::class.java.getDeclaredField("gameId")
            field.isAccessible = true
            field.set(game, assignedGameId)
            game
        }
        whenever(gamePlayerRepository.saveAll(any<List<GamePlayer>>())).thenAnswer { it.arguments[0] }

        val result = gameService.startGame(hostId, roomId)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        verify(gamePlayerRepository).saveAll(any<List<GamePlayer>>())

        // broadcastRoom (GAME_STARTED) and broadcastGame (PhaseChanged) both fired
        val roomCaptor = argumentCaptor<Map<*, *>>()
        verify(stompPublisher).broadcastRoom(eq(roomId), roomCaptor.capture())
        assertThat(roomCaptor.firstValue["type"]).isEqualTo("GAME_STARTED")

        verify(stompPublisher).broadcastGame(eq(assignedGameId), any())
    }

    @Test
    fun `startGame deals one WHITE_WOLF_KING in place of a werewolf when the room enables it`() {
        val room = Room(roomId = roomId, roomCode = "XYZW", hostUserId = hostId, totalPlayers = 4, wolfCount = 2, hasWhiteWolfKing = true)
            .also { it.status = RoomStatus.WAITING }
        whenever(roomRepository.findByIdForUpdate(roomId)).thenReturn(Optional.of(room))
        whenever(roomPlayerRepository.findByRoomId(roomId)).thenReturn(fourReadyGuests())
        whenever(gameRepository.save(any<Game>())).thenAnswer { invocation ->
            invocation.getArgument<Game>(0).also {
                val field = Game::class.java.getDeclaredField("gameId"); field.isAccessible = true; field.set(it, 99)
            }
        }
        whenever(gamePlayerRepository.saveAll(any<List<GamePlayer>>())).thenAnswer { it.arguments[0] }

        gameService.startGame(hostId, roomId)

        val captor = argumentCaptor<List<GamePlayer>>()
        verify(gamePlayerRepository).saveAll(captor.capture())
        val roles = captor.firstValue.map { it.role }
        assertThat(roles.count { it == PlayerRole.WHITE_WOLF_KING }).isEqualTo(1)
        assertThat(roles.count { it == PlayerRole.WEREWOLF }).isEqualTo(1)
    }

    @Test
    fun `startGame deals one BLACK_WOLF_KING in place of a werewolf when the room enables it`() {
        val room = Room(roomId = roomId, roomCode = "XYZW", hostUserId = hostId, totalPlayers = 4, wolfCount = 2, hasBlackWolfKing = true)
            .also { it.status = RoomStatus.WAITING }
        whenever(roomRepository.findByIdForUpdate(roomId)).thenReturn(Optional.of(room))
        whenever(roomPlayerRepository.findByRoomId(roomId)).thenReturn(fourReadyGuests())
        whenever(gameRepository.save(any<Game>())).thenAnswer { invocation ->
            invocation.getArgument<Game>(0).also {
                val field = Game::class.java.getDeclaredField("gameId"); field.isAccessible = true; field.set(it, 99)
            }
        }
        whenever(gamePlayerRepository.saveAll(any<List<GamePlayer>>())).thenAnswer { it.arguments[0] }

        gameService.startGame(hostId, roomId)

        val captor = argumentCaptor<List<GamePlayer>>()
        verify(gamePlayerRepository).saveAll(captor.capture())
        val roles = captor.firstValue.map { it.role }
        assertThat(roles.count { it == PlayerRole.BLACK_WOLF_KING }).isEqualTo(1)
        assertThat(roles.count { it == PlayerRole.WEREWOLF }).isEqualTo(1)
    }


    @Test
    fun `role list deals one MECHANICAL_WOLF inside wolfCount and one MEDIUM`() {
        val room = Room(
            roomId = roomId, roomCode = "XYZW", hostUserId = hostId, totalPlayers = 4, wolfCount = 2,
            hasMechanicalWolf = true, hasMedium = true,
        ).also { it.status = RoomStatus.WAITING }
        whenever(roomRepository.findByIdForUpdate(roomId)).thenReturn(Optional.of(room))
        whenever(roomPlayerRepository.findByRoomId(roomId)).thenReturn(fourReadyGuests())
        whenever(gameRepository.save(any<Game>())).thenAnswer { invocation ->
            invocation.getArgument<Game>(0).also {
                val field = Game::class.java.getDeclaredField("gameId"); field.isAccessible = true; field.set(it, 99)
            }
        }
        whenever(gamePlayerRepository.saveAll(any<List<GamePlayer>>())).thenAnswer { it.arguments[0] }

        gameService.startGame(hostId, roomId)

        val captor = argumentCaptor<List<GamePlayer>>()
        verify(gamePlayerRepository).saveAll(captor.capture())
        val roles = captor.firstValue.map { it.role }
        assertThat(roles.count { it == PlayerRole.MECHANICAL_WOLF }).isEqualTo(1)
        assertThat(roles.count { it.isWolf }).isEqualTo(room.wolfCount)
        assertThat(roles.count { it == PlayerRole.MEDIUM }).isEqualTo(1)
    }

    // ── role-pick gate and dealing ────────────────────────────────────────────

    private fun stubSaves() {
        whenever(gameRepository.save(any<Game>())).thenAnswer { invocation ->
            invocation.getArgument<Game>(0).also {
                val field = Game::class.java.getDeclaredField("gameId"); field.isAccessible = true; field.set(it, 99)
            }
        }
        whenever(gamePlayerRepository.saveAll(any<List<GamePlayer>>())).thenAnswer { it.arguments[0] }
    }

    @Test
    fun `startGame rejects a room stored with both MECHANICAL_WOLF and KNIGHT`() {
        // A room saved before the two became exclusive can still hold both flags.
        val room = waitingRoom().also { it.hasMechanicalWolf = true; it.hasKnight = true }
        whenever(roomRepository.findByIdForUpdate(roomId)).thenReturn(Optional.of(room))

        val result = gameService.startGame(hostId, roomId)

        assertThat((result as GameActionResult.Rejected).reason).isEqualTo("Mechanical Wolf and Knight cannot be on the same board")
        verifyNoInteractions(gameRepository)
    }

    @Test
    fun `startGame rejects a room stored with both MECHANICAL_WOLF and GRAVEKEEPER`() {
        val room = waitingRoom().also { it.hasMechanicalWolf = true; it.hasGravekeeper = true }
        whenever(roomRepository.findByIdForUpdate(roomId)).thenReturn(Optional.of(room))

        val result = gameService.startGame(hostId, roomId)

        assertThat((result as GameActionResult.Rejected).reason).isEqualTo("Mechanical Wolf and Gravekeeper cannot be on the same board")
        verifyNoInteractions(gameRepository)
    }

    @Test
    fun `G10 - startGame rejects a room stored with both MECHANICAL_WOLF and GARGOYLE`() {
        val room = waitingRoom().also { it.hasMechanicalWolf = true; it.hasGargoyle = true }
        whenever(roomRepository.findByIdForUpdate(roomId)).thenReturn(Optional.of(room))

        val result = gameService.startGame(hostId, roomId)

        assertThat((result as GameActionResult.Rejected).reason).isEqualTo("Mechanical Wolf and Gargoyle cannot be on the same board")
        verifyNoInteractions(gameRepository)
    }

    @Test
    fun `startGame rejects a room stored with both MECHANICAL_WOLF and MIXED_BLOOD`() {
        val room = waitingRoom().also { it.hasMechanicalWolf = true; it.hasMixedBlood = true }
        whenever(roomRepository.findByIdForUpdate(roomId)).thenReturn(Optional.of(room))

        val result = gameService.startGame(hostId, roomId)

        assertThat((result as GameActionResult.Rejected).reason).isEqualTo("Mechanical Wolf and Mixed Blood cannot be on the same board")
        verifyNoInteractions(gameRepository)
    }

    @Test
    fun `startGame rejects a room stored with both KNIGHT and GRAVEKEEPER`() {
        val room = waitingRoom().also { it.hasKnight = true; it.hasGravekeeper = true }
        whenever(roomRepository.findByIdForUpdate(roomId)).thenReturn(Optional.of(room))

        val result = gameService.startGame(hostId, roomId)

        assertThat((result as GameActionResult.Rejected).reason).isEqualTo("Knight and Gravekeeper cannot be on the same board")
        verifyNoInteractions(gameRepository)
    }

    @Test
    fun `startGame rejects when perks allowed and any player (host included) has rolePick null`() {
        whenever(roomRepository.findByIdForUpdate(roomId)).thenReturn(Optional.of(waitingRoom()))
        val players = fourReadyGuests().also { it[0].rolePick = null } // the host
        whenever(roomPlayerRepository.findByRoomId(roomId)).thenReturn(players)

        val result = gameService.startGame(hostId, roomId)

        assertThat((result as GameActionResult.Rejected).reason).isEqualTo("Every player must choose a role-pick card")
        verifyNoInteractions(gameRepository)
    }

    @Test
    fun `startGame with perksAllowed=false ignores rolePick`() {
        val room = waitingRoom().also { it.config = GameConfig(perksAllowed = false) }
        whenever(roomRepository.findByIdForUpdate(roomId)).thenReturn(Optional.of(room))
        whenever(roomPlayerRepository.findByRoomId(roomId)).thenReturn(fourReadyGuests().onEach { it.rolePick = null })
        whenever(perkService.bindForDeal(roomId, 99)).thenReturn(mapOf("guest:1" to RolePickChoice.WOLF))
        stubSaves()

        repeat(20) {
            assertThat(gameService.startGame(hostId, roomId)).isInstanceOf(GameActionResult.Success::class.java)
            room.status = RoomStatus.WAITING
        }

        // A bound card must not steer the deal when perks are off: guest:1 is not the wolf every time.
        val captor = argumentCaptor<List<GamePlayer>>()
        verify(gamePlayerRepository, times(20)).saveAll(captor.capture())
        assertThat(captor.allValues.map { dealt -> dealt.single { it.userId == "guest:1" }.role.isWolf }).contains(false)
    }

    @Test
    fun `startGame binds the cards before it deals and deals only the bound picks`() {
        // 4 seats, 1 wolf: guest:1's bound WOLF card must land on the only wolf seat.
        val room = Room(roomId = roomId, roomCode = "XYZW", hostUserId = hostId, totalPlayers = 4, wolfCount = 1)
            .also { it.status = RoomStatus.WAITING }
        whenever(roomRepository.findByIdForUpdate(roomId)).thenReturn(Optional.of(room))
        whenever(roomPlayerRepository.findByRoomId(roomId)).thenReturn(fourReadyGuests())
        whenever(perkService.bindForDeal(roomId, 99)).thenReturn(mapOf("guest:1" to RolePickChoice.WOLF))
        stubSaves()

        repeat(20) { gameService.startGame(hostId, roomId); room.status = RoomStatus.WAITING }

        val order = inOrder(perkService, gamePlayerRepository)
        order.verify(perkService).bindForDeal(roomId, 99)
        order.verify(gamePlayerRepository).saveAll(any<List<GamePlayer>>())
        val captor = argumentCaptor<List<GamePlayer>>()
        verify(gamePlayerRepository, times(20)).saveAll(captor.capture())
        captor.allValues.forEach { dealt ->
            assertThat(dealt.single { it.userId == "guest:1" }.role.isWolf).isTrue()
        }
    }

    @Test
    fun `startGame never deals a role pick the bind did not keep`() {
        // Audit #6, interleaving B: a kick refunds guest:1's WOLF card after a pre-bind read saw it.
        // The bind keeps nothing, so the deal must not use the card.
        val room = Room(roomId = roomId, roomCode = "XYZW", hostUserId = hostId, totalPlayers = 4, wolfCount = 1)
            .also { it.status = RoomStatus.WAITING }
        whenever(roomRepository.findByIdForUpdate(roomId)).thenReturn(Optional.of(room))
        whenever(roomPlayerRepository.findByRoomId(roomId)).thenReturn(fourReadyGuests())
        lenient().`when`(perkService.liveRolePicks(roomId)).thenReturn(mapOf("guest:1" to RolePickChoice.WOLF))
        stubSaves()

        repeat(20) { gameService.startGame(hostId, roomId); room.status = RoomStatus.WAITING }

        val captor = argumentCaptor<List<GamePlayer>>()
        verify(gamePlayerRepository, times(20)).saveAll(captor.capture())
        // Without the card guest:1 is the wolf 1 time in 4; 20 wolves in a row means the card was dealt.
        assertThat(captor.allValues.map { dealt -> dealt.single { it.userId == "guest:1" }.role.isWolf }).contains(false)
    }
}
