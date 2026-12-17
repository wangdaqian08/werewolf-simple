package com.werewolf.unit.service

import com.werewolf.game.GameContext
import com.werewolf.game.action.GameActionRequest
import com.werewolf.game.action.GameActionResult
import com.werewolf.game.night.NightOrchestrator
import com.werewolf.game.phase.DayRevealAdvancer
import com.werewolf.game.phase.GamePhasePipeline
import com.werewolf.game.timer.HostTimerService
import com.werewolf.model.*
import com.werewolf.repository.GamePlayerRepository
import com.werewolf.repository.GameRepository
import com.werewolf.repository.NightPhaseRepository
import com.werewolf.repository.SheriffElectionRepository
import com.werewolf.service.ActionLogService
import com.werewolf.service.GameContextLoader
import com.werewolf.service.SheriffService
import com.werewolf.service.StompPublisher
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.InjectMocks
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@ExtendWith(MockitoExtension::class)
class GamePhasePipelineDayTest {

    @Mock lateinit var gameRepository: GameRepository
    @Mock lateinit var gamePlayerRepository: GamePlayerRepository
    @Mock lateinit var nightPhaseRepository: NightPhaseRepository
    @Mock lateinit var sheriffElectionRepository: SheriffElectionRepository
    @Mock lateinit var stompPublisher: StompPublisher
    @Mock lateinit var contextLoader: GameContextLoader
    @Mock lateinit var sheriffService: SheriffService
    @Mock lateinit var nightOrchestrator: NightOrchestrator
    @Mock lateinit var actionLogService: ActionLogService
    @Mock lateinit var hostTimerService: HostTimerService
    @Mock lateinit var dayRevealAdvancer: DayRevealAdvancer
    @InjectMocks lateinit var pipeline: GamePhasePipeline

    private val gameId = 10
    private val hostId = "host:001"
    private val guestId = "guest:001"

    private fun game(
        phase: GamePhase = GamePhase.DAY_DISCUSSION,
        subPhase: String? = DaySubPhase.RESULT_HIDDEN.name,
    ) = Game(roomId = 1, hostUserId = hostId).also {
        val f = Game::class.java.getDeclaredField("gameId"); f.isAccessible = true; f.set(it, gameId)
        it.phase = phase
        it.subPhase = subPhase
        it.dayNumber = 2
    }

    private fun room() = Room(roomCode = "ABCD", hostUserId = hostId, totalPlayers = 6)

    private fun ctx(game: Game = game()) = GameContext(game, room(), emptyList())

    private fun req(actorId: String, actionType: ActionType) =
        GameActionRequest(gameId = gameId, actorUserId = actorId, actionType = actionType)

    // ── revealNightResult ────────────────────────────────────────────────────

    @Test
    fun `revealNightResult - rejected when actor is not host`() {
        val result = pipeline.revealNightResult(req(guestId, ActionType.REVEAL_NIGHT_RESULT), ctx())

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat((result as GameActionResult.Rejected).reason).contains("Only host")
    }

    @Test
    fun `revealNightResult - rejected when not in DAY phase`() {
        val game = game(phase = GamePhase.DAY_VOTING)
        val result = pipeline.revealNightResult(req(hostId, ActionType.REVEAL_NIGHT_RESULT), ctx(game))

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat((result as GameActionResult.Rejected).reason).contains("Not in DAY phase")
    }

    @Test
    fun `revealNightResult - rejected when result already revealed`() {
        val game = game(subPhase = DaySubPhase.RESULT_REVEALED.name)
        val result = pipeline.revealNightResult(req(hostId, ActionType.REVEAL_NIGHT_RESULT), ctx(game))

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat((result as GameActionResult.Rejected).reason).contains("already revealed")
    }

    @Test
    fun `revealNightResult - success, subPhase changes to RESULT_REVEALED and broadcast sent`() {
        val game = game()
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        whenever(dayRevealAdvancer.nextSubPhase(gameId)).thenReturn(DaySubPhase.RESULT_REVEALED)

        val result = pipeline.revealNightResult(req(hostId, ActionType.REVEAL_NIGHT_RESULT), ctx(game))

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        assertThat(game.subPhase).isEqualTo(DaySubPhase.RESULT_REVEALED.name)
        verify(gameRepository).save(game)
        verify(stompPublisher).broadcastGameAfterCommit(eq(gameId), any())
    }

    @Test
    fun `revealNightResult - NightResult broadcast lists the dead in seat order, not userId order`() {
        val game = game()
        val a = GamePlayer(gameId = gameId, userId = "u2", seatIndex = 2, role = PlayerRole.VILLAGER)
        val b = GamePlayer(gameId = gameId, userId = "u3", seatIndex = 1, role = PlayerRole.VILLAGER)
        val np = NightPhase(gameId = gameId, dayNumber = 2)
        whenever(nightPhaseRepository.findByGameIdAndDayNumber(gameId, 2)).thenReturn(java.util.Optional.of(np))
        // computeKills hands back userId order.
        whenever(nightOrchestrator.computePendingKills(gameId, np)).thenReturn(listOf("u2", "u3"))
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        whenever(dayRevealAdvancer.nextSubPhase(gameId)).thenReturn(DaySubPhase.RESULT_REVEALED)

        pipeline.revealNightResult(
            req(hostId, ActionType.REVEAL_NIGHT_RESULT),
            GameContext(game, room(), listOf(a, b)),
        )

        val captor = org.mockito.kotlin.argumentCaptor<com.werewolf.game.DomainEvent>()
        verify(stompPublisher, org.mockito.kotlin.atLeastOnce()).broadcastGameAfterCommit(eq(gameId), captor.capture())
        val nightResult = captor.allValues.filterIsInstance<com.werewolf.game.DomainEvent.NightResult>().single()
        assertThat(nightResult.kills).containsExactly("u3", "u2")
    }

    @Test
    fun `revealNightResult - Q2 a night 殉情 records CHARM_DEATH with the 狼美人 and the victim`() {
        val game = game()
        val beauty = GamePlayer(gameId = gameId, userId = "b", seatIndex = 1, role = PlayerRole.WOLF_BEAUTY)
        val victim = GamePlayer(gameId = gameId, userId = "x", seatIndex = 2, role = PlayerRole.SEER)
        val np = NightPhase(gameId = gameId, dayNumber = 2).also {
            it.witchPoisonTargetUserId = "b"
            it.wolfBeautyCharmUserId = "x"
        }
        whenever(nightPhaseRepository.findByGameIdAndDayNumber(gameId, 2)).thenReturn(java.util.Optional.of(np))
        whenever(nightOrchestrator.computePendingKills(gameId, np)).thenReturn(listOf("b", "x"))
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        whenever(dayRevealAdvancer.nextSubPhase(gameId)).thenReturn(DaySubPhase.RESULT_REVEALED)

        pipeline.revealNightResult(req(hostId, ActionType.REVEAL_NIGHT_RESULT), GameContext(game, room(), listOf(beauty, victim)))

        verify(actionLogService).recordNightDeaths(gameId, 2, listOf("b", "x"))
        verify(actionLogService).recordCharmDeath(gameId, 2, "b", "x")
    }

    @Test
    fun `revealNightResult - no CHARM_DEATH when the 狼美人 survives the night`() {
        val game = game()
        val beauty = GamePlayer(gameId = gameId, userId = "b", seatIndex = 1, role = PlayerRole.WOLF_BEAUTY)
        val other = GamePlayer(gameId = gameId, userId = "v", seatIndex = 2, role = PlayerRole.VILLAGER)
        val np = NightPhase(gameId = gameId, dayNumber = 2).also { it.wolfBeautyCharmUserId = "v" }
        whenever(nightPhaseRepository.findByGameIdAndDayNumber(gameId, 2)).thenReturn(java.util.Optional.of(np))
        whenever(nightOrchestrator.computePendingKills(gameId, np)).thenReturn(listOf("v"))
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        whenever(dayRevealAdvancer.nextSubPhase(gameId)).thenReturn(DaySubPhase.RESULT_REVEALED)

        pipeline.revealNightResult(req(hostId, ActionType.REVEAL_NIGHT_RESULT), GameContext(game, room(), listOf(beauty, other)))

        verify(actionLogService, never()).recordCharmDeath(any(), any(), any(), any())
    }

    // ── dayAdvance ───────────────────────────────────────────────────────────

    @Test
    fun `dayAdvance - rejected when actor is not host`() {
        val game = game(subPhase = DaySubPhase.RESULT_REVEALED.name)
        val result = pipeline.dayAdvance(req(guestId, ActionType.DAY_ADVANCE), ctx(game))

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat((result as GameActionResult.Rejected).reason).contains("Only host")
    }

    @Test
    fun `dayAdvance - rejected when not in DAY phase`() {
        val game = game(phase = GamePhase.NIGHT)
        val result = pipeline.dayAdvance(req(hostId, ActionType.DAY_ADVANCE), ctx(game))

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat((result as GameActionResult.Rejected).reason).contains("Not in DAY phase")
    }

    @Test
    fun `dayAdvance - rejected when subPhase is not RESULT_REVEALED`() {
        val game = game(subPhase = DaySubPhase.RESULT_HIDDEN.name)
        val result = pipeline.dayAdvance(req(hostId, ActionType.DAY_ADVANCE), ctx(game))

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat((result as GameActionResult.Rejected).reason).contains("Reveal the night result")
    }

    @Test
    fun `dayAdvance - rejected after a wolf self-destructed (the day ends without a vote)`() {
        val game = game(subPhase = DaySubPhase.RESULT_REVEALED.name).also { it.daySkipVoting = true }
        val result = pipeline.dayAdvance(req(hostId, ActionType.DAY_ADVANCE), ctx(game))

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat(game.phase).isEqualTo(GamePhase.DAY_DISCUSSION)
        verify(gameRepository, never()).save(any<Game>())
    }

    @Test
    fun `dayAdvance - rejected while a speech is still to come`() {
        for ((order, idx) in listOf(null to null, "u1,u2" to 0, "u1,u2" to 1)) {
            val game = game(subPhase = DaySubPhase.RESULT_REVEALED.name).also { it.speechOrder = order; it.speechIdx = idx }
            val result = pipeline.dayAdvance(req(hostId, ActionType.DAY_ADVANCE), ctx(game))
            assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
            assertThat(game.phase).isEqualTo(GamePhase.DAY_DISCUSSION)
        }
    }

    @Test
    fun `dayAdvance - success, transitions to VOTING phase and broadcasts`() {
        val game = game(subPhase = DaySubPhase.RESULT_REVEALED.name).also { it.speechOrder = "u1,u2"; it.speechIdx = 2 }
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }

        val result = pipeline.dayAdvance(req(hostId, ActionType.DAY_ADVANCE), ctx(game))

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        assertThat(game.phase).isEqualTo(GamePhase.DAY_VOTING)
        assertThat(game.subPhase).isEqualTo(VotingSubPhase.VOTING.name)
        verify(gameRepository).save(game)
        verify(stompPublisher).broadcastGame(eq(gameId), any())
    }
}
