package com.werewolf.unit.service

import com.werewolf.service.Night1Immunity
import com.werewolf.audio.RoleRegistry
import com.werewolf.audio.impl.SeerAudioConfig
import com.werewolf.audio.impl.WerewolfAudioConfig
import com.werewolf.game.DomainEvent
import com.werewolf.game.GameContext
import com.werewolf.game.action.GameActionRequest
import com.werewolf.game.action.GameActionResult
import com.werewolf.game.night.NightOrchestrator
import com.werewolf.game.night.NightTurnLedger
import com.werewolf.game.phase.WinConditionChecker
import com.werewolf.game.role.RoleHandler
import com.werewolf.model.*
import com.werewolf.repository.GameRepository
import com.werewolf.repository.NightPhaseRepository
import com.werewolf.service.GameContextLoader
import com.werewolf.service.PerkService
import com.werewolf.service.StompPublisher
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import java.util.*
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Audit #3: a failure inside the night loop must not leave the game stuck in NIGHT.
 * The loop restarts from the saved sub-phase (no repeated audio, no repeated turn),
 * and after the last automatic try the host can restart it (HOST_RESUME_NIGHT).
 */
class NightLoopRecoveryTest {
    private val gameId = 1
    private val hostId = "h"
    private val gameRepository: GameRepository = mock()
    private val nightPhaseRepository: NightPhaseRepository = mock()
    private val stompPublisher: StompPublisher = mock()
    private val contextLoader: GameContextLoader = mock()
    private val winConditionChecker: WinConditionChecker = mock()
    private val perkService: PerkService = mock()
    private val ledger = NightTurnLedger()

    private val zero = RoleDelayConfig(0, 0, 0, 0, 0)
    private val room = Room(roomCode = "ABCD", hostUserId = hostId, totalPlayers = 6, hasSeer = true, hasSheriff = false).also {
        it.config = GameConfig(roleDelays = mapOf(PlayerRole.WEREWOLF to zero, PlayerRole.SEER to zero))
    }
    private val game = Game(roomId = 1, hostUserId = hostId).also {
        val f = Game::class.java.getDeclaredField("gameId"); f.isAccessible = true; f.set(it, gameId)
        it.phase = GamePhase.NIGHT; it.dayNumber = 1
    }
    private val players = listOf(
        GamePlayer(gameId = gameId, userId = "w", seatIndex = 1, role = PlayerRole.WEREWOLF),
        GamePlayer(gameId = gameId, userId = "s", seatIndex = 2, role = PlayerRole.SEER),
        GamePlayer(gameId = gameId, userId = "v", seatIndex = 3, role = PlayerRole.VILLAGER),
    )
    private val np = NightPhase(gameId = gameId, dayNumber = 1)
    private val events = CopyOnWriteArrayList<Any>()
    // Sub-phases the loop has written (init's own save is not in here).
    private val updates = CopyOnWriteArrayList<NightSubPhase>()

    private fun handler(r: PlayerRole, vararg phases: NightSubPhase) = object : RoleHandler {
        override val role = r
        override fun acceptedActions(phase: GamePhase, subPhase: String?) = emptySet<ActionType>()
        override fun handle(action: GameActionRequest, context: GameContext) = GameActionResult.Success()
        override fun nightSubPhases() = phases.toList()
    }

    private fun orchestrator(maxAttempts: Int = 3, retryDelayMs: Long = 0, waitingDelayMs: Long? = null) = NightOrchestrator(
        handlers = listOf(handler(PlayerRole.WEREWOLF, NightSubPhase.WEREWOLF_PICK), handler(PlayerRole.SEER, NightSubPhase.SEER_PICK)),
        gameRepository = gameRepository, gamePlayerRepository = mock(), nightPhaseRepository = nightPhaseRepository,
        sheriffElectionRepository = mock(), winConditionChecker = winConditionChecker, stompPublisher = stompPublisher,
        contextLoader = contextLoader,
        audioService = mock {
            on { calculatePhaseTransition(any(), any(), any(), anyOrNull(), anyOrNull(), any()) } doReturn
                AudioSequence(id = "t", phase = GamePhase.NIGHT, subPhase = "", audioFiles = emptyList(), priority = 1, timestamp = 0)
        },
        coroutineScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default),
        actionLogService = mock(), timing = com.werewolf.config.GameTimingProperties(waitingDelayMs = waitingDelayMs),
        rewardSettlementService = mock(), perkService = perkService, nightTurnLedger = ledger,
        loopMaxAttempts = maxAttempts, loopRetryDelayMs = retryDelayMs,
    )

    init {
        RoleRegistry.registerAll(listOf(WerewolfAudioConfig(), SeerAudioConfig()))
        whenever(contextLoader.load(gameId)).thenReturn(GameContext(game, room, players))
        whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { (it.arguments[0] as NightPhase).also { n -> np.subPhase = n.subPhase } }
        whenever(nightPhaseRepository.findByGameIdAndDayNumber(gameId, 1)).thenReturn(Optional.of(np))
        whenever(nightPhaseRepository.updateSubPhase(eq(gameId), eq(1), any())).thenAnswer { np.subPhase = it.arguments[2] as NightSubPhase; updates.add(np.subPhase); 1 }
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        whenever(perkService.night1Immunity(any())).thenReturn(Night1Immunity())
        whenever(stompPublisher.broadcastGame(eq(gameId), any())).thenAnswer { events.add(it.arguments[1]); Unit }
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    /** What GameActionDispatcher.nightTurn does for a turn-completing action. */
    private fun act(o: NightOrchestrator, sub: NightSubPhase) {
        assertThat(ledger.claim(gameId, 1, sub)).isTrue()
        o.submitAction(gameId)
    }

    /** Waits until the loop (not night init) has moved to [sp]: an action sent earlier would be wiped by init. */
    private fun awaitSub(sp: NightSubPhase) = poll("loop at $sp") { updates.contains(sp) }

    private fun poll(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!ok()) { check(System.currentTimeMillis() < end) { "never reached: $what" }; Thread.sleep(5) }
    }

    private fun Job.joinWithin() = runBlocking { withTimeout(5_000) { join() } }

    private fun audioFiles() = events.filterIsInstance<DomainEvent.AudioSequence>().flatMap { it.audioSequence.audioFiles }

    private fun statusEvents() = events.filterIsInstance<DomainEvent.NightLoopStatus>()

    /** The first [times] broadcasts matching [match] throw; later ones go through. */
    private fun failBroadcast(times: Int, match: (Any) -> Boolean) {
        val left = AtomicInteger(times)
        whenever(stompPublisher.broadcastGame(eq(gameId), any())).thenAnswer {
            val e = it.arguments[1]
            if (match(e) && left.getAndDecrement() > 0) throw RuntimeException("boom: STOMP down")
            events.add(e); Unit
        }
    }

    private fun isSeerPickChange(e: Any) = e is DomainEvent.NightSubPhaseChanged && e.subPhase == NightSubPhase.SEER_PICK

    private fun req(actor: String) = GameActionRequest(gameId = gameId, actorUserId = actor, actionType = ActionType.HOST_RESUME_NIGHT)

    // ── automatic restart ────────────────────────────────────────────────────

    @Test
    fun `a broadcast that throws once at SEER_PICK - the night still reaches the day, each cue played once`() {
        failBroadcast(1, ::isSeerPickChange)
        val o = orchestrator()
        val job = o.startNightPhase(gameId, newDayNumber = 1)
        awaitSub(NightSubPhase.WEREWOLF_PICK); act(o, NightSubPhase.WEREWOLF_PICK)
        poll("SEER_PICK announced") { events.any(::isSeerPickChange) }
        act(o, NightSubPhase.SEER_PICK)
        job.joinWithin()

        assertThat(game.phase).isEqualTo(GamePhase.DAY_DISCUSSION)
        val audio = audioFiles()
        listOf("wolf_open_eyes.mp3", "wolf_close_eyes.mp3", "seer_open_eyes.mp3", "seer_close_eyes.mp3").forEach { f ->
            assertThat(audio.count { it == f }).describedAs(f).isEqualTo(1)
        }
        assertThat(statusEvents()).isEmpty()
        assertThat(o.isStalled(gameId)).isFalse()
    }

    @Test
    fun `a finished turn at the saved sub-phase is not awaited again`() {
        // The read before SEER_PICK fails once: the saved sub-phase is still the wolves' (finished) turn.
        val failed = java.util.concurrent.atomic.AtomicBoolean(false)
        whenever(nightPhaseRepository.findByGameIdAndDayNumber(gameId, 1)).thenAnswer {
            val wolvesDone = events.any { it is DomainEvent.NightSubPhaseChanged } && ledger.isClaimed(gameId, 1, NightSubPhase.WEREWOLF_PICK)
            if (wolvesDone && failed.compareAndSet(false, true)) throw RuntimeException("boom: DB blip")
            Optional.of(np)
        }
        val o = orchestrator()
        val job = o.startNightPhase(gameId, newDayNumber = 1)
        poll("wolves announced") { events.any { it is DomainEvent.NightSubPhaseChanged } }
        act(o, NightSubPhase.WEREWOLF_PICK)
        awaitSub(NightSubPhase.SEER_PICK); act(o, NightSubPhase.SEER_PICK) // one seer signal is enough
        job.joinWithin()

        assertThat(game.phase).isEqualTo(GamePhase.DAY_DISCUSSION)
        assertThat(failed.get()).isTrue()
        verify(nightPhaseRepository, times(1)).updateSubPhase(gameId, 1, NightSubPhase.WEREWOLF_PICK)
    }

    @Test
    fun `an action that arrives while the loop is down is not reused for the next turn`() {
        // The loop fails announcing WEREWOLF_PICK; the wolves act during the retry pause.
        failBroadcast(1) { it is DomainEvent.NightSubPhaseChanged && it.subPhase == NightSubPhase.WEREWOLF_PICK }
        val o = orchestrator(retryDelayMs = 300)
        val job = o.startNightPhase(gameId, newDayNumber = 1)
        awaitSub(NightSubPhase.WEREWOLF_PICK) // its announcement throws right after this write
        act(o, NightSubPhase.WEREWOLF_PICK)
        awaitSub(NightSubPhase.SEER_PICK)
        Thread.sleep(200) // negative check: the wolves' signal must not end the seer's turn
        assertThat(game.phase).isEqualTo(GamePhase.NIGHT)
        assertThat(job.isActive).isTrue()

        act(o, NightSubPhase.SEER_PICK)
        job.joinWithin()
        assertThat(game.phase).isEqualTo(GamePhase.DAY_DISCUSSION)
    }

    @Test
    fun `resolve throws once - it runs again and the night ends`() {
        whenever(perkService.night1Immunity(any())).thenThrow(RuntimeException("boom: perk read")).thenReturn(Night1Immunity())
        val o = orchestrator()
        val job = o.startNightPhase(gameId, newDayNumber = 1)
        awaitSub(NightSubPhase.WEREWOLF_PICK); act(o, NightSubPhase.WEREWOLF_PICK)
        awaitSub(NightSubPhase.SEER_PICK); act(o, NightSubPhase.SEER_PICK)
        job.joinWithin()

        assertThat(game.phase).isEqualTo(GamePhase.DAY_DISCUSSION)
        verify(winConditionChecker, times(1)).check(any(), any(), any(), any(), any())
        assertThat(audioFiles().count { it == "seer_close_eyes.mp3" }).isEqualTo(1)
    }

    @Test
    fun `night 2 - a failure before the first turn opens restarts from WAITING, each cue played once`() {
        // Night 2 is saved in WAITING until the wolves' turn opens; the first try fails sending wolf_open_eyes.
        val np2 = NightPhase(gameId = gameId, dayNumber = 2)
        whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { (it.arguments[0] as NightPhase).also { n -> np2.subPhase = n.subPhase } }
        whenever(nightPhaseRepository.findByGameIdAndDayNumber(gameId, 2)).thenReturn(Optional.of(np2))
        whenever(nightPhaseRepository.updateSubPhase(eq(gameId), eq(2), any())).thenAnswer { np2.subPhase = it.arguments[2] as NightSubPhase; updates.add(np2.subPhase); 1 }
        failBroadcast(1) { it is DomainEvent.AudioSequence && "wolf_open_eyes.mp3" in it.audioSequence.audioFiles }
        val o = orchestrator(waitingDelayMs = 0)
        val job = o.startNightPhase(gameId, newDayNumber = 2)
        awaitSub(NightSubPhase.WEREWOLF_PICK); assertThat(ledger.claim(gameId, 2, NightSubPhase.WEREWOLF_PICK)).isTrue(); o.submitAction(gameId)
        awaitSub(NightSubPhase.SEER_PICK); assertThat(ledger.claim(gameId, 2, NightSubPhase.SEER_PICK)).isTrue(); o.submitAction(gameId)
        job.joinWithin()

        assertThat(game.phase).isEqualTo(GamePhase.DAY_DISCUSSION)
        val audio = audioFiles()
        listOf("wolf_open_eyes.mp3", "wolf_close_eyes.mp3", "seer_open_eyes.mp3", "seer_close_eyes.mp3").forEach { f ->
            assertThat(audio.count { it == f }).describedAs(f).isEqualTo(1)
        }
        assertThat(o.isStalled(gameId)).isFalse()
    }

    // ── give up, then the host restarts ─────────────────────────────────────

    @Test
    fun `always failing - stops after max attempts, marks the night stalled and tells the table once`() {
        failBroadcast(Int.MAX_VALUE, ::isSeerPickChange)
        val o = orchestrator(maxAttempts = 3)
        val job = o.startNightPhase(gameId, newDayNumber = 1)
        awaitSub(NightSubPhase.WEREWOLF_PICK); act(o, NightSubPhase.WEREWOLF_PICK)
        job.joinWithin()

        assertThat(game.phase).isEqualTo(GamePhase.NIGHT)
        assertThat(o.isStalled(gameId)).isTrue()
        assertThat(statusEvents()).containsExactly(DomainEvent.NightLoopStatus(gameId, stalled = true))
        verify(nightPhaseRepository, times(3)).updateSubPhase(gameId, 1, NightSubPhase.SEER_PICK)
    }

    @Test
    fun `the host resumes a stalled night - it finishes once the fault is gone`() {
        val left = AtomicInteger(3)
        whenever(stompPublisher.broadcastGame(eq(gameId), any())).thenAnswer {
            val e = it.arguments[1]
            if (isSeerPickChange(e) && left.getAndDecrement() > 0) throw RuntimeException("boom")
            events.add(e); Unit
        }
        val o = orchestrator(maxAttempts = 3)
        o.startNightPhase(gameId, newDayNumber = 1).also {
            awaitSub(NightSubPhase.WEREWOLF_PICK); act(o, NightSubPhase.WEREWOLF_PICK)
            it.joinWithin()
        }
        assertThat(o.isStalled(gameId)).isTrue()

        val result = o.resumeNight(req(hostId), GameContext(game, room, players))
        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        assertThat(o.isStalled(gameId)).isFalse()
        poll("SEER_PICK announced") { events.any(::isSeerPickChange) }
        act(o, NightSubPhase.SEER_PICK)
        poll("day") { game.phase == GamePhase.DAY_DISCUSSION }

        assertThat(statusEvents()).containsExactly(
            DomainEvent.NightLoopStatus(gameId, stalled = true),
            DomainEvent.NightLoopStatus(gameId, stalled = false),
        )
        assertThat(audioFiles().count { it == "seer_open_eyes.mp3" }).isEqualTo(1)
    }

    @Test
    fun `resumeNight is rejected for a non-host, outside the night, and while the loop runs`() {
        val o = orchestrator()
        val ctx = GameContext(game, room, players)
        assertThat(o.resumeNight(req("w"), ctx)).isInstanceOf(GameActionResult.Rejected::class.java)

        val job = o.startNightPhase(gameId, newDayNumber = 1)
        awaitSub(NightSubPhase.WEREWOLF_PICK)
        poll("loop waiting") { events.any { it is DomainEvent.NightSubPhaseChanged } }
        assertThat(o.resumeNight(req(hostId), ctx)).isInstanceOf(GameActionResult.Rejected::class.java)
        o.cancelNightPhase(gameId)
        job.joinWithin()

        game.phase = GamePhase.DAY_DISCUSSION
        assertThat(o.resumeNight(req(hostId), ctx)).isInstanceOf(GameActionResult.Rejected::class.java)
    }

    @Test
    fun `a cancelled night is not restarted and not marked stalled`() {
        val o = orchestrator()
        val job = o.startNightPhase(gameId, newDayNumber = 1)
        poll("loop waiting") { events.any { it is DomainEvent.NightSubPhaseChanged } }
        o.cancelNightPhase(gameId)
        job.joinWithin()

        assertThat(job.isCancelled).isTrue()
        assertThat(o.isStalled(gameId)).isFalse()
        assertThat(statusEvents()).isEmpty()
        verify(nightPhaseRepository, times(1)).updateSubPhase(gameId, 1, NightSubPhase.WEREWOLF_PICK)
    }
}
