package com.werewolf.unit.service

import com.werewolf.game.DomainEvent
import com.werewolf.game.GameContext
import com.werewolf.game.action.GameActionRequest
import com.werewolf.game.action.GameActionResult
import com.werewolf.game.night.NightOrchestrator
import com.werewolf.game.night.NightTurnLedger
import com.werewolf.game.phase.WinConditionChecker
import com.werewolf.game.role.RoleHandler
import com.werewolf.model.*
import com.werewolf.repository.GamePlayerRepository
import com.werewolf.repository.GameRepository
import com.werewolf.repository.NightPhaseRepository
import com.werewolf.service.GameContextLoader
import com.werewolf.service.StompPublisher
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.time.delay
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.*
import org.mockito.quality.Strictness
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.time.Duration
import java.util.*

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class NightOrchestratorTest {

    @Mock lateinit var gameRepository: GameRepository
    @Mock lateinit var gamePlayerRepository: GamePlayerRepository
    @Mock lateinit var nightPhaseRepository: NightPhaseRepository
    @Mock lateinit var winConditionChecker: WinConditionChecker
    @Mock lateinit var stompPublisher: StompPublisher
    @Mock lateinit var contextLoader: GameContextLoader
    @Mock lateinit var audioService: com.werewolf.service.AudioService
    @Mock lateinit var actionLogService: com.werewolf.service.ActionLogService

    private lateinit var nightOrchestrator: NightOrchestrator

    private val gameId = 1
    private val hostId = "host:001"

    @BeforeEach
    fun setUp() {
        // Initialize RoleRegistry for tests
        com.werewolf.audio.RoleRegistry.registerAll(
            listOf(
                com.werewolf.audio.impl.WerewolfAudioConfig(),
                com.werewolf.audio.impl.SeerAudioConfig(),
                com.werewolf.audio.impl.WitchAudioConfig(),
                com.werewolf.audio.impl.GuardAudioConfig(),
                com.werewolf.audio.impl.HunterAudioConfig(),
                com.werewolf.audio.impl.IdiotAudioConfig(),
                com.werewolf.audio.impl.VillagerAudioConfig()
            )
        )
        nightOrchestrator = makeOrchestrator(emptyList())
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private fun makeOrchestrator(handlers: List<RoleHandler>, checker: WinConditionChecker = winConditionChecker) = NightOrchestrator(
        handlers = handlers,
        gameRepository = gameRepository,
        gamePlayerRepository = gamePlayerRepository,
        nightPhaseRepository = nightPhaseRepository,
        sheriffElectionRepository = mock(),
        winConditionChecker = checker,
        stompPublisher = stompPublisher,
        contextLoader = contextLoader,
        audioService = audioService,
        coroutineScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default),
        actionLogService = actionLogService,
        timing = com.werewolf.config.GameTimingProperties(),
        rewardSettlementService = mock(),
        perkService = mock(lenient = true) { on { night1ImmuneUserIds(any()) } doReturn emptySet() },
        nightTurnLedger = NightTurnLedger(),
    )

    private fun mockAudioServiceForDayTransition(r: Room) {
        val audioSequence = AudioSequence(
            id = "$gameId-${System.currentTimeMillis()}-DAY",
            phase = GamePhase.DAY_DISCUSSION,
            subPhase = DaySubPhase.RESULT_HIDDEN.name,
            audioFiles = listOf("day_time.mp3"),
            priority = 10,
            timestamp = System.currentTimeMillis()
        )
        whenever(audioService.calculatePhaseTransition(
            eq(gameId),
            eq(GamePhase.NIGHT),
            eq(GamePhase.DAY_DISCUSSION),
            eq(null),
            eq(DaySubPhase.RESULT_HIDDEN.name),
            eq(r)
        )).thenReturn(audioSequence)
    }

    private fun mockAudioServiceForNightSubPhaseTransition(oldSubPhase: NightSubPhase?, newSubPhase: NightSubPhase) {
        val audioSequence = AudioSequence(
            id = "$gameId-${System.currentTimeMillis()}-NIGHT-TRANSITION",
            phase = GamePhase.NIGHT,
            subPhase = newSubPhase.name,
            audioFiles = if (oldSubPhase != null) {
                listOf("wolf_close_eyes.mp3", "seer_open_eyes.mp3")
            } else {
                listOf("seer_open_eyes.mp3")
            },
            priority = 5,
            timestamp = System.currentTimeMillis()
        )
        whenever(audioService.calculateNightSubPhaseTransition(
            eq(gameId),
            eq(oldSubPhase),
            eq(newSubPhase)
        )).thenReturn(audioSequence)
    }

    private fun mockAudioServiceForNightTransition(r: Room, initialSubPhase: NightSubPhase) {
        val audioSequence = AudioSequence(
            id = "$gameId-${System.currentTimeMillis()}-NIGHT",
            phase = GamePhase.NIGHT,
            subPhase = initialSubPhase.name,
            audioFiles = if (initialSubPhase == NightSubPhase.WAITING) emptyList() else listOf("goes_dark_close_eyes.mp3"),
            priority = 10,
            timestamp = System.currentTimeMillis()
        )
        whenever(audioService.calculatePhaseTransition(
            eq(gameId),
            eq(GamePhase.DAY_DISCUSSION),
            eq(GamePhase.NIGHT),
            eq(null),
            eq(initialSubPhase.name),
            eq(r)
        )).thenReturn(audioSequence)
    }

    private fun game() = Game(roomId = 1, hostUserId = hostId).also {
        val f = Game::class.java.getDeclaredField("gameId"); f.isAccessible = true; f.set(it, gameId)
        it.phase = GamePhase.NIGHT
        it.dayNumber = 1
    }

    // hasSheriff defaults to FALSE in tests so resolveNightKills lands on the
    // DAY_DISCUSSION/RESULT_HIDDEN branch (the simpler one most assertions
    // were written against). Tests that exercise the SHERIFF_ELECTION
    // auto-trigger (Variant B) pass hasSheriff = true explicitly.
    private fun room(
        hasSeer: Boolean = false,
        hasWitch: Boolean = false,
        hasGuard: Boolean = false,
        hasSheriff: Boolean = false,
        winCondition: WinConditionMode = WinConditionMode.CLASSIC,
    ) = Room(
        roomCode = "ABCD",
        hostUserId = hostId,
        totalPlayers = 6,
        hasSeer = hasSeer,
        hasWitch = hasWitch,
        hasGuard = hasGuard,
        hasSheriff = hasSheriff,
        winCondition = winCondition,
    )

    private fun player(userId: String, seat: Int, role: PlayerRole = PlayerRole.VILLAGER, alive: Boolean = true) =
        GamePlayer(gameId = gameId, userId = userId, seatIndex = seat, role = role).also { it.alive = alive }

    private fun nightPhase(
        wolfTarget: String? = null,
        guardTarget: String? = null,
        antidoteUsed: Boolean = false,
        poisonTarget: String? = null,
    ) = NightPhase(gameId = gameId, dayNumber = 1).also {
        it.wolfTargetUserId = wolfTarget
        it.guardTargetUserId = guardTarget
        it.witchAntidoteUsed = antidoteUsed
        it.witchPoisonTargetUserId = poisonTarget
    }

    private fun ctx(vararg players: GamePlayer, roomOverride: Room? = null) = GameContext(game(), roomOverride ?: room(), players.toList())

    /** Minimal stub handler for night sequence testing. */
    private fun stubHandler(r: PlayerRole, vararg phases: NightSubPhase) = object : RoleHandler {
        override val role = r
        override fun acceptedActions(phase: GamePhase, subPhase: String?) = emptySet<ActionType>()
        override fun handle(action: GameActionRequest, context: GameContext) = GameActionResult.Success()
        override fun nightSubPhases() = phases.toList()
    }

    // ── startNightPhase ────────────────────────────────────────────────────────────

    @Test
    fun `startNightPhase - creates NightPhase with correct dayNumber and prevGuardTarget`() {
        val wolf = player("u1", 1, PlayerRole.WEREWOLF)
        val r = room()
        val context = GameContext(game(), r, listOf(wolf))
        whenever(contextLoader.load(gameId)).thenReturn(context)
        whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        mockAudioServiceForNightTransition(r, NightSubPhase.WEREWOLF_PICK)

        runBlocking {
            nightOrchestrator.startNightPhase(gameId, newDayNumber = 2, previousGuardTarget = "u1").join()
        }

        val captor = argumentCaptor<NightPhase>()
        verify(nightPhaseRepository).save(captor.capture())
        assertThat(captor.firstValue.dayNumber).isEqualTo(2)
        assertThat(captor.firstValue.prevGuardTargetUserId).isEqualTo("u1")
    }

    @Test
    fun `startNightPhase - sets game phase to NIGHT and saves`() {
        val wolf = player("u1", 1, PlayerRole.WEREWOLF)
        val r = room()
        val context = GameContext(game(), r, listOf(wolf))
        whenever(contextLoader.load(gameId)).thenReturn(context)
        whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        mockAudioServiceForNightTransition(r, NightSubPhase.WEREWOLF_PICK)

        runBlocking {
            nightOrchestrator.startNightPhase(gameId, newDayNumber = 2).join()
        }

        val captor = argumentCaptor<Game>()
        verify(gameRepository).save(captor.capture())
        assertThat(captor.firstValue.phase).isEqualTo(GamePhase.NIGHT)
        assertThat(captor.firstValue.dayNumber).isEqualTo(2)
    }

    @Test
    fun `startNightPhase - broadcasts PhaseChanged with NIGHT`() {
        val wolf = player("u1", 1, PlayerRole.WEREWOLF)
        val r = room()
        val context = GameContext(game(), r, listOf(wolf))
        whenever(contextLoader.load(gameId)).thenReturn(context)
        whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        mockAudioServiceForNightTransition(r, NightSubPhase.WEREWOLF_PICK)

        runBlocking {
            nightOrchestrator.startNightPhase(gameId, newDayNumber = 1).join()
        }

        val captor = argumentCaptor<DomainEvent>()
        verify(stompPublisher, atLeastOnce()).broadcastGame(eq(gameId), captor.capture())
        assertThat(captor.allValues.any { it is DomainEvent.PhaseChanged }).isTrue()
        val phaseChangedEvent = captor.allValues.first { it is DomainEvent.PhaseChanged } as DomainEvent.PhaseChanged
        assertThat(phaseChangedEvent.phase).isEqualTo(GamePhase.NIGHT)
    }

    @Test
    fun `startNightPhase without withWaiting - first sub-phase is WEREWOLF_PICK (wolf always present)`() {
        val wolfHandler = stubHandler(PlayerRole.WEREWOLF, NightSubPhase.WEREWOLF_PICK)
        val orchestrator = makeOrchestrator(listOf(wolfHandler))
        val wolf = player("u1", 1, PlayerRole.WEREWOLF)
        val r = room()
        val context = GameContext(game(), r, listOf(wolf))
        whenever(contextLoader.load(gameId)).thenReturn(context)
        whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        mockAudioServiceForNightTransition(r, NightSubPhase.WEREWOLF_PICK)

        runBlocking {
            orchestrator.startNightPhase(gameId, newDayNumber = 1, withWaiting = false).join()
        }

        val captor = argumentCaptor<NightPhase>()
        verify(nightPhaseRepository).save(captor.capture())
        assertThat(captor.firstValue.subPhase).isEqualTo(NightSubPhase.WEREWOLF_PICK)
    }

    @Test
    fun `startNightPhase with withWaiting=true - sub-phase starts as WAITING`() {
        val wolf = player("u1", 1, PlayerRole.WEREWOLF)
        val r = room()
        val context = GameContext(game(), r, listOf(wolf))
        whenever(contextLoader.load(gameId)).thenReturn(context)
        whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        mockAudioServiceForNightTransition(r, NightSubPhase.WAITING)

        nightOrchestrator.startNightPhase(gameId, newDayNumber = 1, withWaiting = true)
        Thread.sleep(500) // Allow coroutine to complete initNightInternal

        val captor = argumentCaptor<NightPhase>()
        verify(nightPhaseRepository).save(captor.capture())
        assertThat(captor.firstValue.subPhase).isEqualTo(NightSubPhase.WAITING)
    }

    // ── resolveNightKills ────────────────────────────────────────────────────

    @Test
    fun `resolveNightKills - wolf kills target when no guard, no antidote`() {
        val wolf = player("u1", 1, PlayerRole.WEREWOLF)
        val victim = player("u2", 2)
        val np = nightPhase(wolfTarget = "u2")
        val r = room()
        val initialCtx = ctx(wolf, victim, roomOverride = r)

        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(null)
        mockAudioServiceForDayTransition(r)

        nightOrchestrator.resolveNightKills(initialCtx, np)

        // Variant B: kills are deferred until host clicks REVEAL_NIGHT_RESULT.
        // resolveNightKills only computes the pending kill list; victim stays
        // alive in DB until applyNightKills is called separately.
        assertThat(victim.alive).isTrue()
        verify(gamePlayerRepository, never()).save(victim)
        // The pending kill IS surfaced via computePendingKills for callers
        // (e.g. GamePhasePipeline.revealNightResult) to apply on the host's
        // reveal click.
        assertThat(nightOrchestrator.computePendingKills(gameId, np)).containsExactly("u2")
    }

    @Test
    fun `resolveNightKills - guard protects wolf target, victim survives`() {
        val wolf = player("u1", 1, PlayerRole.WEREWOLF)
        val victim = player("u2", 2)
        val np = nightPhase(wolfTarget = "u2", guardTarget = "u2")
        val r = room()
        val initialCtx = ctx(wolf, victim, roomOverride = r)

        whenever(contextLoader.load(gameId)).thenReturn(ctx(wolf, victim, roomOverride = r))
        whenever(winConditionChecker.check(any(),any(), any(), any(), any())).thenReturn(null)
        mockAudioServiceForDayTransition(r)

        nightOrchestrator.resolveNightKills(initialCtx, np)

        assertThat(victim.alive).isTrue()
        verify(gamePlayerRepository, never()).save(victim)
    }

    @Test
    fun `resolveNightKills - witch antidote saves wolf target`() {
        val wolf = player("u1", 1, PlayerRole.WEREWOLF)
        val victim = player("u2", 2)
        val np = nightPhase(wolfTarget = "u2", antidoteUsed = true)
        val r = room()
        val initialCtx = ctx(wolf, victim, roomOverride = r)

        whenever(contextLoader.load(gameId)).thenReturn(ctx(wolf, victim, roomOverride = r))
        whenever(winConditionChecker.check(any(), any(),any(), any(), any())).thenReturn(null)
        mockAudioServiceForDayTransition(r)

        nightOrchestrator.resolveNightKills(initialCtx, np)

        assertThat(victim.alive).isTrue()
        verify(gamePlayerRepository, never()).save(victim)
    }

    @Test
    fun `resolveNightKills - witch poisons separate target, two players die`() {
        val wolf = player("u1", 1, PlayerRole.WEREWOLF)
        val wolfVictim = player("u2", 2)
        val poisonVictim = player("u3", 3)
        val np = nightPhase(wolfTarget = "u2", poisonTarget = "u3")
        val r = room()
        val initialCtx = ctx(wolf, wolfVictim, poisonVictim, roomOverride = r)

        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "u2")).thenReturn(Optional.of(wolfVictim))
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "u3")).thenReturn(Optional.of(poisonVictim))
        whenever(contextLoader.load(gameId)).thenReturn(
            ctx(wolf, wolfVictim.also { it.alive = false }, poisonVictim.also { it.alive = false }, roomOverride = r)
        )
        whenever(winConditionChecker.check(any(), any(),any(), any(), any())).thenReturn(null)
        mockAudioServiceForDayTransition(r)

        nightOrchestrator.resolveNightKills(initialCtx, np)

        assertThat(wolfVictim.alive).isFalse()
        assertThat(poisonVictim.alive).isFalse()
    }

    @Test
    fun `resolveNightKills - no kills, transitions to DAY_DISCUSSION phase`() {
        val wolf = player("u1", 1, PlayerRole.WEREWOLF)
        val v1 = player("u2", 2)
        val v2 = player("u3", 3)
        val np = nightPhase() // no targets
        val r = room()
        val initialCtx = ctx(wolf, v1, v2, roomOverride = r)

        whenever(contextLoader.load(gameId)).thenReturn(initialCtx)
        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(null)
        mockAudioServiceForDayTransition(r)

        nightOrchestrator.resolveNightKills(initialCtx, np)

        val captor = argumentCaptor<Game>()
        verify(gameRepository).save(captor.capture())
        assertThat(captor.firstValue.phase).isEqualTo(GamePhase.DAY_DISCUSSION)
        assertThat(captor.firstValue.subPhase).isEqualTo(DaySubPhase.RESULT_HIDDEN.name)
    }

    @Test
    fun `resolveNightKills - werewolf wins when wolves outnumber others after kill`() {
        val wolf = player("u1", 1, PlayerRole.WEREWOLF)
        val victim = player("u2", 2)
        val np = nightPhase(wolfTarget = "u2")
        val r = room()
        val initialCtx = ctx(wolf, victim, roomOverride = r)

        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "u2")).thenReturn(Optional.of(victim))
        val afterKillCtx = ctx(wolf, victim.also { it.alive = false }, roomOverride = r)
        whenever(contextLoader.load(gameId)).thenReturn(afterKillCtx)
        whenever(winConditionChecker.check(eq(listOf(wolf)), any(), any(), any(),any())).thenReturn(WinnerSide.WEREWOLF)

        nightOrchestrator.resolveNightKills(initialCtx, np)

        val captor = argumentCaptor<Game>()
        verify(gameRepository).save(captor.capture())
        assertThat(captor.firstValue.phase).isEqualTo(GamePhase.GAME_OVER)
        assertThat(captor.firstValue.winner).isEqualTo(WinnerSide.WEREWOLF)
    }

    @Test
    fun `resolveNightKills - game-over NightResult lists the dead in seat order, not userId order`() {
        // userId order (u2, u3) differs from seat order (u3 sits at 1, u2 at 2).
        val wolf = player("u1", 3, PlayerRole.WEREWOLF)
        val wolfVictim = player("u2", 2)
        val poisonVictim = player("u3", 1)
        val np = nightPhase(wolfTarget = "u2", poisonTarget = "u3")
        val r = room()
        val initialCtx = ctx(wolf, wolfVictim, poisonVictim, roomOverride = r)

        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "u2")).thenReturn(Optional.of(wolfVictim))
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "u3")).thenReturn(Optional.of(poisonVictim))
        whenever(contextLoader.load(gameId)).thenReturn(initialCtx)
        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(WinnerSide.WEREWOLF)

        nightOrchestrator.resolveNightKills(initialCtx, np)

        val captor = argumentCaptor<DomainEvent>()
        verify(stompPublisher, atLeastOnce()).broadcastGame(eq(gameId), captor.capture())
        val nightResult = captor.allValues.filterIsInstance<DomainEvent.NightResult>().single()
        assertThat(nightResult.kills).containsExactly("u3", "u2")
    }

    @Test
    fun `resolveNightKills - game-over NightResult is seat-ordered on the after-commit path too`() {
        val wolf = player("u1", 3, PlayerRole.WEREWOLF)
        val wolfVictim = player("u2", 2)
        val poisonVictim = player("u3", 1)
        val np = nightPhase(wolfTarget = "u2", poisonTarget = "u3")
        val initialCtx = ctx(wolf, wolfVictim, poisonVictim, roomOverride = room())

        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "u2")).thenReturn(Optional.of(wolfVictim))
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "u3")).thenReturn(Optional.of(poisonVictim))
        whenever(contextLoader.load(gameId)).thenReturn(initialCtx)
        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(WinnerSide.WEREWOLF)

        TransactionSynchronizationManager.initSynchronization()
        TransactionSynchronizationManager.setActualTransactionActive(true)
        try {
            nightOrchestrator.resolveNightKills(initialCtx, np)
            // Nothing is broadcast until the transaction commits.
            verify(stompPublisher, never()).broadcastGame(any(), any())
            TransactionSynchronizationManager.getSynchronizations().forEach { it.afterCommit() }
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false)
            TransactionSynchronizationManager.clearSynchronization()
        }

        val captor = argumentCaptor<DomainEvent>()
        verify(stompPublisher, atLeastOnce()).broadcastGame(eq(gameId), captor.capture())
        assertThat(captor.allValues.filterIsInstance<DomainEvent.NightResult>().single().kills)
            .containsExactly("u3", "u2")
    }

    @Test
    fun `resolveNightKills - villagers win when all wolves are dead`() {
        val villager = player("u2", 2)
        val deadWolf = player("u1", 1, PlayerRole.WEREWOLF, alive = false)
        val np = nightPhase()
        val r = room()
        val initialCtx = GameContext(game(), r, listOf(villager, deadWolf))

        val afterCtx = GameContext(game(), r, listOf(villager, deadWolf))
        whenever(contextLoader.load(gameId)).thenReturn(afterCtx)
        whenever(winConditionChecker.check(eq(listOf(villager)), any(), any(), any(), any())).thenReturn(WinnerSide.VILLAGER)

        nightOrchestrator.resolveNightKills(initialCtx, np)

        val captor = argumentCaptor<Game>()
        verify(gameRepository).save(captor.capture())
        assertThat(captor.firstValue.phase).isEqualTo(GamePhase.GAME_OVER)
        assertThat(captor.firstValue.winner).isEqualTo(WinnerSide.VILLAGER)
    }

    // ── resolveNightKills: 殉情 order (W15, Q11, Q12) ──────────────────────────

    /** The night-2 row: the witch poisons the 狼美人 (u1), who charmed [charmed]. */
    private fun charmNight(charmed: String) = NightPhase(gameId = gameId, dayNumber = 2).also {
        it.witchPoisonTargetUserId = "u1"
        it.wolfBeautyCharmUserId = charmed
    }

    /** Resolves [np] with the real win checker and returns the saved winner. */
    private fun resolveWithRealChecker(np: NightPhase, mode: WinConditionMode, vararg players: GamePlayer): WinnerSide? {
        val ctx = GameContext(game(), room(winCondition = mode), players.toList())
        makeOrchestrator(emptyList(), WinConditionChecker()).resolveNightKills(ctx, np)
        val captor = argumentCaptor<Game>()
        verify(gameRepository, atLeastOnce()).save(captor.capture())
        return captor.lastValue.winner
    }

    @Test
    fun `W15 - a last-wolf 狼美人 whose 殉情 takes the last god wins for the wolves`() {
        val winner = resolveWithRealChecker(
            charmNight(charmed = "u2"), WinConditionMode.CLASSIC,
            player("u1", 1, PlayerRole.WOLF_BEAUTY),
            player("u2", 2, PlayerRole.WITCH),
            player("u3", 3, PlayerRole.VILLAGER),
            player("u4", 4, PlayerRole.SEER, alive = false),
        )
        assertThat(winner).isEqualTo(WinnerSide.WEREWOLF)
        verify(actionLogService).recordCharmDeath(gameId, 2, "u1", "u2")
    }

    @Test
    fun `W15 - the villagers win when the 殉情 wipes no side and the 狼美人 was the last wolf`() {
        val winner = resolveWithRealChecker(
            charmNight(charmed = "u3"), WinConditionMode.CLASSIC,
            player("u1", 1, PlayerRole.WOLF_BEAUTY),
            player("u2", 2, PlayerRole.WITCH),
            player("u3", 3, PlayerRole.VILLAGER),
            player("u4", 4, PlayerRole.VILLAGER),
        )
        assertThat(winner).isEqualTo(WinnerSide.VILLAGER)
    }

    @Test
    fun `Q12 - HARD_MODE, two good players left, the 殉情 takes one - no early wolf win, the villagers win`() {
        val winner = resolveWithRealChecker(
            charmNight(charmed = "u3"), WinConditionMode.HARD_MODE,
            player("u1", 1, PlayerRole.WOLF_BEAUTY),
            player("u2", 2, PlayerRole.WITCH),
            player("u3", 3, PlayerRole.VILLAGER),
        )
        assertThat(winner).isEqualTo(WinnerSide.VILLAGER)
    }

    // ── advanceFromWaiting ───────────────────────────────────────────────────

    @Test
    fun `advanceFromWaiting - transitions from WAITING to first sub-phase`() {
        val wolfHandler = stubHandler(PlayerRole.WEREWOLF, NightSubPhase.WEREWOLF_PICK)
        val orchestrator = makeOrchestrator(listOf(wolfHandler))

        val np = NightPhase(gameId = gameId, dayNumber = 1).also {
            it.subPhase = NightSubPhase.WAITING
        }
        val wolf = player("u1", 1, PlayerRole.WEREWOLF)
        val ctx = GameContext(game(), room(), listOf(wolf), nightPhase = np)

        whenever(contextLoader.load(gameId)).thenReturn(ctx)
        whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }
        mockAudioServiceForNightSubPhaseTransition(NightSubPhase.WAITING, NightSubPhase.WEREWOLF_PICK)

        orchestrator.advanceFromWaiting(gameId)

        assertThat(np.subPhase).isEqualTo(NightSubPhase.WEREWOLF_PICK)
        verify(nightPhaseRepository).save(np)
        verify(stompPublisher).broadcastGameAfterCommit(eq(gameId), any<DomainEvent.NightSubPhaseChanged>())
    }

    @Test
    fun `advanceFromWaiting - idempotent when already past WAITING`() {
        val np = NightPhase(gameId = gameId, dayNumber = 1).also {
            it.subPhase = NightSubPhase.WEREWOLF_PICK // already advanced
        }
        val wolf = player("u1", 1, PlayerRole.WEREWOLF)
        val ctx = GameContext(game(), room(), listOf(wolf), nightPhase = np)

        whenever(contextLoader.load(gameId)).thenReturn(ctx)

        nightOrchestrator.advanceFromWaiting(gameId)

        verify(nightPhaseRepository, never()).save(any())
        verify(stompPublisher, never()).broadcastGameAfterCommit(any(), any())
    }

    @Test
    fun `advanceFromWaiting - does nothing when no night phase exists`() {
        val ctx = GameContext(game(), room(), emptyList(), nightPhase = null)
        whenever(contextLoader.load(gameId)).thenReturn(ctx)

        nightOrchestrator.advanceFromWaiting(gameId)

        verify(nightPhaseRepository, never()).save(any())
    }

    // ── advanceToSubPhase ────────────────────────────────────────────────────

    @Test
    fun `advanceToSubPhase - updates sub-phase and broadcasts`() {
        val np = NightPhase(gameId = gameId, dayNumber = 1).also {
            it.subPhase = NightSubPhase.WEREWOLF_PICK
        }
        val wolf = player("u1", 1, PlayerRole.WEREWOLF)
        val ctx = GameContext(game(), room(), listOf(wolf), nightPhase = np)

        whenever(contextLoader.load(gameId)).thenReturn(ctx)
        whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }
        mockAudioServiceForNightSubPhaseTransition(NightSubPhase.WEREWOLF_PICK, NightSubPhase.SEER_PICK)

        nightOrchestrator.advanceToSubPhase(gameId, NightSubPhase.SEER_PICK)

        assertThat(np.subPhase).isEqualTo(NightSubPhase.SEER_PICK)
        verify(nightPhaseRepository).save(np)
        verify(stompPublisher).broadcastGameAfterCommit(eq(gameId), any<DomainEvent.NightSubPhaseChanged>())
    }

    @Test
    fun `advanceToSubPhase - does nothing when targetSubPhase is null`() {
        nightOrchestrator.advanceToSubPhase(gameId, null)

        verify(contextLoader, never()).load(any())
        verify(nightPhaseRepository, never()).save(any())
    }

    @Test
    fun `advanceToSubPhase - does nothing when no night phase exists`() {
        val ctx = GameContext(game(), room(), emptyList(), nightPhase = null)
        whenever(contextLoader.load(gameId)).thenReturn(ctx)

        nightOrchestrator.advanceToSubPhase(gameId, NightSubPhase.SEER_PICK)

        verify(nightPhaseRepository, never()).save(any())
    }

    // ── nightSequence / firstSubPhase ────────────────────────────────────────

    @Test
    fun `nightSequence - wolves-only room returns only WEREWOLF_PICK`() {
        val wolfHandler = stubHandler(PlayerRole.WEREWOLF, NightSubPhase.WEREWOLF_PICK)
        val orchestrator = makeOrchestrator(listOf(wolfHandler))

        val ctx = GameContext(game(), room(), emptyList())
        val sequence = orchestrator.nightSequence(ctx, 1)

        assertThat(sequence).containsExactly(NightSubPhase.WEREWOLF_PICK)
    }

    @Test
    fun `nightSequence - full role room returns correct ordering`() {
        val wolfHandler = stubHandler(PlayerRole.WEREWOLF, NightSubPhase.WEREWOLF_PICK)
        val witchHandler = stubHandler(PlayerRole.WITCH, NightSubPhase.WITCH_ACT)
        val seerHandler = stubHandler(PlayerRole.SEER, NightSubPhase.SEER_PICK, NightSubPhase.SEER_RESULT)
        val guardHandler = stubHandler(PlayerRole.GUARD, NightSubPhase.GUARD_PICK)
        val orchestrator = makeOrchestrator(listOf(wolfHandler, witchHandler, seerHandler, guardHandler))

        val fullRoom = Room(roomCode = "ABCD", hostUserId = hostId, totalPlayers = 12,
            hasSeer = true, hasWitch = true, hasGuard = true)
        val ctx = GameContext(game(), fullRoom, emptyList())
        val sequence = orchestrator.nightSequence(ctx, 1)

        assertThat(sequence).containsExactly(
            NightSubPhase.WEREWOLF_PICK,
            NightSubPhase.WITCH_ACT,
            NightSubPhase.SEER_PICK,
            NightSubPhase.SEER_RESULT,
            NightSubPhase.GUARD_PICK,
        )
    }

    @Test
    fun `medium board sequence`() {
        val orchestrator = makeOrchestrator(listOf(
            stubHandler(PlayerRole.WEREWOLF, NightSubPhase.WEREWOLF_PICK),
            stubHandler(PlayerRole.WITCH, NightSubPhase.WITCH_ACT),
            stubHandler(PlayerRole.MEDIUM, NightSubPhase.MEDIUM_PICK, NightSubPhase.MEDIUM_RESULT),
            stubHandler(PlayerRole.GUARD, NightSubPhase.GUARD_PICK),
        ))
        val r = Room(roomCode = "ABCD", hostUserId = hostId, totalPlayers = 12,
            hasMedium = true, hasWitch = true, hasGuard = true)

        assertThat(orchestrator.nightSequence(GameContext(game(), r, emptyList()), 1)).containsExactly(
            NightSubPhase.WEREWOLF_PICK,
            NightSubPhase.WITCH_ACT,
            NightSubPhase.MEDIUM_PICK,
            NightSubPhase.MEDIUM_RESULT,
            NightSubPhase.GUARD_PICK,
        )
    }

    @Test
    fun `night sequence with every role`() {
        val orchestrator = makeOrchestrator(listOf(
            stubHandler(PlayerRole.WEREWOLF, NightSubPhase.WEREWOLF_PICK),
            stubHandler(PlayerRole.MECHANICAL_WOLF, NightSubPhase.MECH_WOLF_PICK, NightSubPhase.MECH_WOLF_RESULT),
            stubHandler(PlayerRole.WITCH, NightSubPhase.WITCH_ACT),
            stubHandler(PlayerRole.MEDIUM, NightSubPhase.MEDIUM_PICK, NightSubPhase.MEDIUM_RESULT),
            stubHandler(PlayerRole.GUARD, NightSubPhase.GUARD_PICK),
        ))
        val r = Room(roomCode = "ABCD", hostUserId = hostId, totalPlayers = 12,
            hasMechanicalWolf = true, hasWitch = true, hasMedium = true, hasGuard = true)

        assertThat(orchestrator.nightSequence(GameContext(game(), r, emptyList()), 1)).containsExactly(
            NightSubPhase.WEREWOLF_PICK,
            NightSubPhase.MECH_WOLF_PICK,
            NightSubPhase.MECH_WOLF_RESULT,
            NightSubPhase.WITCH_ACT,
            NightSubPhase.MEDIUM_PICK,
            NightSubPhase.MEDIUM_RESULT,
            NightSubPhase.GUARD_PICK,
        )
    }

    @Test
    fun `existing board sequence unchanged`() {
        val orchestrator = makeOrchestrator(listOf(
            stubHandler(PlayerRole.WEREWOLF, NightSubPhase.WEREWOLF_PICK),
            stubHandler(PlayerRole.WITCH, NightSubPhase.WITCH_ACT),
            stubHandler(PlayerRole.SEER, NightSubPhase.SEER_PICK, NightSubPhase.SEER_RESULT),
            stubHandler(PlayerRole.MEDIUM, NightSubPhase.MEDIUM_PICK, NightSubPhase.MEDIUM_RESULT),
            stubHandler(PlayerRole.GUARD, NightSubPhase.GUARD_PICK),
        ))
        val r = Room(roomCode = "ABCD", hostUserId = hostId, totalPlayers = 12,
            hasSeer = true, hasWitch = true, hasGuard = true)

        assertThat(orchestrator.nightSequence(GameContext(game(), r, emptyList()), 1)).containsExactly(
            NightSubPhase.WEREWOLF_PICK,
            NightSubPhase.WITCH_ACT,
            NightSubPhase.SEER_PICK,
            NightSubPhase.SEER_RESULT,
            NightSubPhase.GUARD_PICK,
        )
    }

    @Test
    fun `activeNightRoles adds mechanical wolf and medium when the room has them`() {
        val r = Room(roomCode = "ABCD", hostUserId = hostId, totalPlayers = 12,
            hasMechanicalWolf = true, hasMedium = true)

        assertThat(nightOrchestrator.activeNightRoles(r, 1))
            .containsExactlyInAnyOrder(PlayerRole.WEREWOLF, PlayerRole.MECHANICAL_WOLF, PlayerRole.MEDIUM)
    }

    // ── Gravekeeper ──────────────────────────────────────────────────────────

    private val eliminationHistoryRepository: com.werewolf.repository.EliminationHistoryRepository = mock()

    /** The real handlers, shuffled, then ordered the way Spring injects them: by @Order. */
    private fun realHandlers(vararg extra: RoleHandler): List<RoleHandler> = (
        listOf(
            com.werewolf.game.role.GuardHandler(nightPhaseRepository),
            com.werewolf.game.role.GravekeeperHandler(eliminationHistoryRepository),
            com.werewolf.game.role.WitchHandler(nightPhaseRepository),
            com.werewolf.game.role.WerewolfHandler(nightPhaseRepository),
        ) + extra
    ).sortedWith(org.springframework.core.annotation.AnnotationAwareOrderComparator.INSTANCE)

    private fun gravekeeperRoom(hasSeer: Boolean = true, hasMedium: Boolean = false, hasSheriff: Boolean = false) = Room(
        roomCode = "ABCD", hostUserId = hostId, totalPlayers = 12,
        hasSeer = hasSeer, hasMedium = hasMedium, hasWitch = true, hasGuard = true, hasGravekeeper = true, hasSheriff = hasSheriff,
    ).also { it.config = GameConfig.createDefault() }

    @Test
    fun `sequence puts GRAVEKEEPER_RESULT after the seer and before the guard`() {
        val orchestrator = makeOrchestrator(realHandlers(com.werewolf.game.role.SeerHandler(nightPhaseRepository)))

        assertThat(orchestrator.nightSequence(GameContext(game(), gravekeeperRoom(), emptyList()), 1)).containsExactly(
            NightSubPhase.WEREWOLF_PICK,
            NightSubPhase.WITCH_ACT,
            NightSubPhase.SEER_PICK,
            NightSubPhase.SEER_RESULT,
            NightSubPhase.GRAVEKEEPER_RESULT,
            NightSubPhase.GUARD_PICK,
        )
    }

    @Test
    fun `sequence puts GRAVEKEEPER_RESULT after the medium`() {
        val orchestrator = makeOrchestrator(realHandlers(com.werewolf.game.role.MediumHandler(nightPhaseRepository)))
        val r = gravekeeperRoom(hasSeer = false, hasMedium = true)

        assertThat(orchestrator.nightSequence(GameContext(game(), r, emptyList()), 1)).containsExactly(
            NightSubPhase.WEREWOLF_PICK,
            NightSubPhase.WITCH_ACT,
            NightSubPhase.MEDIUM_PICK,
            NightSubPhase.MEDIUM_RESULT,
            NightSubPhase.GRAVEKEEPER_RESULT,
            NightSubPhase.GUARD_PICK,
        )
    }

    @Test
    fun `sequence is identical with or without an exile and with a dead gravekeeper`() {
        val orchestrator = makeOrchestrator(realHandlers(com.werewolf.game.role.SeerHandler(nightPhaseRepository)))
        val r = gravekeeperRoom()
        val wolf = player("w", 2, PlayerRole.WEREWOLF)
        val day2 = game().also { it.dayNumber = 2 }

        val noExile = orchestrator.nightSequence(GameContext(day2, r, listOf(player("g", 1, PlayerRole.GRAVEKEEPER), wolf)), 2)
        whenever(eliminationHistoryRepository.findByGameIdAndDayNumber(gameId, 1)).thenReturn(
            Optional.of(EliminationHistory(gameId = gameId, dayNumber = 1, eliminatedUserId = "w", eliminatedRole = PlayerRole.WEREWOLF)),
        )
        val withExile = orchestrator.nightSequence(GameContext(day2, r, listOf(player("g", 1, PlayerRole.GRAVEKEEPER), wolf)), 2)
        val deadKeeper = orchestrator.nightSequence(GameContext(day2, r, listOf(player("g", 1, PlayerRole.GRAVEKEEPER, alive = false), wolf)), 2)

        assertThat(noExile).contains(NightSubPhase.GRAVEKEEPER_RESULT)
        assertThat(withExile).isEqualTo(noExile)
        assertThat(deadKeeper).isEqualTo(noExile)
    }

    @Test
    fun `initNight stores the result on the new night row`() {
        val orchestrator = makeOrchestrator(realHandlers())
        val r = gravekeeperRoom(hasSeer = false)
        val context = GameContext(game(), r, listOf(player("g", 1, PlayerRole.GRAVEKEEPER), player("w", 2, PlayerRole.WEREWOLF, alive = false)))
        whenever(contextLoader.load(gameId)).thenReturn(context)
        whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        whenever(eliminationHistoryRepository.findByGameIdAndDayNumber(gameId, 1)).thenReturn(
            Optional.of(EliminationHistory(gameId = gameId, dayNumber = 1, eliminatedUserId = "w", eliminatedRole = PlayerRole.WEREWOLF)),
        )
        mockAudioServiceForNightTransition(r, NightSubPhase.WEREWOLF_PICK)

        orchestrator.initNight(gameId, newDayNumber = 2)

        val captor = argumentCaptor<NightPhase>()
        verify(nightPhaseRepository, atLeastOnce()).save(captor.capture())
        assertThat(captor.firstValue.dayNumber).isEqualTo(2)
        assertThat(captor.firstValue.gravekeeperResult).isEqualTo(GravekeeperResult.WOLF)
        assertThat(captor.firstValue.gravekeeperExiledUserId).isEqualTo("w")
    }

    @Test
    fun `night-init with WAITING still stores NONE for a living gravekeeper`() {
        // Night 1 of a sheriff game: the row is created in WAITING, before any role turn opens.
        val orchestrator = makeOrchestrator(realHandlers())
        val r = gravekeeperRoom(hasSeer = false, hasSheriff = true)
        val context = GameContext(game(), r, listOf(player("g", 1, PlayerRole.GRAVEKEEPER), player("w", 2, PlayerRole.WEREWOLF)))
        whenever(contextLoader.load(gameId)).thenReturn(context)
        whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        mockAudioServiceForNightTransition(r, NightSubPhase.WAITING)

        orchestrator.initNight(gameId, newDayNumber = 1, withWaiting = true)

        val captor = argumentCaptor<NightPhase>()
        verify(nightPhaseRepository, atLeastOnce()).save(captor.capture())
        assertThat(captor.firstValue.subPhase).isEqualTo(NightSubPhase.WAITING)
        assertThat(captor.firstValue.gravekeeperResult).isEqualTo(GravekeeperResult.NONE)
        assertThat(captor.firstValue.gravekeeperExiledUserId).isNull()
    }

    // ── Gargoyle: the first turn of the night ────────────────────────────────

    private fun gargoyleRoom(hasSheriff: Boolean = false) = Room(
        roomCode = "ABCD", hostUserId = hostId, totalPlayers = 12,
        hasSeer = true, hasWitch = true, hasHunter = true, hasGravekeeper = true, hasGargoyle = true, hasSheriff = hasSheriff,
    ).also { it.config = GameConfig.createDefault() }

    @Test
    fun `G9 - full night order puts the gargoyle first, then wolves, witch, seer, gravekeeper, guard`() {
        val orchestrator = makeOrchestrator(
            realHandlers(
                com.werewolf.game.role.SeerHandler(nightPhaseRepository),
                com.werewolf.game.role.GargoyleHandler(nightPhaseRepository),
            ),
        )
        val r = gargoyleRoom().also { it.hasGuard = true }

        assertThat(orchestrator.nightSequence(GameContext(game(), r, emptyList()), 1)).containsExactly(
            NightSubPhase.GARGOYLE_PICK,
            NightSubPhase.GARGOYLE_RESULT,
            NightSubPhase.WEREWOLF_PICK,
            NightSubPhase.WITCH_ACT,
            NightSubPhase.SEER_PICK,
            NightSubPhase.SEER_RESULT,
            NightSubPhase.GRAVEKEEPER_RESULT,
            NightSubPhase.GUARD_PICK,
        )
    }

    @Test
    fun `W2 - the wolf beauty wakes right after the wolves, before the witch`() {
        val orchestrator = makeOrchestrator(
            realHandlers(
                com.werewolf.game.role.SeerHandler(nightPhaseRepository),
                com.werewolf.game.role.GargoyleHandler(nightPhaseRepository),
                com.werewolf.game.role.WolfBeautyHandler(nightPhaseRepository),
            ),
        )
        val r = gargoyleRoom().also { it.hasGuard = true; it.hasWolfBeauty = true }

        assertThat(orchestrator.nightSequence(GameContext(game(), r, emptyList()), 1)).containsExactly(
            NightSubPhase.GARGOYLE_PICK,
            NightSubPhase.GARGOYLE_RESULT,
            NightSubPhase.WEREWOLF_PICK,
            NightSubPhase.WOLF_BEAUTY_PICK,
            NightSubPhase.WITCH_ACT,
            NightSubPhase.SEER_PICK,
            NightSubPhase.SEER_RESULT,
            NightSubPhase.GRAVEKEEPER_RESULT,
            NightSubPhase.GUARD_PICK,
        )
        // Without the role in the room the step is absent.
        assertThat(orchestrator.nightSequence(GameContext(game(), r.also { it.hasWolfBeauty = false }, emptyList()), 1))
            .doesNotContain(NightSubPhase.WOLF_BEAUTY_PICK)
    }

    @Test
    fun `G9 - the gargoyle's turn is before the medium's and the guard's`() {
        val orchestrator = makeOrchestrator(
            realHandlers(
                com.werewolf.game.role.MediumHandler(nightPhaseRepository),
                com.werewolf.game.role.GargoyleHandler(nightPhaseRepository),
            ),
        )
        val r = gargoyleRoom().also { it.hasSeer = false; it.hasMedium = true; it.hasGravekeeper = false; it.hasGuard = true }

        assertThat(orchestrator.nightSequence(GameContext(game(), r, emptyList()), 1)).containsExactly(
            NightSubPhase.GARGOYLE_PICK,
            NightSubPhase.GARGOYLE_RESULT,
            NightSubPhase.WEREWOLF_PICK,
            NightSubPhase.WITCH_ACT,
            NightSubPhase.MEDIUM_PICK,
            NightSubPhase.MEDIUM_RESULT,
            NightSubPhase.GUARD_PICK,
        )
    }

    @Test
    fun `a room without the gargoyle still opens on WEREWOLF_PICK`() {
        val orchestrator = makeOrchestrator(realHandlers(com.werewolf.game.role.GargoyleHandler(nightPhaseRepository)))
        val r = gargoyleRoom().also { it.hasGargoyle = false }

        assertThat(orchestrator.firstSubPhase(GameContext(game(), r, emptyList()), 1)).isEqualTo(NightSubPhase.WEREWOLF_PICK)
        assertThat(orchestrator.nightSequence(GameContext(game(), r, emptyList()), 1)).doesNotContain(NightSubPhase.GARGOYLE_PICK)
    }

    @Test
    fun `G11 - the sequence is identical with a dead gargoyle`() {
        val orchestrator = makeOrchestrator(realHandlers(com.werewolf.game.role.GargoyleHandler(nightPhaseRepository)))
        val r = gargoyleRoom()
        val wolf = player("w", 2, PlayerRole.WEREWOLF)
        val alive = orchestrator.nightSequence(GameContext(game(), r, listOf(player("g", 1, PlayerRole.GARGOYLE), wolf)), 1)
        val dead = orchestrator.nightSequence(GameContext(game(), r, listOf(player("g", 1, PlayerRole.GARGOYLE, alive = false), wolf)), 1)
        assertThat(dead).isEqualTo(alive)
    }

    @Test
    fun `G9 - initNight opens the night on GARGOYLE_PICK and the entry audio names it`() {
        val orchestrator = makeOrchestrator(realHandlers(com.werewolf.game.role.GargoyleHandler(nightPhaseRepository)))
        val r = gargoyleRoom()
        val context = GameContext(game(), r, listOf(player("g", 1, PlayerRole.GARGOYLE), player("w", 2, PlayerRole.WEREWOLF)))
        whenever(contextLoader.load(gameId)).thenReturn(context)
        whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        mockAudioServiceForNightTransition(r, NightSubPhase.GARGOYLE_PICK)

        orchestrator.initNight(gameId, newDayNumber = 1)

        val captor = argumentCaptor<NightPhase>()
        verify(nightPhaseRepository, atLeastOnce()).save(captor.capture())
        assertThat(captor.firstValue.subPhase).isEqualTo(NightSubPhase.GARGOYLE_PICK)
        val events = argumentCaptor<DomainEvent>()
        verify(stompPublisher, atLeastOnce()).broadcastGame(eq(gameId), events.capture())
        assertThat(events.allValues.filterIsInstance<DomainEvent.PhaseChanged>().single().subPhase)
            .isEqualTo(NightSubPhase.GARGOYLE_PICK.name)
        // Night entry still carries only the darkness cue; the gargoyle's own open-eyes comes from the role loop.
        val entry = events.allValues.filterIsInstance<DomainEvent.AudioSequence>().single().audioSequence
        assertThat(entry.audioFiles).doesNotContain("gargoyle_open_eyes.mp3", "wolf_open_eyes.mp3")
    }

    /** Runs night 1 with stub gargoyle + wolf handlers and returns the sub-phase and audio broadcasts in order. */
    private fun runGargoyleNight(gargoyleAlive: Boolean): List<String> {
        com.werewolf.audio.RoleRegistry.registerAll(listOf(com.werewolf.audio.impl.GargoyleAudioConfig()))
        val cfg = RoleDelayConfig(actionWindowMs = 100L, deadRoleDelayMs = 100L, audioWarmupMs = 10L, audioCooldownMs = 10L, interRoleGapMs = 10L)
        val orchestrator = makeOrchestrator(
            listOf(
                stubHandler(PlayerRole.GARGOYLE, NightSubPhase.GARGOYLE_PICK, NightSubPhase.GARGOYLE_RESULT),
                stubHandler(PlayerRole.WEREWOLF, NightSubPhase.WEREWOLF_PICK),
            ),
        )
        val r = Room(roomCode = "ABCD", hostUserId = hostId, totalPlayers = 12, hasGargoyle = true, hasSheriff = false).also {
            it.config = GameConfig(mapOf(PlayerRole.WEREWOLF to cfg, PlayerRole.GARGOYLE to cfg))
        }
        val players = listOf(player("g", 1, PlayerRole.GARGOYLE, alive = gargoyleAlive), player("w", 2, PlayerRole.WEREWOLF), player("v", 3))
        whenever(contextLoader.load(gameId)).thenReturn(GameContext(game(), r, players))
        whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }
        whenever(nightPhaseRepository.findByGameIdAndDayNumber(gameId, 1)).thenReturn(Optional.of(NightPhase(gameId = gameId, dayNumber = 1)))
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(null)
        mockAudioServiceForNightTransition(r, NightSubPhase.GARGOYLE_PICK)
        mockAudioServiceForDayTransition(r)

        runBlocking {
            val job = orchestrator.startNightPhase(gameId, newDayNumber = 1)
            launch { while (job.isActive) { delay(Duration.ofMillis(30)); orchestrator.submitAction(gameId) } }
            job.join()
        }
        val captor = argumentCaptor<DomainEvent>()
        verify(stompPublisher, atLeastOnce()).broadcastGame(eq(gameId), captor.capture())
        return captor.allValues.mapNotNull {
            when (it) {
                is DomainEvent.NightSubPhaseChanged -> it.subPhase.name
                is DomainEvent.AudioSequence -> it.audioSequence.audioFiles.joinToString().takeIf { f -> "open_eyes" in f || "close_eyes" in f }
                else -> null
            }
        }
    }

    @Test
    fun `G9 - the role loop runs the gargoyle's turn before the wolves' turn`() {
        val seen = runGargoyleNight(gargoyleAlive = true)
        assertThat(seen).containsSubsequence(
            "gargoyle_open_eyes.mp3", "GARGOYLE_PICK", "GARGOYLE_RESULT", "gargoyle_close_eyes.mp3",
            "wolf_open_eyes.mp3", "WEREWOLF_PICK", "wolf_close_eyes.mp3",
        )
    }

    @Test
    fun `G11 - a dead gargoyle's turn still plays its sub-phases and audio before the wolves`() {
        val seen = runGargoyleNight(gargoyleAlive = false)
        assertThat(seen).containsSubsequence(
            "gargoyle_open_eyes.mp3", "GARGOYLE_PICK", "GARGOYLE_RESULT", "gargoyle_close_eyes.mp3",
            "wolf_open_eyes.mp3", "WEREWOLF_PICK", "wolf_close_eyes.mp3",
        )
        assertThat(seen.count { it == "gargoyle_open_eyes.mp3" }).isEqualTo(1)
    }

    // ── Mixed blood: first in night 1, never again ───────────────────────────

    private fun mixedBloodOrchestrator() = makeOrchestrator(
        realHandlers(
            com.werewolf.game.role.SeerHandler(nightPhaseRepository),
            com.werewolf.game.role.GargoyleHandler(nightPhaseRepository),
            com.werewolf.game.role.MixedBloodHandler(gamePlayerRepository),
        ),
    )

    private fun mixedBloodRoom() = gargoyleRoom().also { it.hasMixedBlood = true; it.hasGuard = true }

    @Test
    fun `night 1 sequence starts with MIXED_BLOOD_PICK before GARGOYLE_PICK`() {
        val orchestrator = mixedBloodOrchestrator()
        val ctx = GameContext(game(), mixedBloodRoom(), emptyList())

        assertThat(orchestrator.nightSequence(ctx, 1)).containsExactly(
            NightSubPhase.MIXED_BLOOD_PICK,
            NightSubPhase.GARGOYLE_PICK,
            NightSubPhase.GARGOYLE_RESULT,
            NightSubPhase.WEREWOLF_PICK,
            NightSubPhase.WITCH_ACT,
            NightSubPhase.SEER_PICK,
            NightSubPhase.SEER_RESULT,
            NightSubPhase.GRAVEKEEPER_RESULT,
            NightSubPhase.GUARD_PICK,
        )
        assertThat(orchestrator.firstSubPhase(ctx, 1)).isEqualTo(NightSubPhase.MIXED_BLOOD_PICK)
        assertThat(orchestrator.activeNightRoles(mixedBloodRoom(), 1).first()).isEqualTo(PlayerRole.MIXED_BLOOD)
    }

    @Test
    fun `night 2 sequence has no MIXED_BLOOD_PICK`() {
        val orchestrator = mixedBloodOrchestrator()
        // The night number is the parameter, not the game row: a row still on day 1 must not matter.
        val ctx = GameContext(game(), mixedBloodRoom(), emptyList())

        assertThat(orchestrator.nightSequence(ctx, 2)).doesNotContain(NightSubPhase.MIXED_BLOOD_PICK)
        assertThat(orchestrator.firstSubPhase(ctx, 2)).isEqualTo(NightSubPhase.GARGOYLE_PICK)
        assertThat(orchestrator.activeNightRoles(mixedBloodRoom(), 2)).doesNotContain(PlayerRole.MIXED_BLOOD)
        assertThat(orchestrator.nightSequence(ctx, 3)).doesNotContain(NightSubPhase.MIXED_BLOOD_PICK)
    }

    @Test
    fun `a room without the mixed blood has no MIXED_BLOOD_PICK on night 1`() {
        val orchestrator = mixedBloodOrchestrator()
        val r = mixedBloodRoom().also { it.hasMixedBlood = false }
        assertThat(orchestrator.nightSequence(GameContext(game(), r, emptyList()), 1)).doesNotContain(NightSubPhase.MIXED_BLOOD_PICK)
    }

    @Test
    fun `initNight for night 2 after night 1 never saves MIXED_BLOOD_PICK`() {
        val orchestrator = mixedBloodOrchestrator()
        val r = mixedBloodRoom()
        // The game row still says day 1 when night 2 is initialised (initNightInternal sets it afterwards).
        val day1Game = game().also { assertThat(it.dayNumber).isEqualTo(1) }
        val context = GameContext(day1Game, r, listOf(player("m", 1, PlayerRole.MIXED_BLOOD), player("g", 2, PlayerRole.GARGOYLE), player("w", 3, PlayerRole.WEREWOLF)))
        whenever(contextLoader.load(gameId)).thenReturn(context)
        whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        mockAudioServiceForNightTransition(r, NightSubPhase.GARGOYLE_PICK)

        orchestrator.initNight(gameId, newDayNumber = 2, withWaiting = false)

        val captor = argumentCaptor<NightPhase>()
        verify(nightPhaseRepository, atLeastOnce()).save(captor.capture())
        assertThat(captor.firstValue.dayNumber).isEqualTo(2)
        assertThat(captor.allValues.map { it.subPhase }).doesNotContain(NightSubPhase.MIXED_BLOOD_PICK)
        assertThat(captor.firstValue.subPhase).isEqualTo(NightSubPhase.GARGOYLE_PICK)
        val events = argumentCaptor<DomainEvent>()
        verify(stompPublisher, atLeastOnce()).broadcastGame(eq(gameId), events.capture())
        assertThat(events.allValues.filterIsInstance<DomainEvent.PhaseChanged>().single().subPhase)
            .isEqualTo(NightSubPhase.GARGOYLE_PICK.name)
    }

    @Test
    fun `initNight for night 1 opens on MIXED_BLOOD_PICK`() {
        val orchestrator = mixedBloodOrchestrator()
        val r = mixedBloodRoom()
        val context = GameContext(game(), r, listOf(player("m", 1, PlayerRole.MIXED_BLOOD), player("w", 3, PlayerRole.WEREWOLF)))
        whenever(contextLoader.load(gameId)).thenReturn(context)
        whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        mockAudioServiceForNightTransition(r, NightSubPhase.MIXED_BLOOD_PICK)

        orchestrator.initNight(gameId, newDayNumber = 1)

        val captor = argumentCaptor<NightPhase>()
        verify(nightPhaseRepository, atLeastOnce()).save(captor.capture())
        assertThat(captor.firstValue.subPhase).isEqualTo(NightSubPhase.MIXED_BLOOD_PICK)
    }

    @Test
    fun `dead mixed blood on night 1 walks MIXED_BLOOD_PICK with the dead-role delay`() {
        com.werewolf.audio.RoleRegistry.registerAll(listOf(com.werewolf.audio.impl.MixedBloodAudioConfig(), com.werewolf.audio.impl.WerewolfAudioConfig()))
        val fast = RoleDelayConfig(actionWindowMs = 100L, deadRoleDelayMs = 100L, audioWarmupMs = 10L, audioCooldownMs = 10L, interRoleGapMs = 10L)
        val deadDelayMs = 400L
        val orchestrator = makeOrchestrator(
            listOf(
                com.werewolf.game.role.MixedBloodHandler(gamePlayerRepository),
                stubHandler(PlayerRole.WEREWOLF, NightSubPhase.WEREWOLF_PICK),
            ),
        )
        val r = Room(roomCode = "ABCD", hostUserId = hostId, totalPlayers = 12, hasMixedBlood = true, hasSheriff = false).also {
            it.config = GameConfig(mapOf(PlayerRole.WEREWOLF to fast, PlayerRole.MIXED_BLOOD to fast.copy(deadRoleDelayMs = deadDelayMs)))
        }
        val players = listOf(player("m", 1, PlayerRole.MIXED_BLOOD, alive = false), player("w", 2, PlayerRole.WEREWOLF), player("v", 3))
        whenever(contextLoader.load(gameId)).thenReturn(GameContext(game(), r, players))
        whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }
        whenever(nightPhaseRepository.findByGameIdAndDayNumber(gameId, 1)).thenReturn(Optional.of(NightPhase(gameId = gameId, dayNumber = 1)))
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        mockAudioServiceForNightTransition(r, NightSubPhase.MIXED_BLOOD_PICK)
        val reachedAt = java.util.concurrent.ConcurrentHashMap<NightSubPhase, Long>()
        whenever(nightPhaseRepository.updateSubPhase(eq(gameId), eq(1), any())).thenAnswer {
            reachedAt.putIfAbsent(it.arguments[2] as NightSubPhase, System.nanoTime()); 1
        }

        // No action is ever submitted: a dead role's turn must not wait for one.
        val job = orchestrator.startNightPhase(gameId, newDayNumber = 1)
        val deadline = System.currentTimeMillis() + 10_000
        while (!reachedAt.containsKey(NightSubPhase.WEREWOLF_PICK) && System.currentTimeMillis() < deadline) Thread.sleep(20)
        job.cancel()

        assertThat(reachedAt).containsKeys(NightSubPhase.MIXED_BLOOD_PICK, NightSubPhase.WEREWOLF_PICK)
        val gapMs = (reachedAt.getValue(NightSubPhase.WEREWOLF_PICK) - reachedAt.getValue(NightSubPhase.MIXED_BLOOD_PICK)) / 1_000_000
        assertThat(gapMs).isGreaterThanOrEqualTo(deadDelayMs)
        val events = argumentCaptor<DomainEvent>()
        verify(stompPublisher, atLeastOnce()).broadcastGame(eq(gameId), events.capture())
        val audio = events.allValues.filterIsInstance<DomainEvent.AudioSequence>().flatMap { it.audioSequence.audioFiles }
        assertThat(audio).containsSubsequence("mixed_blood_open_eyes.mp3", "mixed_blood_close_eyes.mp3", "wolf_open_eyes.mp3")
    }

    @Test
    fun `firstSubPhase - returns WEREWOLF_PICK by default`() {
        val ctx = GameContext(game(), room(), emptyList())
        val result = nightOrchestrator.firstSubPhase(ctx, 1)
        assertThat(result).isEqualTo(NightSubPhase.WEREWOLF_PICK)
    }

    // ── Audio Sequence Tests ─────────────────────────────────────────────────

    @Test
    fun `startNightPhase - broadcasts AudioSequence with goes_dark_close_eyes mp3`() {
        val wolf = player("u1", 1, PlayerRole.WEREWOLF)
        val r = room()
        val context = GameContext(game(), r, listOf(wolf))
        whenever(contextLoader.load(gameId)).thenReturn(context)
        whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        mockAudioServiceForNightTransition(r, NightSubPhase.WEREWOLF_PICK)

        runBlocking {
            nightOrchestrator.startNightPhase(gameId, newDayNumber = 1).join()
        }

        // Verify AudioSequence event was broadcast
        val audioEventCaptor = argumentCaptor<DomainEvent>()
        verify(stompPublisher, times(2)).broadcastGame(eq(gameId), audioEventCaptor.capture())

        val events = audioEventCaptor.allValues
        val audioEvent = events.find { it is DomainEvent.AudioSequence }
        assertThat(audioEvent).isNotNull()
        assertThat((audioEvent as DomainEvent.AudioSequence).audioSequence.audioFiles)
            .containsExactly("goes_dark_close_eyes.mp3")
    }

    @Test
    fun `startNightPhase with WAITING - broadcasts AudioSequence with empty audioFiles`() {
        val wolf = player("u1", 1, PlayerRole.WEREWOLF)
        val r = room()
        val context = GameContext(game(), r, listOf(wolf))
        whenever(contextLoader.load(gameId)).thenReturn(context)
        whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        mockAudioServiceForNightTransition(r, NightSubPhase.WAITING)

        runBlocking {
            nightOrchestrator.startNightPhase(gameId, newDayNumber = 1, withWaiting = true).join()
        }

        // Verify AudioSequence event was broadcast
        val audioEventCaptor = argumentCaptor<DomainEvent>()
        verify(stompPublisher, times(2)).broadcastGame(eq(gameId), audioEventCaptor.capture())

        val events = audioEventCaptor.allValues
        val audioEvent = events.find { it is DomainEvent.AudioSequence }
        assertThat(audioEvent).isNotNull()
        assertThat((audioEvent as DomainEvent.AudioSequence).audioSequence.audioFiles).isEmpty()
    }

    @Test
    fun `resolveNightKills - broadcasts AudioSequence with day_time mp3 when transitioning to DAY`() {
        val wolf = player("u1", 1, PlayerRole.WEREWOLF)
        val v1 = player("u2", 2)
        val v2 = player("u3", 3)
        val np = nightPhase()
        val r = room()
        val initialCtx = ctx(wolf, v1, v2, roomOverride = r)

        whenever(contextLoader.load(gameId)).thenReturn(initialCtx)
        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(null)
        mockAudioServiceForDayTransition(r)

        nightOrchestrator.resolveNightKills(initialCtx, np)

        // Verify AudioSequence event was broadcast
        val audioEventCaptor = argumentCaptor<DomainEvent>()
        verify(stompPublisher, atLeastOnce()).broadcastGame(eq(gameId), audioEventCaptor.capture())

        val events = audioEventCaptor.allValues
        val audioEvent = events.find { it is DomainEvent.AudioSequence }
        assertThat(audioEvent).isNotNull()
        assertThat((audioEvent as DomainEvent.AudioSequence).audioSequence.audioFiles)
            .containsExactly("day_time.mp3")
    }

    @Test
    fun `advanceFromWaiting - broadcasts AudioSequence with wolf_open_eyes mp3`() {
        val wolfHandler = stubHandler(PlayerRole.WEREWOLF, NightSubPhase.WEREWOLF_PICK)
        val orchestrator = makeOrchestrator(listOf(wolfHandler))

        val np = NightPhase(gameId = gameId, dayNumber = 1).also {
            it.subPhase = NightSubPhase.WAITING
        }
        val wolf = player("u1", 1, PlayerRole.WEREWOLF)
        val r = room()
        val ctx = GameContext(game(), r, listOf(wolf), nightPhase = np)

        whenever(contextLoader.load(gameId)).thenReturn(ctx)
        whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }

        // Setup correct audio files for WAITING to WEREWOLF_PICK transition
        val audioSequence = AudioSequence(
            id = "$gameId-${System.currentTimeMillis()}-NIGHT-TRANSITION",
            phase = GamePhase.NIGHT,
            subPhase = NightSubPhase.WEREWOLF_PICK.name,
            audioFiles = listOf("wolf_open_eyes.mp3"), // Only open eyes audio
            priority = 5,
            timestamp = System.currentTimeMillis()
        )
        whenever(audioService.calculateNightSubPhaseTransition(
            eq(gameId),
            eq(NightSubPhase.WAITING),
            eq(NightSubPhase.WEREWOLF_PICK)
        )).thenReturn(audioSequence)

        orchestrator.advanceFromWaiting(gameId)

        // Verify AudioSequence event was broadcast
        val audioEventCaptor = argumentCaptor<DomainEvent>()
        verify(stompPublisher, times(2)).broadcastGameAfterCommit(eq(gameId), audioEventCaptor.capture())

        val events = audioEventCaptor.allValues
        val audioEvent = events.find { it is DomainEvent.AudioSequence }
        assertThat(audioEvent).isNotNull()
        assertThat((audioEvent as DomainEvent.AudioSequence).audioSequence.audioFiles)
            .containsExactly("wolf_open_eyes.mp3")
    }

    @Test
    fun `advanceToSubPhase - broadcasts AudioSequence when advancing to WITCH_ACT`() {
        val np = NightPhase(gameId = gameId, dayNumber = 1).also {
            it.subPhase = NightSubPhase.WEREWOLF_PICK
        }
        val wolf = player("u1", 1, PlayerRole.WEREWOLF)
        val r = room(hasSeer = true, hasWitch = true)
        val ctx = GameContext(game(), r, listOf(wolf), nightPhase = np)

        whenever(contextLoader.load(gameId)).thenReturn(ctx)
        whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }

        // Setup correct audio files for WEREWOLF_PICK to WITCH_ACT transition
        val audioSequence = AudioSequence(
            id = "$gameId-${System.currentTimeMillis()}-NIGHT-TRANSITION",
            phase = GamePhase.NIGHT,
            subPhase = NightSubPhase.WITCH_ACT.name,
            audioFiles = listOf("wolf_close_eyes.mp3", "witch_open_eyes.mp3"),
            priority = 5,
            timestamp = System.currentTimeMillis()
        )
        whenever(audioService.calculateNightSubPhaseTransition(
            eq(gameId),
            eq(NightSubPhase.WEREWOLF_PICK),
            eq(NightSubPhase.WITCH_ACT)
        )).thenReturn(audioSequence)

        nightOrchestrator.advanceToSubPhase(gameId, NightSubPhase.WITCH_ACT)

        // Verify AudioSequence event was broadcast
        val audioEventCaptor = argumentCaptor<DomainEvent>()
        verify(stompPublisher, times(2)).broadcastGameAfterCommit(eq(gameId), audioEventCaptor.capture())

        val events = audioEventCaptor.allValues
        val audioEvent = events.find { it is DomainEvent.AudioSequence }
        assertThat(audioEvent).isNotNull()
        assertThat((audioEvent as DomainEvent.AudioSequence).audioSequence.audioFiles)
            .containsExactly("wolf_close_eyes.mp3", "witch_open_eyes.mp3")
    }

    // ── Action log recording ─────────────────────────────────────────────────

    @Test
    fun `resolveNightKills - records NIGHT_DEATH events when game ends on N1 parity`() {
        // Variant B: actionLogService.recordNightDeaths is now called only in
        // the GAME_OVER branch (kills are applied immediately when the game
        // ends). For the no-game-over path, recordNightDeaths fires later from
        // GamePhasePipeline.revealNightResult — see GamePipelineSheriffTest.
        //
        // To exercise the recordNightDeaths call, this test sets up a
        // wolf-parity scenario where the wolf kill ends the game on N1.
        val wolf = GamePlayer(gameId = gameId, userId = "wolf1", seatIndex = 1, role = PlayerRole.WEREWOLF)
        val villager = GamePlayer(gameId = gameId, userId = "vil1", seatIndex = 2, role = PlayerRole.VILLAGER)
        val game = Game(roomId = 1, hostUserId = hostId).also {
            val f = Game::class.java.getDeclaredField("gameId"); f.isAccessible = true; f.set(it, gameId)
            it.phase = GamePhase.NIGHT
            it.dayNumber = 1
        }
        val room = Room(roomCode = "ABCD", hostUserId = hostId, totalPlayers = 6, hasSheriff = false)
        // Use GUARD_PICK (not COMPLETE) — resolveNightKills is called on an in-progress phase
        val nightPhase = NightPhase(gameId = gameId, dayNumber = 1, subPhase = NightSubPhase.GUARD_PICK).also {
            it.wolfTargetUserId = "vil1"
        }
        val ctx = GameContext(game, room, listOf(wolf, villager), nightPhase)
        val updatedCtx = GameContext(game, room, listOf(wolf, villager.also { it.alive = false }), nightPhase)

        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "vil1"))
            .thenReturn(Optional.of(villager))
        whenever(gamePlayerRepository.save(any<GamePlayer>())).thenAnswer { it.arguments[0] }
        whenever(contextLoader.load(gameId)).thenReturn(updatedCtx)
        // Force GAME_OVER branch so actionLogService.recordNightDeaths runs
        // immediately. (No-game-over path defers it to revealNightResult,
        // covered by GamePipelineSheriffTest.)
        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(WinnerSide.WEREWOLF)
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }

        nightOrchestrator.resolveNightKills(ctx, nightPhase)

        verify(actionLogService).recordNightDeaths(gameId, 1, listOf("vil1"))
    }

    @Test
    fun `resolveNightKills - is a no-op if night phase is already COMPLETE (prevents third-round automatic bug)`() {
        // Regression test: the coroutine path used to call resolveNightKills AFTER the event-driven
        // path had already called it (timeout-based auto-advance). The COMPLETE guard prevents
        // double-resolution which caused automatic day transitions on round 3+.
        val np = nightPhase().also { it.subPhase = NightSubPhase.COMPLETE }
        val ctx = ctx(player("u1", 1, PlayerRole.WEREWOLF))

        nightOrchestrator.resolveNightKills(ctx, np)

        // Nothing should happen: no kills applied, no game state saved, no events broadcast
        verify(gameRepository, never()).save(any())
        verify(gamePlayerRepository, never()).save(any())
        verify(stompPublisher, never()).broadcastGame(any(), any())
    }

    @Test
    fun `initNight - does NOT broadcast OpenEyes or CloseEyes events`() {
        // Regression test: the coroutine path (startNightPhase) used to broadcast OpenEyes/CloseEyes
        // domain events which the frontend mapped to audio, duplicating the AudioSequence events.
        // initNight must never broadcast these events.
        val wolf = player("u1", 1, PlayerRole.WEREWOLF)
        val r = room().also { it.config = GameConfig.createDefault() }
        val context = GameContext(game(), r, listOf(wolf))
        whenever(contextLoader.load(gameId)).thenReturn(context)
        whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        mockAudioServiceForNightTransition(r, NightSubPhase.WEREWOLF_PICK)

        nightOrchestrator.initNight(gameId, newDayNumber = 1)

        val captor = argumentCaptor<DomainEvent>()
        verify(stompPublisher, atLeastOnce()).broadcastGame(eq(gameId), captor.capture())
        assertThat(captor.allValues).noneMatch { it is DomainEvent.OpenEyes }
        assertThat(captor.allValues).noneMatch { it is DomainEvent.CloseEyes }
    }

    // ── nightRoleLoop coroutine tests ────────────────────────────────────────

    /**
     * Verifies that a dead seer triggers exactly one seer_open_eyes and one seer_close_eyes broadcast,
     * regardless of how many clients are connected or how many times getGameState is called.
     * Before the coroutine-first refactor this test would fail because advance() was called N times
     * (once per client) for each NightSubPhaseChanged event received.
     */
    @Test
    fun `nightRoleLoop - dead seer plays seer_open_eyes once and seer_close_eyes once`() {
        val shortConfig = RoleDelayConfig(
            actionWindowMs = 100L,
            deadRoleDelayMs = 100L,
            audioWarmupMs = 30L,
            audioCooldownMs = 30L,
            interRoleGapMs = 30L,
        )
        val wolfHandler = stubHandler(PlayerRole.WEREWOLF, NightSubPhase.WEREWOLF_PICK)
        val seerHandler = stubHandler(PlayerRole.SEER, NightSubPhase.SEER_PICK, NightSubPhase.SEER_RESULT)
        val guardHandler = stubHandler(PlayerRole.GUARD, NightSubPhase.GUARD_PICK)
        val orchestrator = makeOrchestrator(listOf(wolfHandler, seerHandler, guardHandler))

        val r = room(hasSeer = true, hasGuard = true).also {
            it.config = GameConfig(mapOf(
                PlayerRole.WEREWOLF to shortConfig,
                PlayerRole.SEER to shortConfig,
                PlayerRole.GUARD to shortConfig,
            ))
        }
        val wolf = player("u1", 1, PlayerRole.WEREWOLF)
        val deadSeer = player("u2", 2, PlayerRole.SEER, alive = false)
        val guard = player("u3", 3, PlayerRole.GUARD)
        val np = NightPhase(gameId = gameId, dayNumber = 1)
        val context = GameContext(game(), r, listOf(wolf, deadSeer, guard))

        whenever(contextLoader.load(gameId)).thenReturn(context)
        whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }
        whenever(nightPhaseRepository.findByGameIdAndDayNumber(gameId, 1)).thenReturn(Optional.of(np))
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(null)
        mockAudioServiceForNightTransition(r, NightSubPhase.WEREWOLF_PICK)
        mockAudioServiceForDayTransition(r)

        runBlocking {
            val job = orchestrator.startNightPhase(gameId, newDayNumber = 1)
            launch { while (job.isActive) { delay(Duration.ofMillis(50)); orchestrator.submitAction(gameId) } }
            job.join()
        }

        // Collect all AudioSequence events broadcast to the game channel
        val captor = argumentCaptor<DomainEvent>()
        verify(stompPublisher, atLeastOnce()).broadcastGame(eq(gameId), captor.capture())
        val audioEvents = captor.allValues.filterIsInstance<DomainEvent.AudioSequence>()

        // seer_open_eyes and seer_close_eyes must each appear exactly once
        val seerOpenCount = audioEvents.count { "seer_open_eyes.mp3" in it.audioSequence.audioFiles }
        val seerCloseCount = audioEvents.count { "seer_close_eyes.mp3" in it.audioSequence.audioFiles }
        assertThat(seerOpenCount).isEqualTo(1)
        assertThat(seerCloseCount).isEqualTo(1)
    }

    @Test
    fun `nightRoleLoop - wolves' turn waits for an action while only WHITE_WOLF_KING is alive`() {
        val shortConfig = RoleDelayConfig(
            actionWindowMs = 100L,
            deadRoleDelayMs = 100L,
            audioWarmupMs = 30L,
            audioCooldownMs = 30L,
            interRoleGapMs = 30L,
        )
        val orchestrator = makeOrchestrator(listOf(stubHandler(PlayerRole.WEREWOLF, NightSubPhase.WEREWOLF_PICK)))
        val r = room().also { it.config = GameConfig(mapOf(PlayerRole.WEREWOLF to shortConfig)) }
        val deadWolf = player("u1", 1, PlayerRole.WEREWOLF, alive = false)
        val king = player("u2", 2, PlayerRole.WHITE_WOLF_KING)
        val villager = player("u3", 3, PlayerRole.VILLAGER)
        val np = NightPhase(gameId = gameId, dayNumber = 1)
        whenever(contextLoader.load(gameId)).thenReturn(GameContext(game(), r, listOf(deadWolf, king, villager)))
        whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }
        whenever(nightPhaseRepository.findByGameIdAndDayNumber(gameId, 1)).thenReturn(Optional.of(np))
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(null)
        mockAudioServiceForNightTransition(r, NightSubPhase.WEREWOLF_PICK)
        mockAudioServiceForDayTransition(r)

        runBlocking {
            val job = orchestrator.startNightPhase(gameId, newDayNumber = 1)
            // Far longer than the dead-role path (warmup + 100ms + cooldown): a dead
            // wolf turn would have finished the night by now.
            delay(Duration.ofMillis(1500))
            val stillWaitingForWolves = job.isActive
            while (job.isActive) { orchestrator.submitAction(gameId); delay(Duration.ofMillis(50)) }
            assertThat(stillWaitingForWolves).isTrue()
        }
    }

    /**
     * Verifies that calling submitAction twice for the same gameId does not throw and does not
     * produce a second NightSubPhaseChanged broadcast (the second call is a no-op).
     */
    @Test
    fun `submitAction - second call on same gameId after first already completed is a no-op`() {
        // Call submitAction twice — first completes nothing (no pending deferred yet), second the same.
        // Neither call should throw an exception.
        nightOrchestrator.submitAction(gameId)
        nightOrchestrator.submitAction(gameId)

        // No sub-phase broadcasts should have happened (no coroutine was running)
        verify(stompPublisher, never()).broadcastGame(any(), any<DomainEvent.NightSubPhaseChanged>())
    }

    /**
     * Regression test for the stale JPA entity bug (Game 5, 2026-04-17).
     *
     * The seer has two sub-phases: SEER_PICK and SEER_RESULT. When the seer picks a target,
     * the SeerHandler saves seerCheckedUserId to the NightPhase record. Then the coroutine
     * advances to SEER_RESULT and saves the subPhase change. If the coroutine reuses a stale
     * entity loaded before the handler's save, the seerCheckedUserId is overwritten to null.
     *
     * This test simulates the handler's DB modification between sub-phases by making
     * findByGameIdAndDayNumber return a mutated entity (with seerCheckedUserId set) on
     * the second call. If the coroutine reloads from DB before each sub-phase save,
     * seerCheckedUserId is preserved. If it reuses a stale entity, it's overwritten.
     */
    @Test
    fun `nightRoleLoop - seer handler data preserved across SEER_PICK to SEER_RESULT transition`() {
        val shortConfig = RoleDelayConfig(
            actionWindowMs = 200L,
            deadRoleDelayMs = 100L,
            audioWarmupMs = 30L,
            audioCooldownMs = 30L,
            interRoleGapMs = 30L,
        )
        val wolfHandler = stubHandler(PlayerRole.WEREWOLF, NightSubPhase.WEREWOLF_PICK)
        val seerHandler = stubHandler(PlayerRole.SEER, NightSubPhase.SEER_PICK, NightSubPhase.SEER_RESULT)
        val orchestrator = makeOrchestrator(listOf(wolfHandler, seerHandler))

        val r = room(hasSeer = true).also {
            it.config = GameConfig(mapOf(
                PlayerRole.WEREWOLF to shortConfig,
                PlayerRole.SEER to shortConfig,
            ))
        }
        val wolf = player("u1", 1, PlayerRole.WEREWOLF)
        val seer = player("u2", 2, PlayerRole.SEER)
        val context = GameContext(game(), r, listOf(wolf, seer))

        whenever(contextLoader.load(gameId)).thenReturn(context)
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(null)
        mockAudioServiceForNightTransition(r, NightSubPhase.WEREWOLF_PICK)
        mockAudioServiceForDayTransition(r)

        // Track NightPhase saves to simulate handler mutation between sub-phases.
        // The real NightPhase entity returned by findByGameIdAndDayNumber is shared across calls,
        // so mutating it simulates the handler's DB update being visible on reload.
        val sharedNightPhase = NightPhase(gameId = gameId, dayNumber = 1)
        whenever(nightPhaseRepository.findByGameIdAndDayNumber(gameId, 1))
            .thenReturn(Optional.of(sharedNightPhase))

        whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }
        // Simulate: once SEER_PICK is set, the seer's handler commits its check on the same row.
        whenever(nightPhaseRepository.updateSubPhase(eq(gameId), eq(1), any())).thenAnswer { invocation ->
            sharedNightPhase.subPhase = invocation.arguments[2] as NightSubPhase
            if (sharedNightPhase.subPhase == NightSubPhase.SEER_PICK) {
                sharedNightPhase.seerCheckedUserId = "target-user"
                sharedNightPhase.seerResultIsWerewolf = false
            }
            1
        }

        runBlocking {
            val job = orchestrator.startNightPhase(gameId, newDayNumber = 1)
            launch { while (job.isActive) { delay(Duration.ofMillis(50)); orchestrator.submitAction(gameId) } }
            job.join()
        }

        // The critical assertion: the shared NightPhase should still have seerCheckedUserId
        // after the coroutine completed. If the stale entity bug existed, the coroutine's save
        // of SEER_RESULT would have overwritten seerCheckedUserId to null.
        assertThat(sharedNightPhase.seerCheckedUserId)
            .describedAs("seerCheckedUserId must be preserved after SEER_RESULT sub-phase save (stale entity regression)")
            .isEqualTo("target-user")
        assertThat(sharedNightPhase.seerResultIsWerewolf)
            .describedAs("seerResultIsWerewolf must be preserved after SEER_RESULT sub-phase save")
            .isEqualTo(false)
    }

    // ══════════════════════════════════════════════════════════════════════════
    // Night flow validation — verify phase transitions + audio for 5 scenarios
    // ══════════════════════════════════════════════════════════════════════════

    private val allHandlers = listOf(
        stubHandler(PlayerRole.WEREWOLF, NightSubPhase.WEREWOLF_PICK),
        stubHandler(PlayerRole.WITCH, NightSubPhase.WITCH_ACT),
        stubHandler(PlayerRole.SEER, NightSubPhase.SEER_PICK, NightSubPhase.SEER_RESULT),
        stubHandler(PlayerRole.GUARD, NightSubPhase.GUARD_PICK),
    )

    /**
     * Run a full night with the given players and collect all broadcast events in order.
     * A background coroutine polls submitAction() every 50ms to unblock alive roles
     * (since alive roles now wait indefinitely — no timeout).
     */
    private fun runNightAndCollect(players: List<GamePlayer>): List<DomainEvent> {
        val shortCfg = RoleDelayConfig(50L, 50L, 10L, 10L, 10L)
        val r = Room(
            roomCode = "ABCD", hostUserId = hostId, totalPlayers = 12,
            hasSeer = true, hasWitch = true, hasGuard = true,
            // Variant B: hasSheriff=false keeps these tests on the
            // DAY_DISCUSSION/RESULT_HIDDEN end-of-night branch so the day-
            // transition audio assertions still apply. Sheriff election
            // path (Day 1 + hasSheriff=true) is covered separately.
            hasSheriff = false,
        ).also {
            it.config = GameConfig(mapOf(
                PlayerRole.WEREWOLF to shortCfg, PlayerRole.SEER to shortCfg,
                PlayerRole.WITCH to shortCfg, PlayerRole.GUARD to shortCfg,
            ))
        }
        val orchestrator = makeOrchestrator(allHandlers)
        val context = GameContext(game(), r, players)
        val np = NightPhase(gameId = gameId, dayNumber = 1)

        whenever(contextLoader.load(gameId)).thenReturn(context)
        whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }
        whenever(nightPhaseRepository.findByGameIdAndDayNumber(gameId, 1)).thenReturn(Optional.of(np))
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(null)
        whenever(audioService.calculatePhaseTransition(
            eq(gameId), anyOrNull(), eq(GamePhase.NIGHT), anyOrNull(), anyOrNull(), eq(r),
        )).thenReturn(AudioSequence(
            id = "night", phase = GamePhase.NIGHT, subPhase = NightSubPhase.WEREWOLF_PICK.name,
            audioFiles = listOf("goes_dark_close_eyes.mp3", "wolf_howl.mp3"),
            priority = 10, timestamp = System.currentTimeMillis(),
        ))
        whenever(audioService.calculatePhaseTransition(
            eq(gameId), anyOrNull(), eq(GamePhase.DAY_DISCUSSION), anyOrNull(), anyOrNull(), eq(r),
        )).thenReturn(AudioSequence(
            id = "day", phase = GamePhase.DAY_DISCUSSION, subPhase = DaySubPhase.RESULT_HIDDEN.name,
            audioFiles = listOf("rooster_crowing.mp3", "day_time.mp3"),
            priority = 10, timestamp = System.currentTimeMillis(),
        ))

        runBlocking {
            val job = orchestrator.startNightPhase(gameId, newDayNumber = 1)
            // Poll submitAction to unblock alive roles (no timeout means they wait forever)
            launch {
                while (job.isActive) {
                    delay(Duration.ofMillis(50))
                    orchestrator.submitAction(gameId)
                }
            }
            job.join()
        }

        val captor = argumentCaptor<DomainEvent>()
        verify(stompPublisher, atLeastOnce()).broadcastGame(eq(gameId), captor.capture())
        return captor.allValues
    }

    /** Flatten all AudioSequence events into an ordered list of file names. */
    private fun audioFiles(events: List<DomainEvent>): List<String> =
        events.filterIsInstance<DomainEvent.AudioSequence>().flatMap { it.audioSequence.audioFiles }

    /** Extract ordered NightSubPhaseChanged values. */
    private fun subPhases(events: List<DomainEvent>): List<NightSubPhase> =
        events.filterIsInstance<DomainEvent.NightSubPhaseChanged>().map { it.subPhase }

    // ── Scenario 1: every role alive ─────────────────────────────────────────

    @Test
    fun `night flow - all roles alive - correct audio and phases`() {
        val events = runNightAndCollect(listOf(
            player("w1", 1, PlayerRole.WEREWOLF),
            player("s1", 2, PlayerRole.SEER),
            player("x1", 3, PlayerRole.WITCH),
            player("g1", 4, PlayerRole.GUARD),
            player("v1", 5), player("v2", 6),
        ))

        // Audio: each role plays open + close exactly once
        assertThat(audioFiles(events)).containsExactly(
            "goes_dark_close_eyes.mp3", "wolf_howl.mp3",       // night init
            "wolf_open_eyes.mp3",                                // wolf open
            "wolf_close_eyes.mp3",                               // wolf close
            "witch_open_eyes.mp3",                               // witch open
            "witch_close_eyes.mp3",                              // witch close
            "seer_open_eyes.mp3",                                // seer open
            "seer_close_eyes.mp3",                               // seer close
            "guard_open_eyes.mp3",                               // guard open
            "guard_close_eyes.mp3",                              // guard close
            "rooster_crowing.mp3", "day_time.mp3",              // day transition
        )

        // Phases: alive seer gets both SEER_PICK and SEER_RESULT
        assertThat(subPhases(events)).containsExactly(
            NightSubPhase.WEREWOLF_PICK,
            NightSubPhase.WITCH_ACT,
            NightSubPhase.SEER_PICK,
            NightSubPhase.SEER_RESULT,
            NightSubPhase.GUARD_PICK,
        )
    }

    // ── Scenario 2: only seer dead ───────────────────────────────────────────

    @Test
    fun `night flow - seer dead - correct audio and phases`() {
        val events = runNightAndCollect(listOf(
            player("w1", 1, PlayerRole.WEREWOLF),
            player("s1", 2, PlayerRole.SEER, alive = false),
            player("x1", 3, PlayerRole.WITCH),
            player("g1", 4, PlayerRole.GUARD),
            player("v1", 5), player("v2", 6),
        ))

        // Audio: dead seer still plays open + close exactly once
        assertThat(audioFiles(events)).containsExactly(
            "goes_dark_close_eyes.mp3", "wolf_howl.mp3",
            "wolf_open_eyes.mp3", "wolf_close_eyes.mp3",
            "witch_open_eyes.mp3", "witch_close_eyes.mp3",
            "seer_open_eyes.mp3", "seer_close_eyes.mp3",        // dead seer: still plays
            "guard_open_eyes.mp3", "guard_close_eyes.mp3",
            "rooster_crowing.mp3", "day_time.mp3",
        )

        // Phases: dead seer only broadcasts SEER_PICK (first sub-phase), NOT SEER_RESULT
        assertThat(subPhases(events)).containsExactly(
            NightSubPhase.WEREWOLF_PICK,
            NightSubPhase.WITCH_ACT,
            NightSubPhase.SEER_PICK,
            NightSubPhase.SEER_RESULT,
            NightSubPhase.GUARD_PICK,
        )
    }

    // ── Scenario 3: seer + witch dead ────────────────────────────────────────

    @Test
    fun `night flow - seer and witch dead - correct audio and phases`() {
        val events = runNightAndCollect(listOf(
            player("w1", 1, PlayerRole.WEREWOLF),
            player("s1", 2, PlayerRole.SEER, alive = false),
            player("x1", 3, PlayerRole.WITCH, alive = false),
            player("g1", 4, PlayerRole.GUARD),
            player("v1", 5), player("v2", 6),
        ))

        assertThat(audioFiles(events)).containsExactly(
            "goes_dark_close_eyes.mp3", "wolf_howl.mp3",
            "wolf_open_eyes.mp3", "wolf_close_eyes.mp3",
            "witch_open_eyes.mp3", "witch_close_eyes.mp3",      // dead witch: still plays
            "seer_open_eyes.mp3", "seer_close_eyes.mp3",
            "guard_open_eyes.mp3", "guard_close_eyes.mp3",
            "rooster_crowing.mp3", "day_time.mp3",
        )

        assertThat(subPhases(events)).containsExactly(
            NightSubPhase.WEREWOLF_PICK,
            NightSubPhase.WITCH_ACT,
            NightSubPhase.SEER_PICK,
            NightSubPhase.SEER_RESULT,
            NightSubPhase.GUARD_PICK,
        )
    }

    // ── Scenario 4: seer + witch + guard dead ────────────────────────────────

    @Test
    fun `night flow - seer witch guard dead - correct audio and phases`() {
        val events = runNightAndCollect(listOf(
            player("w1", 1, PlayerRole.WEREWOLF),
            player("s1", 2, PlayerRole.SEER, alive = false),
            player("x1", 3, PlayerRole.WITCH, alive = false),
            player("g1", 4, PlayerRole.GUARD, alive = false),
            player("v1", 5), player("v2", 6),
        ))

        assertThat(audioFiles(events)).containsExactly(
            "goes_dark_close_eyes.mp3", "wolf_howl.mp3",
            "wolf_open_eyes.mp3", "wolf_close_eyes.mp3",
            "witch_open_eyes.mp3", "witch_close_eyes.mp3",
            "seer_open_eyes.mp3", "seer_close_eyes.mp3",
            "guard_open_eyes.mp3", "guard_close_eyes.mp3",      // dead guard: still plays
            "rooster_crowing.mp3", "day_time.mp3",
        )

        assertThat(subPhases(events)).containsExactly(
            NightSubPhase.WEREWOLF_PICK,
            NightSubPhase.WITCH_ACT,
            NightSubPhase.SEER_PICK,
            NightSubPhase.SEER_RESULT,
            NightSubPhase.GUARD_PICK,
        )
    }

    // ── Scenario 5: only wolf + 2 villagers (all special roles dead) ─────────

    @Test
    fun `night flow - only wolf and villagers alive - correct audio and phases`() {
        val events = runNightAndCollect(listOf(
            player("w1", 1, PlayerRole.WEREWOLF),
            player("w2", 2, PlayerRole.WEREWOLF),
            player("s1", 3, PlayerRole.SEER, alive = false),
            player("x1", 4, PlayerRole.WITCH, alive = false),
            player("g1", 5, PlayerRole.GUARD, alive = false),
            player("v1", 6), player("v2", 7),
        ))

        // All special roles dead — still play full audio sequence
        assertThat(audioFiles(events)).containsExactly(
            "goes_dark_close_eyes.mp3", "wolf_howl.mp3",
            "wolf_open_eyes.mp3", "wolf_close_eyes.mp3",        // wolf alive
            "witch_open_eyes.mp3", "witch_close_eyes.mp3",      // witch dead
            "seer_open_eyes.mp3", "seer_close_eyes.mp3",        // seer dead
            "guard_open_eyes.mp3", "guard_close_eyes.mp3",      // guard dead
            "rooster_crowing.mp3", "day_time.mp3",
        )

        // All dead special roles broadcast only their first sub-phase
        assertThat(subPhases(events)).containsExactly(
            NightSubPhase.WEREWOLF_PICK,
            NightSubPhase.WITCH_ACT,
            NightSubPhase.SEER_PICK,
            NightSubPhase.SEER_RESULT,
            NightSubPhase.GUARD_PICK,
        )
    }

    // ══════════════════════════════════════════════════════════════════════════
    // Regression tests — guard against the two P0 bugs
    // ══════════════════════════════════════════════════════════════════════════

    /**
     * REGRESSION: Alive role must NEVER auto-advance.
     *
     * Before the fix, withTimeoutOrNull(actionWindowMs) would auto-advance after 20-30s.
     * Now alive roles call deferred.await() with no timeout — they block until
     * submitAction(gameId) is called.
     *
     * This test starts a night with one alive wolf, waits 2 seconds (which would be
     * well past any short timeout), and asserts the coroutine is STILL waiting.
     * Only after submitAction() does the night complete.
     */
    @Test
    fun `REGRESSION - alive role blocks forever until submitAction is called`() {
        val wolfHandler = stubHandler(PlayerRole.WEREWOLF, NightSubPhase.WEREWOLF_PICK)
        val orchestrator = makeOrchestrator(listOf(wolfHandler))
        val shortCfg = RoleDelayConfig(50L, 50L, 10L, 10L, 10L)
        val r = room().also { it.config = GameConfig(mapOf(PlayerRole.WEREWOLF to shortCfg)) }
        val wolf = player("u1", 1, PlayerRole.WEREWOLF)
        val context = GameContext(game(), r, listOf(wolf))
        val np = NightPhase(gameId = gameId, dayNumber = 1)

        whenever(contextLoader.load(gameId)).thenReturn(context)
        whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }
        whenever(nightPhaseRepository.findByGameIdAndDayNumber(gameId, 1)).thenReturn(Optional.of(np))
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(null)
        mockAudioServiceForNightTransition(r, NightSubPhase.WEREWOLF_PICK)
        mockAudioServiceForDayTransition(r)

        val job = orchestrator.startNightPhase(gameId, newDayNumber = 1)

        // Wait 2 seconds — the coroutine must still be blocked at deferred.await()
        Thread.sleep(2_000)
        assertThat(job.isActive)
            .describedAs("Alive wolf must NOT auto-advance — coroutine should still be waiting for submitAction")
            .isTrue()

        // Now unblock it
        orchestrator.submitAction(gameId)
        runBlocking { job.join() }
        assertThat(job.isCompleted).isTrue()
    }



    @Test
    fun `a stray action signal from before the night does not complete the wolves' turn`() {
        val wolfHandler = stubHandler(PlayerRole.WEREWOLF, NightSubPhase.WEREWOLF_PICK)
        val orchestrator = makeOrchestrator(listOf(wolfHandler))
        val shortCfg = RoleDelayConfig(50L, 50L, 10L, 10L, 10L)
        val r = room().also { it.config = GameConfig(mapOf(PlayerRole.WEREWOLF to shortCfg)) }
        val wolf = player("u1", 1, PlayerRole.WEREWOLF)
        val context = GameContext(game(), r, listOf(wolf))
        val np = NightPhase(gameId = gameId, dayNumber = 2)

        whenever(contextLoader.load(gameId)).thenReturn(context)
        whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }
        whenever(nightPhaseRepository.findByGameIdAndDayNumber(gameId, 2)).thenReturn(Optional.of(np))
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(null)
        mockAudioServiceForNightTransition(r, NightSubPhase.WEREWOLF_PICK)
        mockAudioServiceForDayTransition(r)

        // A late duplicate from the previous night's last turn queues a signal.
        orchestrator.submitAction(gameId)
        val job = orchestrator.startNightPhase(gameId, newDayNumber = 2)

        Thread.sleep(2_000)
        assertThat(job.isActive)
            .describedAs("the new night's wolf turn must wait for a real action")
            .isTrue()
        orchestrator.cancelNightPhase(gameId)
    }


    /**
     * REGRESSION: goes_dark_close_eyes.mp3 must play before wolf_open_eyes.mp3.
     *
     * Before the fix, launchRoleLoop started the coroutine immediately after
     * broadcastNightInit. The coroutine's wolf_open_eyes AudioSequence arrived 69ms
     * later and replaced the init AudioSequence on the frontend — goes_dark never played.
     *
     * The fix adds NIGHT_INIT_AUDIO_DELAY_MS (4s) in launchRoleLoop before nightRoleLoop.
     * This test uses the production path (initNight → launchRoleLoop) and verifies that
     * 500ms after initNight, only init audio exists — no role audio yet.
     */
    @Test
    fun `REGRESSION - init audio plays before role audio in production path`() {
        val wolfHandler = stubHandler(PlayerRole.WEREWOLF, NightSubPhase.WEREWOLF_PICK)
        val orchestrator = makeOrchestrator(listOf(wolfHandler))
        val r = room().also { it.config = GameConfig.createDefault() }
        val wolf = player("u1", 1, PlayerRole.WEREWOLF)
        val context = GameContext(game(), r, listOf(wolf))

        whenever(contextLoader.load(gameId)).thenReturn(context)
        whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }
        whenever(nightPhaseRepository.findByGameIdAndDayNumber(gameId, 1))
            .thenReturn(Optional.of(NightPhase(gameId = gameId, dayNumber = 1)))
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        whenever(audioService.calculatePhaseTransition(
            eq(gameId), anyOrNull(), eq(GamePhase.NIGHT), anyOrNull(), anyOrNull(), eq(r),
        )).thenReturn(AudioSequence(
            id = "night-init", phase = GamePhase.NIGHT, subPhase = NightSubPhase.WEREWOLF_PICK.name,
            audioFiles = listOf("goes_dark_close_eyes.mp3", "wolf_howl.mp3"),
            priority = 10, timestamp = System.currentTimeMillis(),
        ))

        // Use initNight (production path). No active transaction → else branch →
        // broadcastNightInit runs synchronously, then launchRoleLoop starts coroutine
        // with NIGHT_INIT_AUDIO_DELAY_MS delay before nightRoleLoop.
        orchestrator.initNight(gameId, newDayNumber = 1)

        // After 500ms: init audio should be broadcast, role audio should NOT.
        // The 4-second delay in launchRoleLoop prevents role audio from starting.
        Thread.sleep(500)

        val captor = argumentCaptor<DomainEvent>()
        verify(stompPublisher, atLeastOnce()).broadcastGame(eq(gameId), captor.capture())
        val allAudio = captor.allValues.filterIsInstance<DomainEvent.AudioSequence>()
            .flatMap { it.audioSequence.audioFiles }

        assertThat(allAudio)
            .describedAs("Only init audio (goes_dark + wolf_howl) should exist — role audio must not start yet")
            .containsExactly("goes_dark_close_eyes.mp3", "wolf_howl.mp3")
        assertThat(allAudio)
            .describedAs("wolf_open_eyes must NOT be broadcast yet (4s delay in launchRoleLoop)")
            .doesNotContain("wolf_open_eyes.mp3")

        // Cleanup: cancel the night coroutine
        orchestrator.cancelNightPhase(gameId)
    }
}
