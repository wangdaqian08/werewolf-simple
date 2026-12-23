package com.werewolf.unit.service

import com.werewolf.game.DomainEvent
import com.werewolf.game.GameContext
import com.werewolf.game.action.GameActionRequest
import com.werewolf.game.action.GameActionResult
import com.werewolf.game.timer.HostTimerService
import com.werewolf.model.*
import com.werewolf.repository.*
import com.werewolf.service.ActionLogService
import com.werewolf.service.SheriffService
import com.werewolf.service.StompPublisher
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.util.*

@ExtendWith(MockitoExtension::class)
@org.mockito.junit.jupiter.MockitoSettings(strictness = org.mockito.quality.Strictness.LENIENT)
class SheriffServiceTest {

    @Mock lateinit var gameRepository: GameRepository
    @Mock lateinit var gamePlayerRepository: GamePlayerRepository
    @Mock lateinit var sheriffElectionRepository: SheriffElectionRepository
    @Mock lateinit var sheriffCandidateRepository: SheriffCandidateRepository
    @Mock lateinit var voteRepository: VoteRepository
    @Mock lateinit var userRepository: UserRepository
    @Mock lateinit var stompPublisher: StompPublisher
    @Mock lateinit var actionLogService: ActionLogService
    @Mock lateinit var hostTimerService: HostTimerService
    private lateinit var sheriffService: SheriffService

    @BeforeEach
    fun setUp() {
        sheriffService = SheriffService(
            gameRepository, gamePlayerRepository, sheriffElectionRepository,
            sheriffCandidateRepository, voteRepository, userRepository,
            stompPublisher,
            actionLogService,
            hostTimerService,
        )
    }

    private val gameId = 10
    private val electionId = 20
    private val hostId = "host:001"
    private val guestId = "guest:001"

    private fun game() = Game(roomId = 1, hostUserId = hostId).also {
        val f = Game::class.java.getDeclaredField("gameId"); f.isAccessible = true; f.set(it, gameId)
        it.phase = GamePhase.SHERIFF_ELECTION
    }

    // HOST_DRAW by default here: most speech tests cover the host-drawn order; RANDOM tests pass it explicitly.
    private fun room(speechOrder: SheriffSpeechOrder = SheriffSpeechOrder.HOST_DRAW) =
        Room(roomCode = "ABCD", hostUserId = hostId, totalPlayers = 4, hasSheriff = true,
            config = GameConfig(sheriffSpeechOrder = speechOrder))

    private fun player(userId: String, seat: Int = 0) =
        GamePlayer(gameId = gameId, userId = userId, seatIndex = seat, role = PlayerRole.VILLAGER)

    private fun election(
        subPhase: ElectionSubPhase = ElectionSubPhase.SIGNUP,
        speakingOrder: String? = null,
        currentSpeakerIdx: Int = 0,
        pkCandidateUserIds: String? = null,
    ) = SheriffElection(
        gameId = gameId, subPhase = subPhase, speakingOrder = speakingOrder, currentSpeakerIdx = currentSpeakerIdx,
        pkCandidateUserIds = pkCandidateUserIds,
    ).also {
        val f = SheriffElection::class.java.getDeclaredField("id"); f.isAccessible = true; f.set(it, electionId)
    }

    private fun context(
        election: SheriffElection? = election(),
        players: List<GamePlayer> = listOf(player(hostId, 0), player(guestId, 1)),
        speechOrder: SheriffSpeechOrder = SheriffSpeechOrder.HOST_DRAW,
    ): GameContext {
        val game = game()
        return GameContext(game, room(speechOrder), players, election = election)
    }

    // ── Group 1: pass() action ─────────────────────────────────────────────────

    @Test
    fun `pass - inserts QUIT candidate when player has no prior record`() {
        val ctx = context()
        whenever(sheriffCandidateRepository.findByElectionId(electionId)).thenReturn(emptyList())
        whenever(sheriffCandidateRepository.save(any<SheriffCandidate>())).thenAnswer { it.arguments[0] }

        val req = GameActionRequest(gameId, guestId, ActionType.SHERIFF_PASS)
        val result = sheriffService.handle(req, ctx)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        val savedCaptor = argumentCaptor<SheriffCandidate>()
        verify(sheriffCandidateRepository).save(savedCaptor.capture())
        assertThat(savedCaptor.firstValue.status).isEqualTo(CandidateStatus.QUIT)
        assertThat(savedCaptor.firstValue.userId).isEqualTo(guestId)

        val eventCaptor = argumentCaptor<DomainEvent>()
        verify(stompPublisher).broadcastGame(eq(gameId), eventCaptor.capture())
        val event = eventCaptor.firstValue as DomainEvent.PhaseChanged
        assertThat(event.phase).isEqualTo(GamePhase.SHERIFF_ELECTION)
        assertThat(event.subPhase).isEqualTo(ElectionSubPhase.SIGNUP.name)
    }

    @Test
    fun `pass - idempotent when player already QUIT`() {
        val ctx = context()
        val existingCandidate = SheriffCandidate(electionId = electionId, userId = guestId, status = CandidateStatus.QUIT)
        whenever(sheriffCandidateRepository.findByElectionId(electionId)).thenReturn(listOf(existingCandidate))

        val req = GameActionRequest(gameId, guestId, ActionType.SHERIFF_PASS)
        val result = sheriffService.handle(req, ctx)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        // No new save for existing QUIT record
        verify(sheriffCandidateRepository, never()).save(any<SheriffCandidate>())
    }

    @Test
    fun `pass - rejected when not in SIGNUP sub-phase`() {
        val ctx = context(election = election(subPhase = ElectionSubPhase.SPEECH, speakingOrder = guestId))

        val req = GameActionRequest(gameId, guestId, ActionType.SHERIFF_PASS)
        val result = sheriffService.handle(req, ctx)

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat((result as GameActionResult.Rejected).reason).contains("Sign-up period is over")
        verify(sheriffCandidateRepository, never()).save(any<SheriffCandidate>())
    }

    // ── Group 2: buildState() hasPassed and canVote ────────────────────────────

    @Test
    fun `buildState - hasPassed true when player has QUIT record not in speaking order`() {
        val myPlayer = player(guestId, 1)
        val election = election(subPhase = ElectionSubPhase.SIGNUP, speakingOrder = "other:001,other:002")
        val quitCandidate = SheriffCandidate(electionId = electionId, userId = guestId, status = CandidateStatus.QUIT)

        whenever(sheriffElectionRepository.findByGameId(gameId)).thenReturn(Optional.of(election))
        whenever(sheriffCandidateRepository.findByElectionId(electionId)).thenReturn(listOf(quitCandidate))
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())
        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumberAndVoterUserId(
            gameId, VoteContext.SHERIFF_ELECTION, 1, guestId
        )).thenReturn(Optional.empty())

        val game = game()
        val players = listOf(player(hostId, 0), myPlayer)
        val state = sheriffService.buildState(gameId, game, myPlayer, players)

        assertThat(state["hasPassed"]).isEqualTo(true)
        assertThat(state["canVote"]).isEqualTo(true)
    }

    @Test
    fun `buildState - hasPassed false and canVote false when player QUIT in speaking order`() {
        val myPlayer = player(guestId, 1)
        val election = election(subPhase = ElectionSubPhase.SPEECH, speakingOrder = "$guestId,other:001")
        val quitCandidate = SheriffCandidate(electionId = electionId, userId = guestId, status = CandidateStatus.QUIT)

        whenever(sheriffElectionRepository.findByGameId(gameId)).thenReturn(Optional.of(election))
        whenever(sheriffCandidateRepository.findByElectionId(electionId)).thenReturn(listOf(quitCandidate))
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())
        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumberAndVoterUserId(
            gameId, VoteContext.SHERIFF_ELECTION, 1, guestId
        )).thenReturn(Optional.empty())

        val game = game()
        val players = listOf(player(hostId, 0), myPlayer)
        val state = sheriffService.buildState(gameId, game, myPlayer, players)

        assertThat(state["hasPassed"]).isEqualTo(false)
        assertThat(state["canVote"]).isEqualTo(false)
    }

    @Test
    fun `buildState - canVote true when player is not a candidate`() {
        val myPlayer = player(guestId, 1)
        val election = election(subPhase = ElectionSubPhase.SIGNUP)

        whenever(sheriffElectionRepository.findByGameId(gameId)).thenReturn(Optional.of(election))
        // No candidate record for guestId
        whenever(sheriffCandidateRepository.findByElectionId(electionId)).thenReturn(emptyList())
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())
        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumberAndVoterUserId(
            gameId, VoteContext.SHERIFF_ELECTION, 1, guestId
        )).thenReturn(Optional.empty())

        val game = game()
        val players = listOf(player(hostId, 0), myPlayer)
        val state = sheriffService.buildState(gameId, game, myPlayer, players)

        assertThat(state["hasPassed"]).isEqualTo(false)
        assertThat(state["canVote"]).isEqualTo(true)
    }

    @Test
    fun `buildState - canVote false when the player is dead`() {
        // Declared out by the host mid-election: vote() rejects "Dead players cannot vote".
        val myPlayer = player(guestId, 1).also { it.alive = false }
        val election = election(subPhase = ElectionSubPhase.VOTING, speakingOrder = "other:001")

        whenever(sheriffElectionRepository.findByGameId(gameId)).thenReturn(Optional.of(election))
        whenever(sheriffCandidateRepository.findByElectionId(electionId)).thenReturn(emptyList())
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())
        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumberAndVoterUserId(
            gameId, VoteContext.SHERIFF_ELECTION, 1, guestId
        )).thenReturn(Optional.empty())

        val state = sheriffService.buildState(gameId, game(), myPlayer, listOf(player(hostId, 0), myPlayer))

        assertThat(state["canVote"]).isEqualTo(false)
    }

    // ── Group 2b: signUp() action ────────────────────────────────────────────

    @Test
    fun `signUp - success when alive player signs up for first time`() {
        val ctx = context()
        whenever(sheriffCandidateRepository.findByElectionId(electionId)).thenReturn(emptyList())
        whenever(sheriffCandidateRepository.save(any<SheriffCandidate>())).thenAnswer { it.arguments[0] }

        val req = GameActionRequest(gameId, guestId, ActionType.SHERIFF_CAMPAIGN)
        val result = sheriffService.handle(req, ctx)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        val captor = argumentCaptor<SheriffCandidate>()
        verify(sheriffCandidateRepository).save(captor.capture())
        assertThat(captor.firstValue.userId).isEqualTo(guestId)
        assertThat(captor.firstValue.status).isEqualTo(CandidateStatus.RUNNING)
    }

    @Test
    fun `signUp - rejected when player is dead`() {
        val deadPlayer = player(guestId, 1).also { it.alive = false }
        val ctx = context(players = listOf(player(hostId, 0), deadPlayer))

        val req = GameActionRequest(gameId, guestId, ActionType.SHERIFF_CAMPAIGN)
        val result = sheriffService.handle(req, ctx)

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat((result as GameActionResult.Rejected).reason).contains("Dead")
    }

    @Test
    fun `signUp - re-signup after quit resets status to RUNNING`() {
        val ctx = context()
        val quitCandidate = SheriffCandidate(electionId = electionId, userId = guestId, status = CandidateStatus.QUIT)
        whenever(sheriffCandidateRepository.findByElectionId(electionId)).thenReturn(listOf(quitCandidate))
        whenever(sheriffCandidateRepository.save(any<SheriffCandidate>())).thenAnswer { it.arguments[0] }

        val req = GameActionRequest(gameId, guestId, ActionType.SHERIFF_CAMPAIGN)
        val result = sheriffService.handle(req, ctx)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        assertThat(quitCandidate.status).isEqualTo(CandidateStatus.RUNNING)
    }

    @Test
    fun `signUp - rejected when not in SIGNUP sub-phase`() {
        val ctx = context(election = election(subPhase = ElectionSubPhase.SPEECH, speakingOrder = guestId))

        val req = GameActionRequest(gameId, guestId, ActionType.SHERIFF_CAMPAIGN)
        val result = sheriffService.handle(req, ctx)

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat((result as GameActionResult.Rejected).reason).contains("Sign-up period is over")
    }

    // ── Group 2c: advanceToNextSpeaker() ──────────────────────────────────────

    @Test
    fun `startSpeech - candidates wait in seat order with nobody speaking`() {
        val players = listOf(player(hostId, 0), player("c:10", 10), player("c:2", 2), player("c:7", 7))
        whenever(sheriffCandidateRepository.findByElectionId(electionId)).thenReturn(
            listOf("c:10", "c:2", "c:7").map { SheriffCandidate(electionId = electionId, userId = it, status = CandidateStatus.RUNNING) }
        )
        val election = election(subPhase = ElectionSubPhase.SIGNUP)

        val result = sheriffService.handle(
            GameActionRequest(gameId, hostId, ActionType.SHERIFF_START_SPEECH),
            context(election = election, players = players),
        )

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        assertThat(election.speakingOrder).isEqualTo("c:2,c:7,c:10")
        assertThat(election.currentSpeakerIdx).isEqualTo(SheriffService.NO_SPEAKER)
    }

    @Test
    fun `startSpeech - a lone candidate is elected at once, no speech and no vote`() {
        whenever(sheriffCandidateRepository.findByElectionId(electionId)).thenReturn(
            listOf(SheriffCandidate(electionId = electionId, userId = guestId, status = CandidateStatus.RUNNING))
        )
        val election = election(subPhase = ElectionSubPhase.SIGNUP)
        val ctx = context(election = election)

        sheriffService.handle(GameActionRequest(gameId, hostId, ActionType.SHERIFF_START_SPEECH), ctx)

        assertSoleElected(election, ctx, guestId)
    }

    /** The lone candidate went straight to RESULT as sheriff, with SheriffElected + RESULT broadcast. */
    private fun assertSoleElected(election: SheriffElection, ctx: GameContext, winner: String) {
        assertThat(election.subPhase).isEqualTo(ElectionSubPhase.RESULT)
        assertThat(election.electedSheriffUserId).isEqualTo(winner)
        assertThat(ctx.game.sheriffUserId).isEqualTo(winner)
        // A one-entry, zero-vote tally: the review builders read it as elected, not host-appointed.
        verify(actionLogService).recordSheriffResult(gameId, ctx.game.dayNumber, winner, emptyList(), mapOf(winner to 0))
        val events = argumentCaptor<DomainEvent>()
        verify(stompPublisher, atLeastOnce()).broadcastGame(eq(gameId), events.capture())
        assertThat(events.allValues).anyMatch { it is DomainEvent.SheriffElected && it.sheriffUserId == winner }
        assertThat(events.allValues).anyMatch {
            it is DomainEvent.PhaseChanged && it.subPhase == ElectionSubPhase.RESULT.name
        }
        assertThat(events.allValues).noneMatch {
            it is DomainEvent.PhaseChanged && it.subPhase in setOf(ElectionSubPhase.SPEECH.name, ElectionSubPhase.VOTING.name)
        }
    }

    @Test
    fun `startSpeech - a RANDOM room shuffles the candidates and the first one speaks at once`() {
        val players = listOf(player(hostId, 0), player("c:10", 10), player("c:2", 2), player("c:7", 7))
        whenever(sheriffCandidateRepository.findByElectionId(electionId)).thenReturn(
            listOf("c:10", "c:2", "c:7").map { SheriffCandidate(electionId = electionId, userId = it, status = CandidateStatus.RUNNING) }
        )
        val election = election(subPhase = ElectionSubPhase.SIGNUP)

        val result = sheriffService.handle(
            GameActionRequest(gameId, hostId, ActionType.SHERIFF_START_SPEECH),
            context(election = election, players = players, speechOrder = SheriffSpeechOrder.RANDOM),
        )

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        assertThat(election.speakingOrder!!.split(",")).containsExactlyInAnyOrder("c:2", "c:7", "c:10")
        assertThat(election.currentSpeakerIdx).isEqualTo(0)
    }

    @Test
    fun `startSpeech - a RANDOM room really shuffles - not always seat order`() {
        val ids = (1..8).map { "c:$it" }
        val players = listOf(player(hostId, 0)) + ids.mapIndexed { i, id -> player(id, i + 1) }
        whenever(sheriffCandidateRepository.findByElectionId(electionId)).thenReturn(
            ids.map { SheriffCandidate(electionId = electionId, userId = it, status = CandidateStatus.RUNNING) }
        )
        val orders = (1..20).map {
            val election = election(subPhase = ElectionSubPhase.SIGNUP)
            sheriffService.handle(
                GameActionRequest(gameId, hostId, ActionType.SHERIFF_START_SPEECH),
                context(election = election, players = players, speechOrder = SheriffSpeechOrder.RANDOM),
            )
            election.speakingOrder
        }
        // 20 shuffles of 8 all landing in seat order has odds of (1/40320)^20.
        assertThat(orders.toSet().size).isGreaterThan(1)
    }

    @Test
    fun `setSpeechOrder - refused in a RANDOM room`() {
        val election = undecided()
        val result = sheriffService.handle(
            GameActionRequest(gameId, hostId, ActionType.SHERIFF_SET_SPEECH_ORDER, "c:5", mapOf("direction" to "CLOCKWISE")),
            context(election = election, players = orderPlayers, speechOrder = SheriffSpeechOrder.RANDOM),
        )
        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat(election.currentSpeakerIdx).isEqualTo(SheriffService.NO_SPEAKER)
    }

    // ── Group 2b: setSpeechOrder() — host draws the first speaker + direction ──

    private val orderPlayers = listOf(player(hostId, 0), player("c:2", 2), player("c:5", 5), player("c:7", 7), player("c:10", 10))

    private fun undecided(running: List<String> = listOf("c:2", "c:5", "c:7", "c:10"), quit: List<String> = emptyList()): SheriffElection {
        whenever(sheriffCandidateRepository.findByElectionId(electionId)).thenReturn(
            running.map { SheriffCandidate(electionId = electionId, userId = it, status = CandidateStatus.RUNNING) } +
                quit.map { SheriffCandidate(electionId = electionId, userId = it, status = CandidateStatus.QUIT) }
        )
        whenever(sheriffElectionRepository.save(any<SheriffElection>())).thenAnswer { it.arguments[0] }
        return election(
            subPhase = ElectionSubPhase.SPEECH,
            speakingOrder = "c:2,c:5,c:7,c:10",
            currentSpeakerIdx = SheriffService.NO_SPEAKER,
        )
    }

    private fun setOrder(election: SheriffElection, start: String, direction: String?, actor: String = hostId) =
        sheriffService.handle(
            GameActionRequest(gameId, actor, ActionType.SHERIFF_SET_SPEECH_ORDER, start,
                if (direction == null) emptyMap() else mapOf("direction" to direction)),
            context(election = election, players = orderPlayers),
        )

    @Test
    fun `setSpeechOrder - clockwise starts at the drawn seat and wraps round rising seats`() {
        val election = undecided()

        assertThat(setOrder(election, "c:7", "CLOCKWISE")).isInstanceOf(GameActionResult.Success::class.java)

        assertThat(election.speakingOrder).isEqualTo("c:7,c:10,c:2,c:5")
        assertThat(election.currentSpeakerIdx).isEqualTo(0)
        val event = argumentCaptor<DomainEvent>().also { verify(stompPublisher).broadcastGame(eq(gameId), it.capture()) }
            .firstValue as DomainEvent.PhaseChanged
        assertThat(event.subPhase).isEqualTo(ElectionSubPhase.SPEECH.name)
    }

    @Test
    fun `setSpeechOrder - counter-clockwise goes down the seats and wraps round`() {
        val election = undecided()

        setOrder(election, "c:7", "COUNTER_CLOCKWISE")

        assertThat(election.speakingOrder).isEqualTo("c:7,c:5,c:2,c:10")
        assertThat(election.currentSpeakerIdx).isEqualTo(0)
    }

    @Test
    fun `setSpeechOrder - a candidate who quit meanwhile keeps a slot so the advance skips them`() {
        val election = undecided(running = listOf("c:2", "c:7", "c:10"), quit = listOf("c:5"))

        setOrder(election, "c:2", "CLOCKWISE")

        assertThat(election.speakingOrder).isEqualTo("c:2,c:5,c:7,c:10")
    }

    @Test
    fun `setSpeechOrder - rejected when the drawn player has quit`() {
        val election = undecided(running = listOf("c:2", "c:5", "c:10"), quit = listOf("c:7"))

        val result = setOrder(election, "c:7", "CLOCKWISE")

        assertThat((result as GameActionResult.Rejected).reason).contains("no longer running")
        assertThat(election.currentSpeakerIdx).isEqualTo(SheriffService.NO_SPEAKER)
    }

    @Test
    fun `setSpeechOrder - rejected for a non-host, a bad direction, and once speeches started`() {
        assertThat((setOrder(undecided(), "c:7", "CLOCKWISE", actor = "c:2") as GameActionResult.Rejected).reason)
            .contains("host")
        assertThat((setOrder(undecided(), "c:7", "ASC") as GameActionResult.Rejected).reason).contains("direction")
        assertThat((setOrder(undecided(), "c:7", null) as GameActionResult.Rejected).reason).contains("direction")
        val started = undecided().also { it.currentSpeakerIdx = 0 }
        assertThat((setOrder(started, "c:7", "CLOCKWISE") as GameActionResult.Rejected).reason).contains("before the first speech")
        assertThat(started.speakingOrder).isEqualTo("c:2,c:5,c:7,c:10")
    }

    @Test
    fun `quitCampaign - before the order is set, the last candidate left is elected at once`() {
        lateinit var ctx: GameContext
        val election = election(subPhase = ElectionSubPhase.SPEECH, speakingOrder = "c:2,c:5", currentSpeakerIdx = SheriffService.NO_SPEAKER)
        whenever(sheriffCandidateRepository.findByElectionId(electionId))
            .thenReturn(listOf("c:2", "c:5").map { SheriffCandidate(electionId = electionId, userId = it, status = CandidateStatus.RUNNING) })
            .thenReturn(listOf(
                SheriffCandidate(electionId = electionId, userId = "c:2", status = CandidateStatus.QUIT),
                SheriffCandidate(electionId = electionId, userId = "c:5", status = CandidateStatus.RUNNING),
            ))
        whenever(sheriffCandidateRepository.save(any<SheriffCandidate>())).thenAnswer { it.arguments[0] }
        whenever(sheriffElectionRepository.save(any<SheriffElection>())).thenAnswer { it.arguments[0] }

        val result = sheriffService.handle(
            GameActionRequest(gameId, "c:2", ActionType.SHERIFF_QUIT_CAMPAIGN),
            context(election = election, players = orderPlayers).also { ctx = it },
        )

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        assertSoleElected(election, ctx, "c:5")
    }

    /** RESULT after a lone election from sign-up: no speaking order, c:5 elected, c:7 never ran. */
    private fun soleResultContext(): GameContext {
        val election = election(subPhase = ElectionSubPhase.RESULT).also { it.electedSheriffUserId = "c:5" }
        whenever(sheriffCandidateRepository.findByElectionId(electionId)).thenReturn(listOf(
            SheriffCandidate(electionId = electionId, userId = "c:5", status = CandidateStatus.RUNNING),
            SheriffCandidate(electionId = electionId, userId = "c:7", status = CandidateStatus.QUIT),
        ))
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        return context(election = election, players = listOf(player(hostId, 0), player("c:5", 5), player("c:7", 7)))
    }

    @Test
    fun `onPlayerDeclaredOut - in SPEECH, declaring out the last rival elects the one left`() {
        val election = election(subPhase = ElectionSubPhase.SPEECH, speakingOrder = "c:2,c:5", currentSpeakerIdx = 0)
        // One list instance: the service flips c:2 to QUIT on this entity, later reads see it.
        val candidates = listOf("c:2", "c:5").map { SheriffCandidate(electionId = electionId, userId = it, status = CandidateStatus.RUNNING) }
        whenever(sheriffCandidateRepository.findByElectionId(electionId)).thenReturn(candidates)
        whenever(sheriffCandidateRepository.save(any<SheriffCandidate>())).thenAnswer { it.arguments[0] }
        whenever(sheriffElectionRepository.save(any<SheriffElection>())).thenAnswer { it.arguments[0] }
        val ctx = context(election = election, players = orderPlayers)

        sheriffService.onPlayerDeclaredOut(ctx, "c:2")

        assertSoleElected(election, ctx, "c:5")
        verify(hostTimerService).cancel(gameId)
    }

    @Test
    fun `onPlayerDeclaredOut - on a lone-elected RESULT, an unrelated player leaving keeps the RESULT screen`() {
        val ctx = soleResultContext()

        sheriffService.onPlayerDeclaredOut(ctx, "c:7")

        assertThat(ctx.game.phase).isEqualTo(GamePhase.SHERIFF_ELECTION)
        assertThat(ctx.election!!.subPhase).isEqualTo(ElectionSubPhase.RESULT)
        verify(stompPublisher, never()).broadcastGame(eq(gameId), any())
    }

    @Test
    fun `onPlayerDeclaredOut - on a lone-elected RESULT, the elected player leaving ends the campaign as before`() {
        val ctx = soleResultContext()

        sheriffService.onPlayerDeclaredOut(ctx, "c:5")

        assertThat(ctx.game.phase).isEqualTo(GamePhase.DAY_DISCUSSION)
        assertThat(ctx.game.subPhase).isEqualTo(DaySubPhase.RESULT_HIDDEN.name)
    }

    @Test
    fun `quitCampaign - mid-speech, the rest quitting elects the one left and stops the speech timer`() {
        val election = election(subPhase = ElectionSubPhase.SPEECH, speakingOrder = "c:2,c:5,c:7", currentSpeakerIdx = 0)
        whenever(sheriffCandidateRepository.findByElectionId(electionId)).thenReturn(listOf(
            SheriffCandidate(electionId = electionId, userId = "c:2", status = CandidateStatus.RUNNING),
            SheriffCandidate(electionId = electionId, userId = "c:5", status = CandidateStatus.QUIT),
            SheriffCandidate(electionId = electionId, userId = "c:7", status = CandidateStatus.RUNNING),
        ))
        whenever(sheriffCandidateRepository.save(any<SheriffCandidate>())).thenAnswer { inv ->
            (inv.arguments[0] as SheriffCandidate).also { saved ->
                whenever(sheriffCandidateRepository.findByElectionId(electionId)).thenReturn(listOf(
                    saved,
                    SheriffCandidate(electionId = electionId, userId = "c:5", status = CandidateStatus.QUIT),
                    SheriffCandidate(electionId = electionId, userId = "c:7", status = CandidateStatus.RUNNING),
                ))
            }
        }
        whenever(sheriffElectionRepository.save(any<SheriffElection>())).thenAnswer { it.arguments[0] }
        val ctx = context(election = election, players = orderPlayers + player("c:7", 7))

        val result = sheriffService.handle(GameActionRequest(gameId, "c:2", ActionType.SHERIFF_QUIT_CAMPAIGN), ctx)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        assertSoleElected(election, ctx, "c:7")
        verify(hostTimerService).cancel(gameId)
    }

    @Test
    fun `advanceToNextSpeaker - advances to next RUNNING candidate, skipping QUIT`() {
        // Speaking order: guest (idx 0), quit:001 (idx 1, QUIT), other:001 (idx 2, RUNNING)
        val quitId = "quit:001"
        val nextId = "other:001"
        val speakingOrder = "$guestId,$quitId,$nextId"
        val election = election(
            subPhase = ElectionSubPhase.SPEECH,
            speakingOrder = speakingOrder,
            currentSpeakerIdx = 0, // currently on guestId
        )
        val ctx = context(election = election)

        val candidates = listOf(
            SheriffCandidate(electionId = electionId, userId = guestId, status = CandidateStatus.RUNNING),
            SheriffCandidate(electionId = electionId, userId = quitId, status = CandidateStatus.QUIT),
            SheriffCandidate(electionId = electionId, userId = nextId, status = CandidateStatus.RUNNING),
        )
        whenever(sheriffCandidateRepository.findByElectionId(electionId)).thenReturn(candidates)
        whenever(sheriffElectionRepository.save(any<SheriffElection>())).thenAnswer { it.arguments[0] }

        sheriffService.advanceToNextSpeaker(ctx, election)

        assertThat(election.currentSpeakerIdx).isEqualTo(2) // skipped idx 1 (QUIT)
        assertThat(election.subPhase).isEqualTo(ElectionSubPhase.SPEECH)
    }

    @Test
    fun `advanceToNextSpeaker - transitions to VOTING when all candidates have spoken`() {
        val speakingOrder = guestId
        val election = election(
            subPhase = ElectionSubPhase.SPEECH,
            speakingOrder = speakingOrder,
            currentSpeakerIdx = 0, // currently on guestId (last one)
        )
        val ctx = context(election = election)

        val candidates = listOf(
            SheriffCandidate(electionId = electionId, userId = guestId, status = CandidateStatus.RUNNING),
        )
        whenever(sheriffCandidateRepository.findByElectionId(electionId)).thenReturn(candidates)
        whenever(sheriffElectionRepository.save(any<SheriffElection>())).thenAnswer { it.arguments[0] }

        sheriffService.advanceToNextSpeaker(ctx, election)

        assertThat(election.subPhase).isEqualTo(ElectionSubPhase.VOTING)
    }

    @Test
    fun `advanceToNextSpeaker - transitions to VOTING when remaining candidates are all QUIT`() {
        val quitId = "quit:001"
        val speakingOrder = "$guestId,$quitId"
        val election = election(
            subPhase = ElectionSubPhase.SPEECH,
            speakingOrder = speakingOrder,
            currentSpeakerIdx = 0,
        )
        val ctx = context(election = election)

        val candidates = listOf(
            SheriffCandidate(electionId = electionId, userId = guestId, status = CandidateStatus.RUNNING),
            SheriffCandidate(electionId = electionId, userId = quitId, status = CandidateStatus.QUIT),
        )
        whenever(sheriffCandidateRepository.findByElectionId(electionId)).thenReturn(candidates)
        whenever(sheriffElectionRepository.save(any<SheriffElection>())).thenAnswer { it.arguments[0] }

        sheriffService.advanceToNextSpeaker(ctx, election)

        assertThat(election.subPhase).isEqualTo(ElectionSubPhase.VOTING)
    }

    // ── Group 3: quitCampaign() auto-night ────────────────────────────────────

    /** Three candidates in SPEECH, [speakerIdx] speaking; [quitter] sends SHERIFF_QUIT_CAMPAIGN. */
    private fun quitMidSpeech(speakerIdx: Int, quitter: String): SheriffElection {
        val ids = listOf(guestId, "other:001", "other:002")
        val election = election(subPhase = ElectionSubPhase.SPEECH, speakingOrder = ids.joinToString(","))
        election.currentSpeakerIdx = speakerIdx
        val candidates = ids.map { SheriffCandidate(electionId = electionId, userId = it, status = CandidateStatus.RUNNING) }
        whenever(sheriffCandidateRepository.findByElectionId(electionId)).thenReturn(candidates)
        whenever(sheriffCandidateRepository.save(any<SheriffCandidate>())).thenAnswer { it.arguments[0] }
        val result = sheriffService.handle(
            GameActionRequest(gameId, quitter, ActionType.SHERIFF_QUIT_CAMPAIGN),
            context(election = election, players = ids.mapIndexed { i, id -> player(id, i + 1) } + player(hostId, 9)),
        )
        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        return election
    }

    @Test
    fun `quitCampaign - the current speaker quitting passes the turn on and stops the countdown`() {
        val election = quitMidSpeech(speakerIdx = 0, quitter = guestId)
        assertThat(election.currentSpeakerIdx).isEqualTo(1)
        assertThat(election.subPhase).isEqualTo(ElectionSubPhase.SPEECH)
        verify(hostTimerService).cancel(gameId)
    }

    @Test
    fun `quitCampaign - a candidate who is not speaking quits, the speaker keeps the turn and the countdown`() {
        val election = quitMidSpeech(speakerIdx = 0, quitter = "other:002")
        assertThat(election.currentSpeakerIdx).isEqualTo(0)
        verify(hostTimerService, never()).cancel(any())
    }

    @Test
    fun `quitCampaign - broadcasts SPEECH update when two or more running candidates remain`() {
        val otherCandidateId = "other:001"
        val thirdCandidateId = "other:002"
        val speakingOrder = "$guestId,$otherCandidateId,$thirdCandidateId"
        val election = election(subPhase = ElectionSubPhase.SPEECH, speakingOrder = speakingOrder)
        val ctx = context(election = election)

        val guestCandidate = SheriffCandidate(electionId = electionId, userId = guestId, status = CandidateStatus.RUNNING)
        val otherCandidate = SheriffCandidate(electionId = electionId, userId = otherCandidateId, status = CandidateStatus.RUNNING)
        val thirdCandidate = SheriffCandidate(electionId = electionId, userId = thirdCandidateId, status = CandidateStatus.RUNNING)

        // First call returns the candidate list; later calls (after save) return the updated list
        whenever(sheriffCandidateRepository.findByElectionId(electionId))
            .thenReturn(listOf(guestCandidate, otherCandidate, thirdCandidate))
            .thenReturn(listOf(
                SheriffCandidate(electionId = electionId, userId = guestId, status = CandidateStatus.QUIT),
                otherCandidate,
                thirdCandidate,
            ))
        whenever(sheriffCandidateRepository.save(any<SheriffCandidate>())).thenAnswer { it.arguments[0] }

        val req = GameActionRequest(gameId, guestId, ActionType.SHERIFF_QUIT_CAMPAIGN)
        val result = sheriffService.handle(req, ctx)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)

        val eventCaptor = argumentCaptor<DomainEvent>()
        verify(stompPublisher).broadcastGame(eq(gameId), eventCaptor.capture())
        val event = eventCaptor.firstValue as DomainEvent.PhaseChanged
        assertThat(event.subPhase).isEqualTo(ElectionSubPhase.SPEECH.name)

    }

    @Test
    fun `quitCampaign - auto-advances to DAY_DISCUSSION when last running candidate quits`() {
        // Updated: old behavior was SHERIFF_ELECTION/RESULT (a dead-end — nothing
        // for the host to dismiss on the RESULT screen when there's no winner).
        // Fixed behavior mirrors startSpeech's empty-candidates branch: advance
        // directly to DAY_DISCUSSION/RESULT_HIDDEN. See quitCampaign_lastCandidateInSpeech
        // test for the canonical regression test covering game 18 / room 22.
        val speakingOrder = guestId
        val election = election(subPhase = ElectionSubPhase.SPEECH, speakingOrder = speakingOrder)
        val ctx = context(election = election)

        val guestCandidate = SheriffCandidate(electionId = electionId, userId = guestId, status = CandidateStatus.RUNNING)

        whenever(sheriffCandidateRepository.findByElectionId(electionId))
            .thenReturn(listOf(guestCandidate))
            .thenReturn(listOf(
                SheriffCandidate(electionId = electionId, userId = guestId, status = CandidateStatus.QUIT),
            ))
        whenever(sheriffCandidateRepository.save(any<SheriffCandidate>())).thenAnswer { it.arguments[0] }
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }

        val req = GameActionRequest(gameId, guestId, ActionType.SHERIFF_QUIT_CAMPAIGN)
        val result = sheriffService.handle(req, ctx)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        assertThat(ctx.game.phase).isEqualTo(GamePhase.DAY_DISCUSSION)
        assertThat(ctx.game.subPhase).isEqualTo(DaySubPhase.RESULT_HIDDEN.name)

        val captor = argumentCaptor<DomainEvent>()
        verify(stompPublisher).broadcastGame(eq(gameId), captor.capture())
        assertThat((captor.firstValue as DomainEvent.PhaseChanged).subPhase).isEqualTo(DaySubPhase.RESULT_HIDDEN.name)
    }

    @Test
    fun quitCampaign_lastCandidateInSpeech_advancesToDayDiscussionRESULT_HIDDEN() {
        // Regression: game 18 / room 22 (2026-05-09) got stuck 14+ hours in
        // SHERIFF_ELECTION/RESULT because all 8 candidates quit during SPEECH.
        // The quitCampaign path landed on ELECTION/RESULT (waiting for host to
        // click 显示结果), but the host screen showed an empty winner card and
        // empty tally — a dead-end with nothing to dismiss.
        //
        // Fix: mirror startSpeech's empty-candidates branch — when the last
        // running candidate quits during SPEECH, auto-advance directly to
        // DAY_DISCUSSION/RESULT_HIDDEN (same as SHERIFF_END_RESULT would do).
        val speakingOrder = guestId
        val election = election(subPhase = ElectionSubPhase.SPEECH, speakingOrder = speakingOrder)
        val ctx = context(election = election)

        val guestCandidate = SheriffCandidate(electionId = electionId, userId = guestId, status = CandidateStatus.RUNNING)

        whenever(sheriffCandidateRepository.findByElectionId(electionId))
            .thenReturn(listOf(guestCandidate))
            .thenReturn(listOf(
                SheriffCandidate(electionId = electionId, userId = guestId, status = CandidateStatus.QUIT),
            ))
        whenever(sheriffCandidateRepository.save(any<SheriffCandidate>())).thenAnswer { it.arguments[0] }
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }

        val req = GameActionRequest(gameId, guestId, ActionType.SHERIFF_QUIT_CAMPAIGN)
        val result = sheriffService.handle(req, ctx)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        // Game phase must advance — NOT stay in SHERIFF_ELECTION/RESULT
        assertThat(ctx.game.phase).isEqualTo(GamePhase.DAY_DISCUSSION)
        assertThat(ctx.game.subPhase).isEqualTo(DaySubPhase.RESULT_HIDDEN.name)

        val captor = argumentCaptor<DomainEvent>()
        verify(stompPublisher).broadcastGame(eq(gameId), captor.capture())
        val phaseChanged = captor.firstValue as DomainEvent.PhaseChanged
        assertThat(phaseChanged.phase).isEqualTo(GamePhase.DAY_DISCUSSION)
        assertThat(phaseChanged.subPhase).isEqualTo(DaySubPhase.RESULT_HIDDEN.name)
    }

    // ── Group 4: revealResult() empty votes / all-abstain ────────────────────────

    @Test
    fun `revealResult - all abstain in round 1 opens the re-vote at once for every running candidate`() {
        val candA = "cand:001"
        val candB = "cand:002"
        val electionObj = election(subPhase = ElectionSubPhase.VOTING)
        val ctx = context(election = electionObj)
        // All voters abstained (targetUserId = null)
        val votes = listOf(
            Vote(gameId = gameId, voteContext = VoteContext.SHERIFF_ELECTION, dayNumber = 1,
                voterUserId = guestId, targetUserId = null),
            Vote(gameId = gameId, voteContext = VoteContext.SHERIFF_ELECTION, dayNumber = 1,
                voterUserId = hostId, targetUserId = null),
        )
        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumber(
            gameId, VoteContext.SHERIFF_ELECTION, 1
        )).thenReturn(votes)
        // Running candidates exist
        val runningA = SheriffCandidate(electionId = electionId, userId = candA, status = CandidateStatus.RUNNING)
        val runningB = SheriffCandidate(electionId = electionId, userId = candB, status = CandidateStatus.RUNNING)
        whenever(sheriffCandidateRepository.findByElectionId(electionId)).thenReturn(listOf(runningA, runningB))
        whenever(sheriffElectionRepository.save(any<SheriffElection>())).thenAnswer { it.arguments[0] }

        val req = GameActionRequest(gameId, hostId, ActionType.SHERIFF_REVEAL_RESULT)
        val result = sheriffService.handle(req, ctx)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        assertThat(electionObj.subPhase).isEqualTo(ElectionSubPhase.VOTING)
        assertThat(electionObj.pkCandidateUserIds).isEqualTo("$candA,$candB")
        verify(voteRepository).deleteAll(votes)
        verify(actionLogService).recordSheriffResult(gameId, 1, null, votes, emptyMap(), true)

        val captor = argumentCaptor<DomainEvent>()
        verify(stompPublisher).broadcastGame(eq(gameId), captor.capture())
        assertThat((captor.firstValue as DomainEvent.PhaseChanged).subPhase).isEqualTo(ElectionSubPhase.VOTING.name)
    }

    @Test
    fun `revealResult - no votes and no running candidates transitions to RESULT with auto-advance`() {
        val electionObj = election(subPhase = ElectionSubPhase.VOTING, speakingOrder = "cand:001")
        val ctx = context(election = electionObj)
        // No votes cast at all
        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumber(
            gameId, VoteContext.SHERIFF_ELECTION, 1
        )).thenReturn(emptyList())
        // No running candidates (all quit)
        val quitCandidate = SheriffCandidate(electionId = electionId, userId = "cand:001", status = CandidateStatus.QUIT)
        whenever(sheriffCandidateRepository.findByElectionId(electionId)).thenReturn(listOf(quitCandidate))
        whenever(sheriffElectionRepository.save(any<SheriffElection>())).thenAnswer { it.arguments[0] }

        val req = GameActionRequest(gameId, hostId, ActionType.SHERIFF_REVEAL_RESULT)
        val result = sheriffService.handle(req, ctx)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        assertThat(electionObj.subPhase).isEqualTo(ElectionSubPhase.RESULT)

        val captor = argumentCaptor<DomainEvent>()
        verify(stompPublisher).broadcastGame(eq(gameId), captor.capture())
        assertThat((captor.firstValue as DomainEvent.PhaseChanged).subPhase).isEqualTo(ElectionSubPhase.RESULT.name)
        // Should NOT call startNightPhase directly — auto-advance is scheduled asynchronously
    }

    @Test
    fun `revealResult - no votes in the re-vote transitions to TIED`() {
        val candA = "cand:001"
        val electionObj = election(subPhase = ElectionSubPhase.VOTING, speakingOrder = candA, pkCandidateUserIds = candA)
        val ctx = context(election = electionObj)
        // No votes cast
        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumber(
            gameId, VoteContext.SHERIFF_ELECTION, 1
        )).thenReturn(emptyList())
        // Running candidates exist
        val runningA = SheriffCandidate(electionId = electionId, userId = candA, status = CandidateStatus.RUNNING)
        whenever(sheriffCandidateRepository.findByElectionId(electionId)).thenReturn(listOf(runningA))
        whenever(sheriffElectionRepository.save(any<SheriffElection>())).thenAnswer { it.arguments[0] }

        val req = GameActionRequest(gameId, hostId, ActionType.SHERIFF_REVEAL_RESULT)
        val result = sheriffService.handle(req, ctx)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        assertThat(electionObj.subPhase).isEqualTo(ElectionSubPhase.TIED)

        val captor = argumentCaptor<DomainEvent>()
        verify(stompPublisher).broadcastGame(eq(gameId), captor.capture())
        assertThat((captor.firstValue as DomainEvent.PhaseChanged).subPhase).isEqualTo(ElectionSubPhase.TIED.name)
    }

    // ── Group 5: vote() — self-vote and other vote validations ────────────────

    @Test
    fun `vote - rejected when player votes for themselves`() {
        // Voters cannot vote for themselves. hostId (not a candidate) votes for hostId.
        // Self-vote guard fires before the "target not running" guard.
        val election = election(subPhase = ElectionSubPhase.VOTING, speakingOrder = guestId)
        val ctx = context(election = election)
        val runningGuest = SheriffCandidate(electionId = electionId, userId = guestId, status = CandidateStatus.RUNNING)
        whenever(sheriffCandidateRepository.findByElectionId(electionId)).thenReturn(listOf(runningGuest))

        val req = GameActionRequest(gameId, hostId, ActionType.SHERIFF_VOTE, targetUserId = hostId)
        val result = sheriffService.handle(req, ctx)

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat((result as GameActionResult.Rejected).reason).contains("Cannot vote for yourself")
        verify(voteRepository, never()).save(any<Vote>())
    }

    @Test
    fun `vote - rejected when actor quit during speech (forfeited vote)`() {
        val election = election(subPhase = ElectionSubPhase.VOTING, speakingOrder = "$guestId,other:001")
        val ctx = context(election = election)
        val quitCandidate = SheriffCandidate(electionId = electionId, userId = guestId, status = CandidateStatus.QUIT)
        whenever(sheriffCandidateRepository.findByElectionId(electionId)).thenReturn(listOf(quitCandidate))

        val req = GameActionRequest(gameId, guestId, ActionType.SHERIFF_VOTE, targetUserId = "other:001")
        val result = sheriffService.handle(req, ctx)

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat((result as GameActionResult.Rejected).reason).contains("quit")
        verify(voteRepository, never()).save(any<Vote>())
    }

    @Test
    fun `vote - rejected when target is not a running candidate`() {
        val targetId = "other:001"
        val election = election(subPhase = ElectionSubPhase.VOTING, speakingOrder = targetId)
        val ctx = context(election = election)
        val quitTarget = SheriffCandidate(electionId = electionId, userId = targetId, status = CandidateStatus.QUIT)
        whenever(sheriffCandidateRepository.findByElectionId(electionId)).thenReturn(listOf(quitTarget))

        val req = GameActionRequest(gameId, guestId, ActionType.SHERIFF_VOTE, targetUserId = targetId)
        val result = sheriffService.handle(req, ctx)

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat((result as GameActionResult.Rejected).reason).contains("not a running candidate")
        verify(voteRepository, never()).save(any<Vote>())
    }

    @Test
    fun `vote - succeeds and broadcasts VOTING update`() {
        val targetId = "other:001"
        val election = election(subPhase = ElectionSubPhase.VOTING, speakingOrder = targetId)
        val ctx = context(election = election)
        val runningTarget = SheriffCandidate(electionId = electionId, userId = targetId, status = CandidateStatus.RUNNING)
        whenever(sheriffCandidateRepository.findByElectionId(electionId)).thenReturn(listOf(runningTarget))
        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumberAndVoterUserId(
            gameId, VoteContext.SHERIFF_ELECTION, 1, guestId
        )).thenReturn(Optional.empty())
        whenever(voteRepository.save(any<Vote>())).thenAnswer { it.arguments[0] }

        val req = GameActionRequest(gameId, guestId, ActionType.SHERIFF_VOTE, targetUserId = targetId)
        val result = sheriffService.handle(req, ctx)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        val captor = argumentCaptor<DomainEvent>()
        verify(stompPublisher).broadcastGame(eq(gameId), captor.capture())
        assertThat((captor.firstValue as DomainEvent.PhaseChanged).subPhase).isEqualTo(ElectionSubPhase.VOTING.name)
    }

    @Test
    fun `vote - a user who is not in the game is rejected`() {
        val targetId = "other:001"
        val election = election(subPhase = ElectionSubPhase.VOTING, speakingOrder = targetId)
        val ctx = context(election = election)
        val runningTarget = SheriffCandidate(electionId = electionId, userId = targetId, status = CandidateStatus.RUNNING)
        // Stubs that would let the vote through, so the rejection cannot pass by accident.
        org.mockito.Mockito.lenient().`when`(sheriffCandidateRepository.findByElectionId(electionId)).thenReturn(listOf(runningTarget))
        org.mockito.Mockito.lenient().`when`(voteRepository.save(any<Vote>())).thenAnswer { it.arguments[0] }

        val req = GameActionRequest(gameId, "outsider:001", ActionType.SHERIFF_VOTE, targetUserId = targetId)
        val result = sheriffService.handle(req, ctx)

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        verify(voteRepository, never()).save(any<Vote>())
    }

    // ── Group 6: buildState() — allVoted and voteProgress ────────────────────

    // Shared setup helper to reduce boilerplate across buildState tests.
    private fun setupBuildState(
        electionObj: SheriffElection,
        candidates: List<SheriffCandidate>,
        allVotes: List<Vote>,
        myPlayer: GamePlayer,
    ) {
        whenever(sheriffElectionRepository.findByGameId(gameId)).thenReturn(Optional.of(electionObj))
        whenever(sheriffCandidateRepository.findByElectionId(electionId)).thenReturn(candidates)
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())
        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumber(
            gameId, VoteContext.SHERIFF_ELECTION, 1
        )).thenReturn(allVotes)
        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumberAndVoterUserId(
            gameId, VoteContext.SHERIFF_ELECTION, 1, myPlayer.userId
        )).thenReturn(Optional.empty())
    }

    @Test
    fun `buildState - allVoted false when submitted votes are fewer than eligible voters`() {
        // 4 alive players: hostId (no record), guestId (no record), candId (RUNNING), thirdId (no record).
        // RUNNING candidate (candId) cannot vote → eligible voters = 4 - 1 = 3.
        // Submitted = 1 (guestId voted for candId). allVoted = false (1 < 3).
        // voteProgress.voted = 1 submitted + 1 running (auto-counted) = 2.
        val myPlayer = player(guestId, 1)
        val candId = "cand:001"
        val thirdId = "other:002"
        val electionObj = election(subPhase = ElectionSubPhase.VOTING, speakingOrder = candId)
        val runningCandidate = SheriffCandidate(electionId = electionId, userId = candId, status = CandidateStatus.RUNNING)
        val submittedVotes = listOf(
            Vote(gameId = gameId, voteContext = VoteContext.SHERIFF_ELECTION, dayNumber = 1,
                voterUserId = guestId, targetUserId = candId),
        )
        setupBuildState(electionObj, listOf(runningCandidate), submittedVotes, myPlayer)

        val players = listOf(player(hostId, 0), myPlayer, player(candId, 2), player(thirdId, 3))
        val state = sheriffService.buildState(gameId, game(), myPlayer, players)

        assertThat(state["allVoted"]).isEqualTo(false)
        @Suppress("UNCHECKED_CAST")
        val vp = state["voteProgress"] as Map<String, Int>
        assertThat(vp["voted"]).isEqualTo(2)   // 1 submitted + 1 running candidate auto-counted
        assertThat(vp["total"]).isEqualTo(4)   // 4 alive players
    }

    @Test
    fun `buildState - allVoted true when all eligible voters have submitted a vote`() {
        val myPlayer = player(guestId, 1)
        val electionObj = election(subPhase = ElectionSubPhase.VOTING, speakingOrder = "cand:001")
        val runningCandidate = SheriffCandidate(electionId = electionId, userId = "cand:001", status = CandidateStatus.RUNNING)
        val submittedVotes = listOf(
            Vote(gameId = gameId, voteContext = VoteContext.SHERIFF_ELECTION, dayNumber = 1,
                voterUserId = hostId, targetUserId = "cand:001"),
            Vote(gameId = gameId, voteContext = VoteContext.SHERIFF_ELECTION, dayNumber = 1,
                voterUserId = guestId, targetUserId = "cand:001"),
        )
        setupBuildState(electionObj, listOf(runningCandidate), submittedVotes, myPlayer)

        val players = listOf(player(hostId, 0), myPlayer)  // 2 players, 2 votes
        val state = sheriffService.buildState(gameId, game(), myPlayer, players)

        assertThat(state["allVoted"]).isEqualTo(true)
    }

    @Test
    fun `buildState - allVoted true when eligibleVoterCount is zero (all players are speech quitters)`() {
        // Bug: `submittedVoteCount >= eligibleVoterCount` is always false when eligibleVoterCount == 0
        // because 0 >= 0 is true but the logic was written as `eligibleVoterCount > 0 && ...`.
        // This caused the game to get stuck permanently when every candidate quit during speech.
        // Fix: allVoted = (eligibleVoterCount == 0) || (submittedVoteCount >= eligibleVoterCount)
        val myPlayer = player(guestId, 1)
        // Both players are in the speaking order and both QUIT → 0 eligible voters
        val electionObj = election(subPhase = ElectionSubPhase.VOTING, speakingOrder = "$hostId,$guestId")
        val hostQuit = SheriffCandidate(electionId = electionId, userId = hostId, status = CandidateStatus.QUIT)
        val guestQuit = SheriffCandidate(electionId = electionId, userId = guestId, status = CandidateStatus.QUIT)
        setupBuildState(electionObj, listOf(hostQuit, guestQuit), emptyList(), myPlayer)

        val players = listOf(player(hostId, 0), myPlayer)
        val state = sheriffService.buildState(gameId, game(), myPlayer, players)

        assertThat(state["allVoted"]).isEqualTo(true)
        @Suppress("UNCHECKED_CAST")
        val vp = state["voteProgress"] as Map<String, Int>
        assertThat(vp["voted"]).isEqualTo(2)   // 0 submitted + 2 speech quitters
        assertThat(vp["total"]).isEqualTo(2)
    }

    @Test
    fun `buildState - speech quitters are counted as already voted in voteProgress`() {
        // Bug: voteProgress.voted only counted actual DB submissions, not speech quitters.
        // Displayed count was lower than expected (e.g., "0/8" instead of "1/8" with 1 quitter).
        // Fix: voteProgress.voted = submittedVoteCount + speechQuitters.size
        val myPlayer = player(guestId, 1)
        val quitterId = "quitter:001"
        val electionObj = election(subPhase = ElectionSubPhase.VOTING,
            speakingOrder = "cand:001,$quitterId")
        val runningCandidate = SheriffCandidate(electionId = electionId, userId = "cand:001", status = CandidateStatus.RUNNING)
        val quitterCandidate = SheriffCandidate(electionId = electionId, userId = quitterId, status = CandidateStatus.QUIT)
        val submittedVotes = listOf(
            Vote(gameId = gameId, voteContext = VoteContext.SHERIFF_ELECTION, dayNumber = 1,
                voterUserId = guestId, targetUserId = "cand:001"),
        )
        setupBuildState(electionObj, listOf(runningCandidate, quitterCandidate), submittedVotes, myPlayer)

        val players = listOf(player(hostId, 0), myPlayer, player(quitterId, 2))
        val state = sheriffService.buildState(gameId, game(), myPlayer, players)

        @Suppress("UNCHECKED_CAST")
        val vp = state["voteProgress"] as Map<String, Int>
        assertThat(vp["voted"]).isEqualTo(2)   // 1 submitted + 1 quitter auto-counted
        assertThat(vp["total"]).isEqualTo(3)
    }

    // ── Group 6b: buildState() — vote status for all (who voted, who may vote) ──

    private val candA = "cand:A"
    private val candB = "cand:B"
    private val quitter = "quit:001"
    private val deadId = "dead:001"
    private val voterId = "voter:001"

    private fun sheriffVote(voter: String, target: String?) =
        Vote(gameId = gameId, voteContext = VoteContext.SHERIFF_ELECTION, dayNumber = 1, voterUserId = voter, targetUserId = target)

    /** Two running candidates, one speech-quitter, one dead player, three voters (host, guest, voter). */
    private fun statusState(sub: ElectionSubPhase, votes: List<Vote>, viewer: GamePlayer): Map<String, Any?> {
        val candidates = listOf(
            SheriffCandidate(electionId = electionId, userId = candA, status = CandidateStatus.RUNNING),
            SheriffCandidate(electionId = electionId, userId = candB, status = CandidateStatus.RUNNING),
            SheriffCandidate(electionId = electionId, userId = quitter, status = CandidateStatus.QUIT),
        )
        setupBuildState(election(subPhase = sub, speakingOrder = "$candA,$candB,$quitter"), candidates, votes, viewer)
        val players = listOf(
            player(hostId, 0), player(guestId, 1), player(candA, 2), player(candB, 3),
            player(quitter, 4), player(deadId, 5).also { it.alive = false }, player(voterId, 6),
        )
        return sheriffService.buildState(gameId, game(), viewer, players)
    }

    @Test
    fun `buildState VOTING - votedPlayerIds lists who voted or abstained, voterIds who may vote`() {
        val state = statusState(ElectionSubPhase.VOTING,
            listOf(sheriffVote(guestId, candA), sheriffVote(voterId, null)), player(candB, 3))

        @Suppress("UNCHECKED_CAST")
        assertThat(state["votedPlayerIds"] as List<String>).containsExactlyInAnyOrder(guestId, voterId)
        // Not the candidates, not the speech-quitter, not the dead.
        @Suppress("UNCHECKED_CAST")
        assertThat(state["voterIds"] as List<String>).containsExactlyInAnyOrder(hostId, guestId, voterId)
    }

    @Test
    fun `buildState - outside VOTING there is no vote status`() {
        for (sub in listOf(ElectionSubPhase.SIGNUP, ElectionSubPhase.SPEECH)) {
            val state = statusState(sub, emptyList(), player(hostId, 0))
            assertThat(state["votedPlayerIds"]).describedAs(sub.name).isNull()
            assertThat(state["voterIds"]).describedAs(sub.name).isNull()
        }
    }

    @Test
    fun `buildState VOTING - another player's state is the same whether a voter picked A, picked B or abstained`() {
        val states = listOf(candA, candB, null).map { target ->
            statusState(ElectionSubPhase.VOTING, listOf(sheriffVote(voterId, target)), player(hostId, 0))
        }

        @Suppress("UNCHECKED_CAST")
        assertThat(states[0]["votedPlayerIds"] as List<String>).containsExactly(voterId)
        assertThat(states[1]).isEqualTo(states[0])
        assertThat(states[2]).isEqualTo(states[0])
    }

    // ── Group 7: buildState() / buildResult() — QUIT candidates excluded ───────

    @Test
    fun `buildState - QUIT candidates are excluded from tally in RESULT sub-phase`() {
        // Bug: buildResult() iterated ALL candidates regardless of status,
        // so QUIT candidates appeared as vote columns with 0 votes in the result screen.
        // Fix: filter to status == RUNNING before building the tally array.
        val runningId = "cand:running"
        val quitId = "cand:quit"
        val myPlayer = player(guestId, 1)

        val electionObj = election(subPhase = ElectionSubPhase.RESULT,
            speakingOrder = "$runningId,$quitId")
        val running = SheriffCandidate(electionId = electionId, userId = runningId, status = CandidateStatus.RUNNING)
        val quit = SheriffCandidate(electionId = electionId, userId = quitId, status = CandidateStatus.QUIT)
        // One vote for running candidate; one stray vote that targeted the quit candidate
        val votes = listOf(
            Vote(gameId = gameId, voteContext = VoteContext.SHERIFF_ELECTION, dayNumber = 1,
                voterUserId = guestId, targetUserId = runningId),
            Vote(gameId = gameId, voteContext = VoteContext.SHERIFF_ELECTION, dayNumber = 1,
                voterUserId = hostId, targetUserId = quitId),
        )
        setupBuildState(electionObj, listOf(running, quit), votes, myPlayer)

        val game = game().also { it.sheriffUserId = runningId }
        val state = sheriffService.buildState(gameId, game, myPlayer, listOf(player(hostId, 0), myPlayer))

        @Suppress("UNCHECKED_CAST")
        val result = state["result"] as Map<String, Any?>
        @Suppress("UNCHECKED_CAST")
        val tally = result["tally"] as List<Map<String, Any?>>

        assertThat(tally.map { it["candidateId"] }).containsExactly(runningId)
        assertThat(tally.map { it["candidateId"] }).doesNotContain(quitId)
    }

    // ── Group 8: revealResult() — winner path and tie path ───────────────────

    @Test
    fun `revealResult - transitions to RESULT and broadcasts SheriffElected when single top candidate`() {
        val winnerId = "cand:winner"
        val electionObj = election(subPhase = ElectionSubPhase.VOTING)
        val ctx = context(election = electionObj)
        val votes = listOf(
            Vote(gameId = gameId, voteContext = VoteContext.SHERIFF_ELECTION, dayNumber = 1,
                voterUserId = guestId, targetUserId = winnerId),
            Vote(gameId = gameId, voteContext = VoteContext.SHERIFF_ELECTION, dayNumber = 1,
                voterUserId = hostId, targetUserId = winnerId),
        )
        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumber(
            gameId, VoteContext.SHERIFF_ELECTION, 1
        )).thenReturn(votes)
        whenever(sheriffElectionRepository.save(any<SheriffElection>())).thenAnswer { it.arguments[0] }
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, winnerId)).thenReturn(Optional.empty())

        val req = GameActionRequest(gameId, hostId, ActionType.SHERIFF_REVEAL_RESULT)
        val result = sheriffService.handle(req, ctx)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        assertThat(electionObj.subPhase).isEqualTo(ElectionSubPhase.RESULT)
        assertThat(electionObj.electedSheriffUserId).isEqualTo(winnerId)

        val captor = argumentCaptor<DomainEvent>()
        verify(stompPublisher, times(2)).broadcastGame(eq(gameId), captor.capture())
        assertThat(captor.allValues).anyMatch { it is DomainEvent.SheriffElected && it.sheriffUserId == winnerId }
        assertThat(captor.allValues).anyMatch { it is DomainEvent.PhaseChanged && it.subPhase == ElectionSubPhase.RESULT.name }
    }

    @Test
    fun `revealResult - a first tie opens the tie speeches for the tied candidates, nobody elected`() {
        val candA = "cand:001"
        val candB = "cand:002"
        val electionObj = election(subPhase = ElectionSubPhase.VOTING)
        val ctx = context(election = electionObj, players = listOf(player(hostId, 0), player(guestId, 1), player(candB, 2), player(candA, 3)))
        val votes = listOf(
            Vote(gameId = gameId, voteContext = VoteContext.SHERIFF_ELECTION, dayNumber = 1,
                voterUserId = guestId, targetUserId = candA),
            Vote(gameId = gameId, voteContext = VoteContext.SHERIFF_ELECTION, dayNumber = 1,
                voterUserId = hostId, targetUserId = candB),
        )
        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumber(
            gameId, VoteContext.SHERIFF_ELECTION, 1
        )).thenReturn(votes)
        whenever(sheriffElectionRepository.save(any<SheriffElection>())).thenAnswer { it.arguments[0] }

        val result = sheriffService.handle(GameActionRequest(gameId, hostId, ActionType.SHERIFF_REVEAL_RESULT), ctx)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        assertThat(electionObj.subPhase).isEqualTo(ElectionSubPhase.SPEECH)
        assertThat(electionObj.pkCandidateUserIds).isEqualTo("$candB,$candA") // seat order
        assertThat(electionObj.currentSpeakerIdx).isEqualTo(0)
        assertThat(electionObj.electedSheriffUserId).isNull()
        assertThat(ctx.game.sheriffUserId).isNull()
        verify(voteRepository).deleteAll(votes)
        val captor = argumentCaptor<DomainEvent>()
        verify(stompPublisher).broadcastGame(eq(gameId), captor.capture())
        assertThat((captor.firstValue as DomainEvent.PhaseChanged).subPhase).isEqualTo(ElectionSubPhase.SPEECH.name)
    }

    @Test
    fun `revealResult - a tie in the re-vote transitions to TIED`() {
        val candA = "cand:001"
        val candB = "cand:002"
        val electionObj = election(subPhase = ElectionSubPhase.VOTING, pkCandidateUserIds = "$candA,$candB")
        val ctx = context(election = electionObj)
        // Each candidate receives exactly 1 vote → tied
        val votes = listOf(
            Vote(gameId = gameId, voteContext = VoteContext.SHERIFF_ELECTION, dayNumber = 1,
                voterUserId = guestId, targetUserId = candA),
            Vote(gameId = gameId, voteContext = VoteContext.SHERIFF_ELECTION, dayNumber = 1,
                voterUserId = hostId, targetUserId = candB),
        )
        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumber(
            gameId, VoteContext.SHERIFF_ELECTION, 1
        )).thenReturn(votes)
        whenever(sheriffElectionRepository.save(any<SheriffElection>())).thenAnswer { it.arguments[0] }

        val req = GameActionRequest(gameId, hostId, ActionType.SHERIFF_REVEAL_RESULT)
        val result = sheriffService.handle(req, ctx)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        assertThat(electionObj.subPhase).isEqualTo(ElectionSubPhase.TIED)

        val captor = argumentCaptor<DomainEvent>()
        verify(stompPublisher).broadcastGame(eq(gameId), captor.capture())
        assertThat((captor.firstValue as DomainEvent.PhaseChanged).subPhase).isEqualTo(ElectionSubPhase.TIED.name)
    }

    // ── Group 9: appoint() action ─────────────────────────────────────────────

    @Test
    fun `appoint - rejected when actor is not host`() {
        val electionObj = election(subPhase = ElectionSubPhase.TIED)
        val ctx = context(election = electionObj)

        val req = GameActionRequest(gameId, guestId, ActionType.SHERIFF_APPOINT, targetUserId = "cand:001")
        val result = sheriffService.handle(req, ctx)

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat((result as GameActionResult.Rejected).reason).contains("host")
    }

    @Test
    fun `appoint - rejected when election is not in TIED sub-phase`() {
        val electionObj = election(subPhase = ElectionSubPhase.VOTING)
        val ctx = context(election = electionObj)

        val req = GameActionRequest(gameId, hostId, ActionType.SHERIFF_APPOINT, targetUserId = "cand:001")
        val result = sheriffService.handle(req, ctx)

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat((result as GameActionResult.Rejected).reason).contains("TIED")
    }

    @Test
    fun `appoint - rejected when target is not a running candidate`() {
        val targetId = "cand:001"
        val electionObj = election(subPhase = ElectionSubPhase.TIED)
        val ctx = context(election = electionObj)
        val quitCandidate = SheriffCandidate(electionId = electionId, userId = targetId, status = CandidateStatus.QUIT)
        whenever(sheriffCandidateRepository.findByElectionId(electionId)).thenReturn(listOf(quitCandidate))

        val req = GameActionRequest(gameId, hostId, ActionType.SHERIFF_APPOINT, targetUserId = targetId)
        val result = sheriffService.handle(req, ctx)

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat((result as GameActionResult.Rejected).reason).contains("not a running candidate")
    }

    @Test
    fun `appoint - succeeds, sets RESULT sub-phase, broadcasts SheriffElected and RESULT`() {
        val targetId = "cand:001"
        val electionObj = election(subPhase = ElectionSubPhase.TIED)
        val ctx = context(election = electionObj)
        val runningCandidate = SheriffCandidate(electionId = electionId, userId = targetId, status = CandidateStatus.RUNNING)
        whenever(sheriffCandidateRepository.findByElectionId(electionId)).thenReturn(listOf(runningCandidate))
        whenever(sheriffElectionRepository.save(any<SheriffElection>())).thenAnswer { it.arguments[0] }
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, targetId)).thenReturn(Optional.empty())

        val req = GameActionRequest(gameId, hostId, ActionType.SHERIFF_APPOINT, targetUserId = targetId)
        val result = sheriffService.handle(req, ctx)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        assertThat(electionObj.subPhase).isEqualTo(ElectionSubPhase.RESULT)
        assertThat(electionObj.electedSheriffUserId).isEqualTo(targetId)

        val captor = argumentCaptor<DomainEvent>()
        verify(stompPublisher, times(2)).broadcastGame(eq(gameId), captor.capture())
        assertThat(captor.allValues).anyMatch { it is DomainEvent.SheriffElected && it.sheriffUserId == targetId }
        assertThat(captor.allValues).anyMatch { it is DomainEvent.PhaseChanged && it.subPhase == ElectionSubPhase.RESULT.name }
    }

    @Test
    fun `appoint - on a real tie, a running candidate outside the tie is rejected`() {
        val electionObj = election(subPhase = ElectionSubPhase.TIED)
        val ctx = context(election = electionObj)
        whenever(sheriffCandidateRepository.findByElectionId(electionId)).thenReturn(
            listOf("cand:A", "cand:B", "cand:C").map {
                SheriffCandidate(electionId = electionId, userId = it, status = CandidateStatus.RUNNING)
            },
        )
        // A 1, B 1, C 0 → only A and B are tied.
        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumber(gameId, VoteContext.SHERIFF_ELECTION, 1))
            .thenReturn(listOf(
                Vote(gameId = gameId, voteContext = VoteContext.SHERIFF_ELECTION, dayNumber = 1,
                    voterUserId = guestId, targetUserId = "cand:A"),
                Vote(gameId = gameId, voteContext = VoteContext.SHERIFF_ELECTION, dayNumber = 1,
                    voterUserId = hostId, targetUserId = "cand:B"),
            ))

        val req = GameActionRequest(gameId, hostId, ActionType.SHERIFF_APPOINT, targetUserId = "cand:C")
        val result = sheriffService.handle(req, ctx)

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat((result as GameActionResult.Rejected).reason).contains("not one of the tied candidates")
        assertThat(electionObj.subPhase).isEqualTo(ElectionSubPhase.TIED)
    }

    // ── Group 10: SHERIFF_END_RESULT — host dismisses RESULT screen ──────────

    @Test
    fun `endResult - host advances SHERIFF_ELECTION-RESULT to DAY_DISCUSSION-RESULT_HIDDEN`() {
        // Replaces the old 60s auto-timer: host clicks 显示结果 to dismiss the
        // sheriff RESULT screen and move the game forward. Lands on
        // RESULT_HIDDEN — host still needs to click REVEAL_NIGHT_RESULT next
        // to apply the deferred N1 kills (preserves 国标 reveal cadence).
        val electionObj = election(subPhase = ElectionSubPhase.RESULT)
        val ctx = context(election = electionObj)
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }

        val req = GameActionRequest(gameId, hostId, ActionType.SHERIFF_END_RESULT)
        val result = sheriffService.handle(req, ctx)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        assertThat(ctx.game.phase).isEqualTo(GamePhase.DAY_DISCUSSION)
        assertThat(ctx.game.subPhase).isEqualTo(DaySubPhase.RESULT_HIDDEN.name)

        val captor = argumentCaptor<DomainEvent>()
        verify(stompPublisher).broadcastGame(eq(gameId), captor.capture())
        val phaseChanged = captor.firstValue as DomainEvent.PhaseChanged
        assertThat(phaseChanged.phase).isEqualTo(GamePhase.DAY_DISCUSSION)
        assertThat(phaseChanged.subPhase).isEqualTo(DaySubPhase.RESULT_HIDDEN.name)
    }

    @Test
    fun `endResult - rejected when actor is not host`() {
        val electionObj = election(subPhase = ElectionSubPhase.RESULT)
        val ctx = context(election = electionObj)

        val req = GameActionRequest(gameId, guestId, ActionType.SHERIFF_END_RESULT)
        val result = sheriffService.handle(req, ctx)

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat((result as GameActionResult.Rejected).reason).contains("Only host")
    }

    @Test
    fun `endResult - rejected when election is not in RESULT sub-phase`() {
        // Don't let the host short-circuit past VOTING by clicking 显示结果
        // before the result has actually been computed.
        val electionObj = election(subPhase = ElectionSubPhase.VOTING)
        val ctx = context(election = electionObj)

        val req = GameActionRequest(gameId, hostId, ActionType.SHERIFF_END_RESULT)
        val result = sheriffService.handle(req, ctx)

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat((result as GameActionResult.Rejected).reason).contains("RESULT")
    }

    // ── Group 11: SIGNUP — hide identities + auto-transition when all decide ────
    //
    // Behavioural change (2026-05-11): during SIGNUP, players must not see WHO
    // joined the campaign — only how many have decided. The campaign then
    // auto-advances to SPEECH (or DAY_DISCUSSION if nobody ran) once every
    // alive player has either signed up or passed. Removes the host's manual
    // 开始演讲 button as a way to start the campaign before everyone has
    // decided.

    private fun fourPlayerCtx(
        signupCandidates: List<SheriffCandidate>,
        election: SheriffElection = election(),
    ): GameContext {
        val players = listOf(
            player(hostId, 0),
            player(guestId, 1),
            player("p3", 2),
            player("p4", 3),
        )
        whenever(sheriffCandidateRepository.findByElectionId(electionId)).thenReturn(signupCandidates)
        whenever(sheriffCandidateRepository.save(any<SheriffCandidate>())).thenAnswer { it.arguments[0] }
        whenever(sheriffElectionRepository.save(any<SheriffElection>())).thenAnswer { it.arguments[0] }
        return GameContext(game(), room(), players, election = election)
    }

    @Test
    fun `signUp - auto-transitions to SPEECH when last alive player signs up`() {
        // 3 of 4 alive players have decided (2 RUNNING + 1 QUIT); guestId is
        // the last to decide and chooses to RUN. After signUp, all 4 are
        // decided AND there's at least one RUNNING candidate → SPEECH starts.
        val priorDecisions = listOf(
            SheriffCandidate(electionId = electionId, userId = hostId, status = CandidateStatus.RUNNING),
            SheriffCandidate(electionId = electionId, userId = "p3", status = CandidateStatus.RUNNING),
            SheriffCandidate(electionId = electionId, userId = "p4", status = CandidateStatus.QUIT),
        )
        val ctx = fourPlayerCtx(priorDecisions)

        val req = GameActionRequest(gameId, guestId, ActionType.SHERIFF_CAMPAIGN)
        val result = sheriffService.handle(req, ctx)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        assertThat(ctx.election!!.subPhase).isEqualTo(ElectionSubPhase.SPEECH)
        val captor = argumentCaptor<DomainEvent>()
        verify(stompPublisher, atLeastOnce()).broadcastGame(eq(gameId), captor.capture())
        assertThat(captor.allValues).anyMatch {
            it is DomainEvent.PhaseChanged && it.subPhase == ElectionSubPhase.SPEECH.name
        }
        // SIGNUP update should NOT also fire — the only broadcast is the SPEECH
        // transition. Defends against double-emit that would make the client
        // bounce SIGNUP → SPEECH → SIGNUP.
        assertThat(captor.allValues).noneMatch {
            it is DomainEvent.PhaseChanged && it.subPhase == ElectionSubPhase.SIGNUP.name
        }
    }

    @Test
    fun `pass - the last player passing leaves one candidate, who is elected at once`() {
        // 3 of 4 decided (1 RUNNING + 2 QUIT). 4th player passes → all decided,
        // 1 running candidate → elected, no speech and no vote.
        val priorDecisions = listOf(
            SheriffCandidate(electionId = electionId, userId = hostId, status = CandidateStatus.RUNNING),
            SheriffCandidate(electionId = electionId, userId = "p3", status = CandidateStatus.QUIT),
            SheriffCandidate(electionId = electionId, userId = "p4", status = CandidateStatus.QUIT),
        )
        val ctx = fourPlayerCtx(priorDecisions)

        val req = GameActionRequest(gameId, guestId, ActionType.SHERIFF_PASS)
        val result = sheriffService.handle(req, ctx)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        assertSoleElected(ctx.election!!, ctx, hostId)
    }

    @Test
    fun `pass - auto-advances to DAY_DISCUSSION when all decided and nobody ran`() {
        // 3 of 4 already passed. 4th passes → all decided, 0 RUNNING → skip
        // straight to DAY_DISCUSSION/RESULT_HIDDEN. Mirrors startSpeech's
        // empty-candidates branch — there's no point landing on a RESULT screen
        // with no sheriff and no votes.
        val priorDecisions = listOf(
            SheriffCandidate(electionId = electionId, userId = hostId, status = CandidateStatus.QUIT),
            SheriffCandidate(electionId = electionId, userId = "p3", status = CandidateStatus.QUIT),
            SheriffCandidate(electionId = electionId, userId = "p4", status = CandidateStatus.QUIT),
        )
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        val ctx = fourPlayerCtx(priorDecisions)

        val req = GameActionRequest(gameId, guestId, ActionType.SHERIFF_PASS)
        val result = sheriffService.handle(req, ctx)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        assertThat(ctx.game.phase).isEqualTo(GamePhase.DAY_DISCUSSION)
        assertThat(ctx.game.subPhase).isEqualTo(DaySubPhase.RESULT_HIDDEN.name)
        val captor = argumentCaptor<DomainEvent>()
        verify(stompPublisher, atLeastOnce()).broadcastGame(eq(gameId), captor.capture())
        assertThat(captor.allValues).anyMatch {
            it is DomainEvent.PhaseChanged &&
                it.phase == GamePhase.DAY_DISCUSSION &&
                it.subPhase == DaySubPhase.RESULT_HIDDEN.name
        }
    }

    @Test
    fun `signUp - stays in SIGNUP and broadcasts signup update when some players still undecided`() {
        // Only 1 of 4 has decided so far. After guestId signs up, 2 are decided,
        // 2 are still undecided → no transition.
        val priorDecisions = listOf(
            SheriffCandidate(electionId = electionId, userId = hostId, status = CandidateStatus.RUNNING),
        )
        val ctx = fourPlayerCtx(priorDecisions)

        val req = GameActionRequest(gameId, guestId, ActionType.SHERIFF_CAMPAIGN)
        val result = sheriffService.handle(req, ctx)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        assertThat(ctx.election!!.subPhase).isEqualTo(ElectionSubPhase.SIGNUP)
        val captor = argumentCaptor<DomainEvent>()
        verify(stompPublisher).broadcastGame(eq(gameId), captor.capture())
        val event = captor.firstValue as DomainEvent.PhaseChanged
        assertThat(event.subPhase).isEqualTo(ElectionSubPhase.SIGNUP.name)
    }

    @Test
    fun `pass - stays in SIGNUP when not all players have decided yet`() {
        // 1 already RUNNING, guestId passes → 2 decided of 4 → keep SIGNUP.
        val priorDecisions = listOf(
            SheriffCandidate(electionId = electionId, userId = hostId, status = CandidateStatus.RUNNING),
        )
        val ctx = fourPlayerCtx(priorDecisions)

        val req = GameActionRequest(gameId, guestId, ActionType.SHERIFF_PASS)
        val result = sheriffService.handle(req, ctx)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        assertThat(ctx.election!!.subPhase).isEqualTo(ElectionSubPhase.SIGNUP)
    }

    @Test
    fun `signUp - dead players are not blocking the all-decided check`() {
        // A dead player can't decide (signUp rejects them; pass is irrelevant
        // since they were eliminated). The all-decided gate must only count
        // alive players, otherwise dead players would freeze the campaign.
        val players = listOf(
            player(hostId, 0),
            player(guestId, 1),
            player("p3", 2),
            player("p4", 3).also { it.alive = false }, // dead
        )
        val priorDecisions = listOf(
            SheriffCandidate(electionId = electionId, userId = hostId, status = CandidateStatus.RUNNING),
            SheriffCandidate(electionId = electionId, userId = "p3", status = CandidateStatus.QUIT),
        )
        whenever(sheriffCandidateRepository.findByElectionId(electionId)).thenReturn(priorDecisions)
        whenever(sheriffCandidateRepository.save(any<SheriffCandidate>())).thenAnswer { it.arguments[0] }
        whenever(sheriffElectionRepository.save(any<SheriffElection>())).thenAnswer { it.arguments[0] }
        val ctx = GameContext(game(), room(), players, election = election())

        val req = GameActionRequest(gameId, guestId, ActionType.SHERIFF_CAMPAIGN)
        val result = sheriffService.handle(req, ctx)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        // 3 alive players + 3 decisions (host RUNNING, p3 QUIT, guest now RUNNING) → SPEECH.
        assertThat(ctx.election!!.subPhase).isEqualTo(ElectionSubPhase.SPEECH)
    }

    // ── Group 12: buildState during SIGNUP — hidden identities + progress ──────

    @Test
    fun `buildState - SIGNUP hides other candidates' identities and exposes only my own row`() {
        // Players must not see WHO joined the campaign — only the count + their
        // own status. The frontend uses the (self-only) candidates row to flip
        // between Run / Withdraw / Pass buttons.
        val myPlayer = player(guestId, 1)
        val otherRunningId = "other:run"
        val otherQuitId = "other:quit"
        val electionObj = election(subPhase = ElectionSubPhase.SIGNUP)
        val candidates = listOf(
            SheriffCandidate(electionId = electionId, userId = guestId, status = CandidateStatus.RUNNING),
            SheriffCandidate(electionId = electionId, userId = otherRunningId, status = CandidateStatus.RUNNING),
            SheriffCandidate(electionId = electionId, userId = otherQuitId, status = CandidateStatus.QUIT),
        )
        setupBuildState(electionObj, candidates, emptyList(), myPlayer)

        val players = listOf(player(hostId, 0), myPlayer, player(otherRunningId, 2), player(otherQuitId, 3))
        val state = sheriffService.buildState(gameId, game(), myPlayer, players)

        @Suppress("UNCHECKED_CAST")
        val candidatesOut = state["candidates"] as List<Map<String, Any?>>
        // Only my row is included
        assertThat(candidatesOut).hasSize(1)
        assertThat(candidatesOut[0]["userId"]).isEqualTo(guestId)
    }

    @Test
    fun `buildState - SIGNUP includes decisionProgress`() {
        // 3 of 4 alive players have decided. UI uses this to show "3/4 已选择".
        val myPlayer = player(guestId, 1)
        val electionObj = election(subPhase = ElectionSubPhase.SIGNUP)
        val candidates = listOf(
            SheriffCandidate(electionId = electionId, userId = hostId, status = CandidateStatus.RUNNING),
            SheriffCandidate(electionId = electionId, userId = "p3", status = CandidateStatus.RUNNING),
            SheriffCandidate(electionId = electionId, userId = "p4", status = CandidateStatus.QUIT),
        )
        setupBuildState(electionObj, candidates, emptyList(), myPlayer)

        val players = listOf(player(hostId, 0), myPlayer, player("p3", 2), player("p4", 3))
        val state = sheriffService.buildState(gameId, game(), myPlayer, players)

        @Suppress("UNCHECKED_CAST")
        val progress = state["decisionProgress"] as Map<String, Int>
        assertThat(progress["decided"]).isEqualTo(3)
        assertThat(progress["total"]).isEqualTo(4)
    }

    @Test
    fun `buildState - SPEECH still exposes all candidate identities (revealed by speaking order)`() {
        // After SPEECH starts, hiding identities is meaningless — the speaking
        // order already discloses who ran. Make sure we don't strip identities
        // outside of SIGNUP.
        val myPlayer = player(guestId, 1)
        val otherRunningId = "other:run"
        val electionObj = election(
            subPhase = ElectionSubPhase.SPEECH,
            speakingOrder = "$guestId,$otherRunningId",
        )
        val candidates = listOf(
            SheriffCandidate(electionId = electionId, userId = guestId, status = CandidateStatus.RUNNING),
            SheriffCandidate(electionId = electionId, userId = otherRunningId, status = CandidateStatus.RUNNING),
        )
        setupBuildState(electionObj, candidates, emptyList(), myPlayer)

        val players = listOf(player(hostId, 0), myPlayer, player(otherRunningId, 2))
        val state = sheriffService.buildState(gameId, game(), myPlayer, players)

        @Suppress("UNCHECKED_CAST")
        val candidatesOut = state["candidates"] as List<Map<String, Any?>>
        assertThat(candidatesOut).hasSize(2)
        assertThat(candidatesOut.map { it["userId"] }).contains(guestId, otherRunningId)
    }

    // ── Group 13: Feature 1 — candidates cannot vote ──────────────────────────

    @Test
    fun `vote - rejected when actor is a RUNNING candidate`() {
        val targetId = "other:001"
        val election = election(subPhase = ElectionSubPhase.VOTING, speakingOrder = "$guestId,$targetId")
        val ctx = context(election = election)
        val runningCandidate = SheriffCandidate(electionId = electionId, userId = guestId, status = CandidateStatus.RUNNING)
        val runningTarget = SheriffCandidate(electionId = electionId, userId = targetId, status = CandidateStatus.RUNNING)
        whenever(sheriffCandidateRepository.findByElectionId(electionId)).thenReturn(listOf(runningCandidate, runningTarget))

        val req = GameActionRequest(gameId, guestId, ActionType.SHERIFF_VOTE, targetUserId = targetId)
        val result = sheriffService.handle(req, ctx)

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat((result as GameActionResult.Rejected).reason).contains("Candidates cannot vote")
        verify(voteRepository, never()).save(any<Vote>())
    }

    @Test
    fun `abstain - rejected when actor is a RUNNING candidate`() {
        val election = election(subPhase = ElectionSubPhase.VOTING, speakingOrder = "$guestId,other:001")
        val ctx = context(election = election)
        val runningCandidate = SheriffCandidate(electionId = electionId, userId = guestId, status = CandidateStatus.RUNNING)
        whenever(sheriffCandidateRepository.findByElectionId(electionId)).thenReturn(listOf(runningCandidate))

        val req = GameActionRequest(gameId, guestId, ActionType.SHERIFF_ABSTAIN)
        val result = sheriffService.handle(req, ctx)

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat((result as GameActionResult.Rejected).reason).contains("Candidates cannot vote")
        verify(voteRepository, never()).save(any<Vote>())
    }

    @Test
    fun `revealResult - all alive players are running candidates and no votes cast transitions to DAY_DISCUSSION`() {
        // Every alive player ran → nobody was eligible to vote → no votes possible.
        // revealResult should bypass TIED (host-appoint) and go straight to DAY_DISCUSSION/RESULT_HIDDEN.
        val electionObj = election(subPhase = ElectionSubPhase.VOTING, speakingOrder = "$hostId,$guestId")
        val ctx = context(election = electionObj)

        // No votes cast at all
        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumber(
            gameId, VoteContext.SHERIFF_ELECTION, 1
        )).thenReturn(emptyList())

        // Both alive players are running candidates
        val runningHost = SheriffCandidate(electionId = electionId, userId = hostId, status = CandidateStatus.RUNNING)
        val runningGuest = SheriffCandidate(electionId = electionId, userId = guestId, status = CandidateStatus.RUNNING)
        whenever(sheriffCandidateRepository.findByElectionId(electionId)).thenReturn(listOf(runningHost, runningGuest))
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }

        val req = GameActionRequest(gameId, hostId, ActionType.SHERIFF_REVEAL_RESULT)
        val result = sheriffService.handle(req, ctx)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        assertThat(ctx.game.phase).isEqualTo(GamePhase.DAY_DISCUSSION)
        assertThat(ctx.game.subPhase).isEqualTo(DaySubPhase.RESULT_HIDDEN.name)

        val captor = argumentCaptor<DomainEvent>()
        verify(stompPublisher).broadcastGame(eq(gameId), captor.capture())
        val phaseChanged = captor.firstValue as DomainEvent.PhaseChanged
        assertThat(phaseChanged.phase).isEqualTo(GamePhase.DAY_DISCUSSION)
        assertThat(phaseChanged.subPhase).isEqualTo(DaySubPhase.RESULT_HIDDEN.name)
    }

    // ── Timer cancel hooks ─────────────────────────────────────────────────────

    @Test
    fun `advanceToNextSpeaker - cancels timer before advancing to next candidate`() {
        val order = "$hostId,$guestId"
        val ctx = context(
            election = election(subPhase = ElectionSubPhase.SPEECH, speakingOrder = order, currentSpeakerIdx = 0),
            players = listOf(player(hostId), player(guestId)),
        )
        val candidateHost = SheriffCandidate(electionId = electionId, userId = hostId, status = CandidateStatus.RUNNING)
        val candidateGuest = SheriffCandidate(electionId = electionId, userId = guestId, status = CandidateStatus.RUNNING)
        whenever(sheriffCandidateRepository.findByElectionId(electionId)).thenReturn(listOf(candidateHost, candidateGuest))
        whenever(sheriffElectionRepository.save(any<SheriffElection>())).thenAnswer { it.arguments[0] }

        sheriffService.advanceToNextSpeaker(ctx, ctx.election ?: error("no election"))

        // hostTimerService.cancel must have been called
        verify(hostTimerService).cancel(gameId)
    }

    @Test
    fun `advanceToNextSpeaker - cancels timer when transitioning to VOTING (all spoke)`() {
        val order = "$guestId"
        val ctx = context(
            election = election(subPhase = ElectionSubPhase.SPEECH, speakingOrder = order, currentSpeakerIdx = 0),
            players = listOf(player(hostId), player(guestId)),
        )
        val candidate = SheriffCandidate(electionId = electionId, userId = guestId, status = CandidateStatus.RUNNING)
        whenever(sheriffCandidateRepository.findByElectionId(electionId)).thenReturn(listOf(candidate))
        whenever(sheriffElectionRepository.save(any<SheriffElection>())).thenAnswer { it.arguments[0] }

        sheriffService.advanceToNextSpeaker(ctx, ctx.election ?: error("no election"))

        verify(hostTimerService).cancel(gameId)

        val eventCaptor = argumentCaptor<DomainEvent>()
        verify(stompPublisher).broadcastGame(eq(gameId), eventCaptor.capture())
        assertThat((eventCaptor.firstValue as DomainEvent.PhaseChanged).subPhase)
            .isEqualTo(ElectionSubPhase.VOTING.name)
    }

    @Test
    fun `quitCampaign - cancels timer when last candidate quits (SPEECH exits to DAY_DISCUSSION)`() {
        val order = "$guestId"
        val ctx = context(
            election = election(subPhase = ElectionSubPhase.SPEECH, speakingOrder = order, currentSpeakerIdx = 0),
            players = listOf(player(hostId), player(guestId)),
        )
        val candidate = SheriffCandidate(electionId = electionId, userId = guestId, status = CandidateStatus.RUNNING)
        whenever(sheriffCandidateRepository.findByElectionId(electionId)).thenReturn(listOf(candidate))
        whenever(sheriffCandidateRepository.save(any<SheriffCandidate>())).thenAnswer {
            (it.arguments[0] as SheriffCandidate).also { c -> c.status = CandidateStatus.QUIT }
        }
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }

        val req = GameActionRequest(gameId, guestId, ActionType.SHERIFF_QUIT_CAMPAIGN)
        sheriffService.handle(req, ctx)

        verify(hostTimerService).cancel(gameId)
    }
}
