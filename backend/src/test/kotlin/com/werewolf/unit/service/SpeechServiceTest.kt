package com.werewolf.unit.service

import com.werewolf.game.DomainEvent
import com.werewolf.game.GameContext
import com.werewolf.game.action.GameActionRequest
import com.werewolf.game.action.GameActionResult
import com.werewolf.game.speech.SpeechService
import com.werewolf.game.speech.daySpeechesDone
import com.werewolf.game.timer.HostTimerService
import com.werewolf.game.timer.SpeechTimerExpired
import com.werewolf.game.timer.TimerSnapshot
import com.werewolf.model.*
import com.werewolf.repository.GameRepository
import com.werewolf.repository.SheriffCandidateRepository
import com.werewolf.service.ActionLogService
import com.werewolf.service.GameContextLoader
import com.werewolf.service.SheriffService
import com.werewolf.service.StompPublisher
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * The speech rules shared by the sheriff campaign, the day discussion and the PK speeches.
 * Seats 1..6; the host is seat 1, the sheriff seat 3 where a test has one.
 */
@ExtendWith(MockitoExtension::class)
@org.mockito.junit.jupiter.MockitoSettings(strictness = org.mockito.quality.Strictness.LENIENT)
class SpeechServiceTest {

    @Mock lateinit var gameRepository: GameRepository
    @Mock lateinit var sheriffCandidateRepository: SheriffCandidateRepository
    @Mock lateinit var hostTimerService: HostTimerService
    @Mock lateinit var sheriffService: SheriffService
    @Mock lateinit var stompPublisher: StompPublisher
    @Mock lateinit var contextLoader: GameContextLoader
    @Mock lateinit var actionLogService: ActionLogService
    @Mock lateinit var turnStore: com.werewolf.repository.SpeechTurnStore
    @Mock lateinit var voteInsightService: com.werewolf.service.VoteInsightService

    private lateinit var service: SpeechService

    private val gameId = 7
    private val host = "u1"
    private val idle = TimerSnapshot(0L, 0L, false)
    private val running = TimerSnapshot(40_000L, 75_000L, true)
    private val paused = TimerSnapshot(40_000L, 75_000L, false, paused = true)

    @BeforeEach
    fun setUp() {
        service = SpeechService(
            gameRepository, sheriffCandidateRepository, hostTimerService, sheriffService,
            stompPublisher, contextLoader, actionLogService, turnStore, voteInsightService,
        )
        whenever(hostTimerService.presetsSeconds).thenReturn(listOf(75L, 180L))
        whenever(hostTimerService.vipPresetsSeconds).thenReturn(listOf(180L))
        whenever(voteInsightService.price(any())).thenReturn(150)
        whenever(hostTimerService.snapshot(gameId)).thenReturn(idle)
        whenever(hostTimerService.start(any(), any())).thenReturn(GameActionResult.Success())
        whenever(hostTimerService.pause(any())).thenReturn(GameActionResult.Success())
        whenever(hostTimerService.resume(any())).thenReturn(GameActionResult.Success())
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
    }

    private fun players(dead: Set<Int> = emptySet()) = (1..6).map { seat ->
        GamePlayer(gameId = gameId, userId = "u$seat", seatIndex = seat, role = PlayerRole.VILLAGER).also { it.alive = seat !in dead }
    }

    private fun game(phase: GamePhase, subPhase: String?) = Game(roomId = 1, hostUserId = host).also {
        val f = Game::class.java.getDeclaredField("gameId"); f.isAccessible = true; f.set(it, gameId)
        it.phase = phase
        it.subPhase = subPhase
        it.dayNumber = 2
    }

    private val room = Room(roomCode = "ABCD", hostUserId = host, totalPlayers = 6, hasSheriff = true)

    /** A day at RESULT_REVEALED; [order] as seats, or null when not set yet. */
    private fun day(order: List<Int>? = null, idx: Int = 0, sheriffSeat: Int? = null, dead: Set<Int> = emptySet()): GameContext {
        val g = game(GamePhase.DAY_DISCUSSION, DaySubPhase.RESULT_REVEALED.name)
        g.speechOrder = order?.joinToString(",") { "u$it" }
        g.speechIdx = order?.let { idx }
        g.sheriffUserId = sheriffSeat?.let { "u$it" }
        return GameContext(g, room, players(dead))
    }

    private fun pk(order: List<Int>, idx: Int = 0, dead: Set<Int> = emptySet()): GameContext {
        val g = game(GamePhase.DAY_VOTING, VotingSubPhase.PK_SPEECH.name)
        g.speechOrder = order.joinToString(",") { "u$it" }
        g.speechIdx = idx
        g.pkCandidateUserIds = g.speechOrder
        return GameContext(g, room, players(dead))
    }

    /** Sheriff campaign in SPEECH: [order] as seats, [idx] speaking, [quit] seats have quit. */
    private fun campaign(order: List<Int>, idx: Int, quit: Set<Int> = emptySet()): GameContext {
        val election = SheriffElection(id = 3, gameId = gameId, subPhase = ElectionSubPhase.SPEECH)
        election.speakingOrder = order.joinToString(",") { "u$it" }
        election.currentSpeakerIdx = idx
        whenever(sheriffService.currentSpeakerId(election)).thenReturn("u${order[idx]}")
        whenever(sheriffCandidateRepository.findByElectionId(3)).thenReturn(order.map {
            SheriffCandidate(electionId = 3, userId = "u$it", status = if (it in quit) CandidateStatus.QUIT else CandidateStatus.RUNNING)
        })
        return GameContext(game(GamePhase.SHERIFF_ELECTION, null), room, players(), election = election)
    }

    private fun act(context: GameContext, actor: Int, type: ActionType, target: Int? = null, payload: Map<String, Any?> = emptyMap()) =
        service.handle(GameActionRequest(gameId, "u$actor", type, target?.let { "u$it" }, payload), context)

    private fun start(context: GameContext, actor: Int) = act(context, actor, ActionType.SPEECH_START, payload = mapOf("durationSeconds" to 75))

    private fun assertRejected(result: GameActionResult) = assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
    private fun assertOk(result: GameActionResult) = assertThat(result).isInstanceOf(GameActionResult.Success::class.java)

    // ── Who may start, pause, resume ──────────────────────────────────────────

    @Test
    fun `start - the current speaker and the host may, anyone else may not`() {
        val ctx = day(order = listOf(4, 5, 6, 1, 2, 3))

        assertOk(start(ctx, actor = 4))   // the speaker
        assertOk(start(ctx, actor = 1))   // the host
        assertRejected(start(ctx, actor = 5))
        verify(hostTimerService, org.mockito.kotlin.times(2)).start(gameId, 75L)
    }

    @Test
    fun `start - needs a duration and passes a clock rejection through (first start wins)`() {
        val ctx = day(order = listOf(4, 5, 6))
        assertRejected(act(ctx, 4, ActionType.SPEECH_START))

        vips(4) // a VIP speaker, so 180 reaches the clock
        whenever(hostTimerService.start(gameId, 180L)).thenReturn(GameActionResult.Rejected("The countdown has already started"))
        assertRejected(act(ctx, 1, ActionType.SPEECH_START, payload = mapOf("durationSeconds" to 180)))
    }

    // ── The VIP length (本局VIP) ─────────────────────────────────────────────

    private fun vips(vararg seats: Int) =
        whenever(voteInsightService.isVip(any(), any())).thenAnswer { (it.arguments[1] as String).removePrefix("u").toInt() in seats }

    private fun start(context: GameContext, actor: Int, seconds: Int) =
        act(context, actor, ActionType.SPEECH_START, payload = mapOf("durationSeconds" to seconds))

    @Test
    fun `start - a VIP length only for a VIP speaker, whoever presses`() {
        vips(1) // the host is a VIP, the speaker (seat 4) is not
        val ctx = day(order = listOf(4, 5, 6))
        assertRejected(start(ctx, actor = 4, seconds = 180))
        assertRejected(start(ctx, actor = 1, seconds = 180)) // the host's own VIP gives nobody else 3 minutes
        verify(hostTimerService, never()).start(gameId, 180L)
        assertOk(start(ctx, actor = 4, seconds = 75))

        vips(4)
        assertOk(start(ctx, actor = 4, seconds = 180))
        assertOk(start(ctx, actor = 1, seconds = 180))
        verify(hostTimerService, org.mockito.kotlin.times(2)).start(gameId, 180L)
        // The same check in the sheriff campaign and the PK speeches.
        vips()
        assertRejected(start(campaign(order = listOf(2, 4), idx = 0), actor = 2, seconds = 180))
        assertRejected(start(pk(order = listOf(3, 5)), actor = 3, seconds = 180))
    }

    @Test
    fun `start - the VIP length is checked against the speaker at the moment of the tap`() {
        vips(4)
        // The host's screen still showed the VIP at seat 4; the turn has passed to seat 5.
        assertRejected(start(day(order = listOf(4, 5, 6), idx = 1), actor = 1, seconds = 180))
        verify(hostTimerService, never()).start(any(), any())
    }

    @Test
    fun `start - a VIP check that fails starts nothing`() {
        whenever(voteInsightService.isVip(any(), any())).thenThrow(org.springframework.dao.DataAccessResourceFailureException("db down"))
        org.assertj.core.api.Assertions.assertThatThrownBy { start(day(order = listOf(4, 5, 6)), actor = 4, seconds = 180) }
            .isInstanceOf(org.springframework.dao.DataAccessException::class.java)
        verify(hostTimerService, never()).start(any(), any())
    }

    @Suppress("UNCHECKED_CAST")
    private fun lengths(ctx: GameContext?, user: String) = service.startLengths(ctx, user)["timerPresetsSeconds"] as List<Long>
    private fun lock(ctx: GameContext?, user: String) = service.startLengths(ctx, user)["timerVipLock"]

    @Test
    fun `lengths - the speaker and the host learn what the speaker may start, nobody else learns who paid`() {
        vips(4)
        val ctx = day(order = listOf(4, 5, 6))
        assertThat(lengths(ctx, "u4")).containsExactly(75L, 180L)
        assertThat(lengths(ctx, host)).containsExactly(75L, 180L)
        assertThat(lengths(ctx, "u5")).containsExactly(75L)
        assertThat(lock(ctx, "u4")).isNull()
        assertThat(lock(ctx, "u5")).isNull()
        // Outside a speech, and before the order is set: what every speaker has.
        assertThat(lengths(day(), host)).containsExactly(75L)
        assertThat(lengths(null, host)).containsExactly(75L)
    }

    @Test
    fun `lengths - a speaker who is not a VIP gets the VIP lengths locked with the price, none when perks are off`() {
        vips(1)
        val ctx = day(order = listOf(4, 5, 6))
        assertThat(lengths(ctx, "u4")).containsExactly(75L)
        assertThat(lengths(ctx, host)).containsExactly(75L)
        assertThat(lock(ctx, "u4")).isEqualTo(com.werewolf.game.speech.VipLock(listOf(180L), 150))
        assertThat(lock(ctx, host)).isNull() // the host cannot buy it for the speaker

        whenever(voteInsightService.price(any())).thenReturn(null) // a room with perks off
        assertThat(lock(ctx, "u4")).isNull()
        assertThat(lengths(ctx, "u4")).containsExactly(75L)
    }

    @Test
    fun `lengths - one state read checks the speaker's VIP status once, and not at all for a player who may not start`() {
        vips(1)
        val ctx = day(order = listOf(4, 5, 6))
        service.startLengths(ctx, "u4")
        verify(voteInsightService, org.mockito.kotlin.times(1)).isVip(any(), any())
        service.startLengths(ctx, "u5")
        verify(voteInsightService, org.mockito.kotlin.times(1)).isVip(any(), any())
    }

    @Test
    fun `pause and resume - the current speaker and the host may, anyone else may not`() {
        val ctx = day(order = listOf(4, 5, 6))

        assertOk(act(ctx, 4, ActionType.SPEECH_PAUSE))
        assertOk(act(ctx, 1, ActionType.SPEECH_RESUME))
        assertRejected(act(ctx, 6, ActionType.SPEECH_PAUSE))
        assertRejected(act(ctx, 6, ActionType.SPEECH_RESUME))
        verify(hostTimerService).pause(gameId)
        verify(hostTimerService).resume(gameId)
    }

    @Test
    fun `no speech stage - every speech command is rejected`() {
        val noOrder = day(order = null)
        val hidden = day(order = listOf(4, 5)).also { it.game.subPhase = DaySubPhase.RESULT_HIDDEN.name }
        val voting = pk(listOf(4, 5)).also { it.game.subPhase = VotingSubPhase.RE_VOTING.name }
        val allDone = day(order = listOf(4, 5), idx = 2)

        for (ctx in listOf(noOrder, hidden, voting, allDone)) {
            assertRejected(start(ctx, actor = 1))
            assertRejected(act(ctx, 1, ActionType.SPEECH_PAUSE))
            assertRejected(act(ctx, 1, ActionType.SPEECH_END))
        }
        verify(hostTimerService, never()).start(any(), any())
    }

    @Test
    fun `an outsider is rejected`() {
        assertRejected(service.handle(GameActionRequest(gameId, "stranger", ActionType.SPEECH_PAUSE), day(order = listOf(4, 5))))
    }

    // ── Force-end ─────────────────────────────────────────────────────────────

    @Test
    fun `end - host only, and only once the speech has started`() {
        val ctx = day(order = listOf(4, 5, 6))
        whenever(hostTimerService.snapshot(gameId)).thenReturn(running)
        assertRejected(act(ctx, 4, ActionType.SPEECH_END)) // the speaker cannot end their own speech

        whenever(hostTimerService.snapshot(gameId)).thenReturn(idle)
        assertRejected(act(ctx, 1, ActionType.SPEECH_END)) // not started: the host starts, then ends
        assertThat(ctx.game.speechIdx).isEqualTo(0)
    }

    @Test
    fun `end - running or paused, the turn passes to the next speaker and the clock is cleared`() {
        for (timer in listOf(running, paused)) {
            val ctx = day(order = listOf(4, 5, 6))
            whenever(hostTimerService.snapshot(gameId)).thenReturn(timer)

            assertOk(act(ctx, 1, ActionType.SPEECH_END))

            assertThat(ctx.game.speechIdx).isEqualTo(1)
        }
        verify(hostTimerService, org.mockito.kotlin.times(2)).cancel(gameId)
    }

    @Test
    fun `end - speakers who are out are skipped`() {
        val ctx = day(order = listOf(4, 5, 6, 2), dead = setOf(5, 6))
        whenever(hostTimerService.snapshot(gameId)).thenReturn(running)

        act(ctx, 1, ActionType.SPEECH_END)

        assertThat(ctx.game.speechIdx).isEqualTo(3)
    }

    @Test
    fun `end - after the last day speaker the speeches are done and the day waits for the host`() {
        val ctx = day(order = listOf(4, 5), idx = 1)
        whenever(hostTimerService.snapshot(gameId)).thenReturn(running)
        assertThat(ctx.game.daySpeechesDone()).isFalse()

        act(ctx, 1, ActionType.SPEECH_END)

        assertThat(ctx.game.daySpeechesDone()).isTrue()
        assertThat(ctx.game.phase).isEqualTo(GamePhase.DAY_DISCUSSION)
        assertThat(ctx.game.subPhase).isEqualTo(DaySubPhase.RESULT_REVEALED.name)
    }

    @Test
    fun `end - after the last PK speaker the re-vote opens by itself`() {
        val ctx = pk(order = listOf(2, 5), idx = 1)
        whenever(hostTimerService.snapshot(gameId)).thenReturn(running)

        act(ctx, 1, ActionType.SPEECH_END)

        assertThat(ctx.game.subPhase).isEqualTo(VotingSubPhase.RE_VOTING.name)
        val captor = argumentCaptor<Any>()
        verify(stompPublisher).broadcastGameAfterCommit(eq(gameId), captor.capture())
        val event = captor.firstValue as DomainEvent.PhaseChanged
        assertThat(event.subPhase).isEqualTo(VotingSubPhase.RE_VOTING.name)
    }

    @Test
    fun `end - in the sheriff campaign the campaign's own advance runs`() {
        val ctx = campaign(order = listOf(2, 4, 6), idx = 0)
        whenever(hostTimerService.snapshot(gameId)).thenReturn(running)

        assertOk(act(ctx, 1, ActionType.SPEECH_END))

        verify(sheriffService).advanceToNextSpeaker(ctx, ctx.election ?: error("no election"))
    }

    @Test
    fun `sheriff campaign - the speaking candidate may start, another candidate may not`() {
        val ctx = campaign(order = listOf(2, 4, 6), idx = 1)
        assertOk(start(ctx, actor = 4))
        assertRejected(start(ctx, actor = 6))
    }

    // ── Expiry ────────────────────────────────────────────────────────────────

    // The expiry takes no lock: it reads, then writes with one conditional statement
    // (SpeechTurnStore, run for real in SpeechFlowIntegrationTest). Here: what it asks for.

    @Test
    fun `timer expiry - day - asks to pass the turn from that run and that speaker, then tells the clients`() {
        val ctx = day(order = listOf(4, 5, 6))
        whenever(contextLoader.load(gameId)).thenReturn(ctx)
        whenever(turnStore.passTurnOnExpiry(gameId, 1_000L, 0, 1, "DAY_DISCUSSION", "RESULT_REVEALED", "RESULT_REVEALED")).thenReturn(true)

        service.onTimerExpired(SpeechTimerExpired(gameId, 1_000L))

        verify(turnStore).passTurnOnExpiry(gameId, 1_000L, 0, 1, "DAY_DISCUSSION", "RESULT_REVEALED", "RESULT_REVEALED")
        verify(stompPublisher).broadcastGame(eq(gameId), any<DomainEvent.TimerUpdated>())
        verify(stompPublisher).broadcastGame(eq(gameId), any<DomainEvent.PhaseChanged>())
        verify(contextLoader, never()).loadForUpdate(any())
    }

    @Test
    fun `timer expiry - skips a speaker who is out`() {
        val ctx = day(order = listOf(4, 5, 6), dead = setOf(5))
        whenever(contextLoader.load(gameId)).thenReturn(ctx)

        service.onTimerExpired(SpeechTimerExpired(gameId, 1_000L))

        verify(turnStore).passTurnOnExpiry(gameId, 1_000L, 0, 2, "DAY_DISCUSSION", "RESULT_REVEALED", "RESULT_REVEALED")
    }

    @Test
    fun `timer expiry - the last PK speaker - the same statement opens the re-vote`() {
        val ctx = pk(order = listOf(3, 5), idx = 1)
        whenever(contextLoader.load(gameId)).thenReturn(ctx)

        service.onTimerExpired(SpeechTimerExpired(gameId, 1_000L))

        verify(turnStore).passTurnOnExpiry(gameId, 1_000L, 1, 2, "DAY_VOTING", "PK_SPEECH", "RE_VOTING")
    }

    @Test
    fun `timer expiry - dropped when a pause, a force-end or a restart was first - nothing is sent`() {
        val ctx = day(order = listOf(4, 5, 6))
        whenever(contextLoader.load(gameId)).thenReturn(ctx)
        whenever(turnStore.passTurnOnExpiry(any(), any(), any(), any(), any(), any(), any())).thenReturn(false)

        service.onTimerExpired(SpeechTimerExpired(gameId, 1_000L))

        verify(stompPublisher, never()).broadcastGame(any(), any())
        verify(gameRepository, never()).save(any<Game>())
        verify(hostTimerService, never()).cancel(any())
    }

    @Test
    fun `timer expiry - sheriff campaign - stops the run, then passes the turn or opens the vote`() {
        val mid = campaign(order = listOf(2, 4, 6), idx = 0, quit = setOf(4))
        whenever(contextLoader.load(gameId)).thenReturn(mid)
        whenever(turnStore.stopExpired(gameId, 1_000L)).thenReturn(true)
        service.onTimerExpired(SpeechTimerExpired(gameId, 1_000L))
        verify(turnStore).passSheriffTurn(3, 0, 2, "SPEECH", "SPEECH") // seat 4 quit: skipped

        val last = campaign(order = listOf(2, 4, 6), idx = 2)
        whenever(contextLoader.load(gameId)).thenReturn(last)
        service.onTimerExpired(SpeechTimerExpired(gameId, 1_000L))
        verify(turnStore).passSheriffTurn(3, 2, 2, "SPEECH", "VOTING")
    }

    @Test
    fun `timer expiry - sheriff campaign - a run that is no longer live changes nothing`() {
        val ctx = campaign(order = listOf(2, 4, 6), idx = 0)
        whenever(contextLoader.load(gameId)).thenReturn(ctx)
        whenever(turnStore.stopExpired(gameId, 1_000L)).thenReturn(false)

        service.onTimerExpired(SpeechTimerExpired(gameId, 1_000L))

        verify(turnStore, never()).passSheriffTurn(any(), any(), any(), any(), any())
        verify(stompPublisher, never()).broadcastGame(any(), any())
    }

    // ── Staying in step with other actions ────────────────────────────────────

    @Test
    fun `settle - the current speaker went out, the turn passes on and the clock is cleared`() {
        val ctx = day(order = listOf(4, 5, 6), dead = setOf(4))
        ctx.game.timerRunning = true
        whenever(contextLoader.load(gameId)).thenReturn(ctx)

        service.settle(ctx.game)

        assertThat(ctx.game.speechIdx).isEqualTo(1)
        verify(hostTimerService).cancel(gameId)
    }

    @Test
    fun `settle - a later speaker went out, nothing moves`() {
        val ctx = day(order = listOf(4, 5, 6), dead = setOf(6))
        ctx.game.timerRunning = true
        whenever(contextLoader.load(gameId)).thenReturn(ctx)

        service.settle(ctx.game)

        assertThat(ctx.game.speechIdx).isEqualTo(0)
        verify(hostTimerService, never()).cancel(any())
    }

    @Test
    fun `settle - self-destruct or a winning duel stops the speeches, the clock is cleared`() {
        val ctx = day(order = listOf(4, 5, 6))
        ctx.game.timerRunning = true
        ctx.game.daySkipVoting = true
        whenever(contextLoader.load(gameId)).thenReturn(ctx)

        service.settle(ctx.game)

        verify(hostTimerService).cancel(gameId)
        assertThat(service.buildState(ctx) { it }).isNull() // the card is gone
    }

    @Test
    fun `settle - a badge handover resets the clock and keeps the same speaker`() {
        val ctx = day(order = listOf(4, 5, 6), idx = 1)
        ctx.game.timerPausedRemainingMs = 20_000L
        ctx.game.subPhase = DaySubPhase.BADGE_HANDOVER.name
        whenever(contextLoader.load(gameId)).thenReturn(ctx)

        service.settle(ctx.game)

        verify(hostTimerService).cancel(gameId)
        assertThat(ctx.game.speechIdx).isEqualTo(1)
        assertThat(ctx.game.speechOrder).isEqualTo("u4,u5,u6")
    }

    @Test
    fun `settle - every PK speaker is out, the re-vote opens`() {
        val ctx = pk(order = listOf(2, 5), dead = setOf(2, 5))
        whenever(contextLoader.load(gameId)).thenReturn(ctx)

        service.settle(ctx.game)

        assertThat(ctx.game.subPhase).isEqualTo(VotingSubPhase.RE_VOTING.name)
    }

    @Test
    fun `settle - nothing on the clock and no open speeches, no load at all`() {
        service.settle(game(GamePhase.NIGHT, null))
        verify(contextLoader, never()).load(any())
    }

    // ── Day order ─────────────────────────────────────────────────────────────

    /** [first] = the seat that speaks first under the option; [side] = which way round. */
    private fun setOrder(ctx: GameContext, actor: Int, first: Int?, side: String? = "RIGHT") =
        act(ctx, actor, ActionType.DAY_SET_SPEECH_ORDER, target = first, payload = mapOf("side" to side))

    /** Seats that went out last night (or were shot at dawn), as the action log reports them. */
    private fun lastNight(vararg seats: Int) =
        whenever(actionLogService.nightAndShotDeaths(gameId, 2)).thenReturn(seats.map { "u$it" }.toSet())

    @Test
    fun `day order - one death - 死左 goes down from the dead seat, the sheriff last`() {
        val ctx = day(sheriffSeat = 3, dead = setOf(5))
        lastNight(5)

        assertOk(setOrder(ctx, actor = 3, first = 4, side = "LEFT"))

        assertThat(ctx.game.speechOrder).isEqualTo("u4,u2,u1,u6,u3")
        assertThat(ctx.game.speechIdx).isEqualTo(0)
        verify(actionLogService).recordSpeechOrder(gameId, 2, listOf(4, 2, 1, 6, 3))
    }

    @Test
    fun `day order - one death - 死右 goes up from the dead seat, wrapping round`() {
        val ctx = day(sheriffSeat = 3, dead = setOf(5))
        lastNight(5)

        assertOk(setOrder(ctx, actor = 3, first = 6, side = "RIGHT"))

        assertThat(ctx.game.speechOrder).isEqualTo("u6,u1,u2,u4,u3")
    }

    @Test
    fun `day order - a sheriff and no death - 警左 or 警右, never a free pick`() {
        assertRejected(setOrder(day(sheriffSeat = 3), actor = 3, first = 5))

        val ctx = day(sheriffSeat = 3)
        assertOk(setOrder(ctx, actor = 3, first = 4, side = "RIGHT"))

        assertThat(ctx.game.speechOrder).isEqualTo("u4,u5,u6,u1,u2,u3")
    }

    @Test
    fun `day order - a sheriff and two deaths - 警左 or 警右, not beside the dead`() {
        lastNight(5, 6)
        assertRejected(setOrder(day(sheriffSeat = 3, dead = setOf(5, 6)), actor = 3, first = 1, side = "RIGHT"))

        val ctx = day(sheriffSeat = 3, dead = setOf(5, 6))
        assertOk(setOrder(ctx, actor = 3, first = 2, side = "LEFT"))

        assertThat(ctx.game.speechOrder).isEqualTo("u2,u1,u4,u3")
    }

    @Test
    fun `day order - no sheriff and no death - the host picks who speaks first and the side`() {
        val ctx = day()
        assertRejected(setOrder(ctx, actor = 4, first = 2))

        assertOk(setOrder(ctx, actor = 1, first = 2))

        assertThat(ctx.game.speechOrder).isEqualTo("u2,u3,u4,u5,u6,u1")
    }

    @Test
    fun `day order - no sheriff and deaths apart - only beside one of last night's dead`() {
        lastNight(2, 5)
        assertRejected(setOrder(day(dead = setOf(2, 5)), actor = 1, first = 3, side = "LEFT"))

        val ctx = day(dead = setOf(2, 5))
        assertOk(setOrder(ctx, actor = 1, first = 4, side = "LEFT"))

        assertThat(ctx.game.speechOrder).isEqualTo("u4,u3,u1,u6")
    }

    @Test
    fun `day order - a dead sheriff holds no badge, the host sets it`() {
        val ctx = day(sheriffSeat = 3, dead = setOf(3))
        assertThat(service.dayOrderChooser(ctx)).isEqualTo(host)
        assertOk(setOrder(ctx, actor = 1, first = 2))
        assertThat(ctx.game.speechOrder).isEqualTo("u2,u4,u5,u6,u1")
    }

    @Test
    fun `day order - the host may set it instead of the sheriff, others may not`() {
        assertThat(service.dayOrderChooser(day(sheriffSeat = 3))).isEqualTo("u3")
        assertRejected(setOrder(day(sheriffSeat = 3), actor = 5, first = 4))
        assertOk(setOrder(day(sheriffSeat = 3), actor = 1, first = 4))
    }

    @Test
    fun `day order - an order that is not on offer is refused`() {
        lastNight(5)
        fun ctx() = day(sheriffSeat = 3, dead = setOf(5))
        assertRejected(setOrder(ctx(), actor = 3, first = 2, side = "LEFT"))    // beside the sheriff, not beside the dead
        assertRejected(setOrder(ctx(), actor = 3, first = 4, side = "RIGHT"))   // the wrong way from that seat
        assertRejected(setOrder(ctx(), actor = 3, first = 5, side = "LEFT"))    // a dead player
        assertRejected(setOrder(ctx(), actor = 3, first = 3, side = "LEFT"))    // the sheriff speaks last
        assertRejected(setOrder(ctx(), actor = 3, first = 4, side = "ASC"))     // the old direction words
        assertRejected(setOrder(ctx(), actor = 3, first = 4, side = null))
        assertRejected(setOrder(ctx(), actor = 3, first = null, side = "LEFT"))
        verify(gameRepository, never()).save(any<Game>())
    }

    @Test
    fun `day order - a shot at dawn changes what is on offer - the choice made before it is refused`() {
        // The sheriff saw 死左 beside seat 5 (first speaker 4). Before the tap arrives, a shot takes seat 4.
        lastNight(5, 4)
        val ctx = day(sheriffSeat = 3, dead = setOf(5, 4))

        assertRejected(setOrder(ctx, actor = 3, first = 4, side = "LEFT"))
        assertThat(ctx.game.speechOrder).isNull()

        assertOk(setOrder(ctx, actor = 3, first = 2, side = "LEFT")) // now 警左
    }

    @Test
    fun `day order - last night's dead cannot be read - nothing is set`() {
        whenever(actionLogService.nightAndShotDeaths(gameId, 2)).thenThrow(IllegalStateException("db down"))
        val ctx = day(sheriffSeat = 3)

        org.assertj.core.api.Assertions.assertThatThrownBy { setOrder(ctx, actor = 3, first = 4) }
            .isInstanceOf(IllegalStateException::class.java)

        assertThat(ctx.game.speechOrder).isNull()
        verify(gameRepository, never()).save(any<Game>())
    }

    @Test
    fun `day order - final once set, and only after the reveal on a day with a vote`() {
        assertRejected(setOrder(day(order = listOf(4, 5), sheriffSeat = 3), actor = 3, first = 4))
        assertRejected(setOrder(day(sheriffSeat = 3).also { it.game.subPhase = DaySubPhase.RESULT_HIDDEN.name }, actor = 3, first = 4))
        assertRejected(setOrder(day(sheriffSeat = 3).also { it.game.subPhase = DaySubPhase.BADGE_HANDOVER.name }, actor = 3, first = 4))
        assertRejected(setOrder(day(sheriffSeat = 3).also { it.game.daySkipVoting = true }, actor = 3, first = 4))
    }

    @Test
    fun `state - while the order is awaited everyone gets what may be chosen, as seats`() {
        lastNight(5)
        val state = service.buildState(day(sheriffSeat = 3, dead = setOf(5))) { it } ?: error("no state")

        @Suppress("UNCHECKED_CAST")
        val choice = state["orderChoice"] as Map<String, Any?>
        assertThat(choice["kind"]).isEqualTo("DEAD")
        assertThat(choice["lastNightDead"]).isEqualTo(listOf("u5"))
        assertThat(choice["options"]).isEqualTo(listOf(
            mapOf("side" to "LEFT", "anchorUserId" to null, "firstUserId" to "u4", "seats" to listOf(4, 2, 1, 6, 3)),
            mapOf("side" to "RIGHT", "anchorUserId" to null, "firstUserId" to "u6", "seats" to listOf(6, 1, 2, 4, 3)),
        ))

        // Once the order is set there is nothing left to choose.
        assertThat((service.buildState(day(order = listOf(4, 5, 6))) { it } ?: error("no state"))["orderChoice"]).isNull()
    }

    // ── State ─────────────────────────────────────────────────────────────────

    @Test
    fun `state - choosing, then waiting, running, paused and done`() {
        val choosing = service.buildState(day(sheriffSeat = 3)) { it } ?: error("no state")
        assertThat(choosing["status"]).isEqualTo("CHOOSING")
        assertThat(choosing["chooserUserId"]).isEqualTo("u3")
        assertThat(choosing["stage"]).isEqualTo("DAY")

        val ctx = day(order = listOf(4, 5, 6), idx = 1, dead = setOf(6))
        val waiting = service.buildState(ctx) { "n-$it" } ?: error("no state")
        assertThat(waiting["status"]).isEqualTo("WAITING")
        assertThat(waiting["currentSpeakerId"]).isEqualTo("u5")
        assertThat(waiting["currentIdx"]).isEqualTo(1)
        assertThat(waiting["chooserUserId"]).isNull()
        @Suppress("UNCHECKED_CAST")
        val order = waiting["order"] as List<Map<String, Any?>>
        assertThat(order.map { it["seatIndex"] }).containsExactly(4, 5, 6)
        assertThat(order.map { it["out"] }).containsExactly(false, false, true)
        assertThat(order[0]["nickname"]).isEqualTo("n-u4")

        whenever(hostTimerService.snapshot(gameId)).thenReturn(running)
        assertThat(service.buildState(ctx) { it }?.get("status")).isEqualTo("RUNNING")
        whenever(hostTimerService.snapshot(gameId)).thenReturn(paused)
        assertThat(service.buildState(ctx) { it }?.get("status")).isEqualTo("PAUSED")

        val done = service.buildState(day(order = listOf(4, 5), idx = 2)) { it } ?: error("no state")
        assertThat(done["status"]).isEqualTo("DONE")
        assertThat(done["currentSpeakerId"]).isNull()
    }

    @Test
    fun `state - sheriff campaign marks quitters out, and is absent before the draw`() {
        val state = service.buildState(campaign(order = listOf(2, 4, 6), idx = 0, quit = setOf(4))) { it } ?: error("no state")
        assertThat(state["stage"]).isEqualTo("SHERIFF")
        @Suppress("UNCHECKED_CAST")
        assertThat((state["order"] as List<Map<String, Any?>>).map { it["out"] }).containsExactly(false, true, false)

        val beforeDraw = campaign(order = listOf(2, 4, 6), idx = 0)
        whenever(sheriffService.currentSpeakerId(beforeDraw.election ?: error("no election"))).thenReturn(null)
        assertThat(service.buildState(beforeDraw) { it }).isNull()
    }

    @Test
    fun `state - none outside a speech stage`() {
        assertThat(service.buildState(GameContext(game(GamePhase.NIGHT, null), room, players())) { it }).isNull()
        assertThat(service.buildState(pk(listOf(2, 5)).also { it.game.subPhase = VotingSubPhase.RE_VOTING.name }) { it }).isNull()
    }
}
