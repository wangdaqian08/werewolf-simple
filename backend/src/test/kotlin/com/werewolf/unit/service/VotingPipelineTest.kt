package com.werewolf.unit.service

import com.werewolf.game.GameContext
import com.werewolf.game.action.GameActionRequest
import com.werewolf.game.action.GameActionResult
import com.werewolf.game.night.NightOrchestrator
import com.werewolf.game.phase.DayRevealAdvancer
import com.werewolf.game.phase.HardModeCounterplay
import com.werewolf.game.phase.WinCheckTrigger
import com.werewolf.game.phase.WinConditionChecker
import com.werewolf.game.role.RoleHandler
import com.werewolf.game.voting.VotingPipeline
import com.werewolf.model.*
import com.werewolf.repository.EliminationHistoryRepository
import com.werewolf.repository.GamePlayerRepository
import com.werewolf.repository.GameRepository
import com.werewolf.repository.VoteRepository
import com.werewolf.service.CharmDeathService
import com.werewolf.service.CharmOutcome
import com.werewolf.service.GameContextLoader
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
class VotingPipelineTest {

    @Mock lateinit var voteRepository: VoteRepository
    @Mock lateinit var gameRepository: GameRepository
    @Mock lateinit var gamePlayerRepository: GamePlayerRepository
    @Mock lateinit var eliminationHistoryRepository: EliminationHistoryRepository
    @Mock lateinit var winConditionChecker: WinConditionChecker
    @Mock lateinit var stompPublisher: StompPublisher
    @Mock lateinit var contextLoader: GameContextLoader
    @Mock lateinit var nightOrchestrator: NightOrchestrator
    @Mock lateinit var dayRevealAdvancer: DayRevealAdvancer
    @Mock lateinit var rewardSettlementService: com.werewolf.service.RewardSettlementService
    @Mock lateinit var charmDeathService: CharmDeathService

    private lateinit var votingPipeline: VotingPipeline

    @BeforeEach
    fun setUp() {
        votingPipeline = makeVotingPipeline(emptyList())
    }

    private fun makeVotingPipeline(handlers: List<RoleHandler>) = VotingPipeline(
        handlers = handlers,
        voteRepository = voteRepository,
        gameRepository = gameRepository,
        gamePlayerRepository = gamePlayerRepository,
        eliminationHistoryRepository = eliminationHistoryRepository,
        winConditionChecker = winConditionChecker,
        stompPublisher = stompPublisher,
        contextLoader = contextLoader,
        nightOrchestrator = nightOrchestrator,
        actionLogService = mock(),
        hostTimerService = mock(),
        dayRevealAdvancer = dayRevealAdvancer,
        rewardSettlementService = rewardSettlementService,
        charmDeathService = charmDeathService,
    )

    private val gameId = 1
    private val hostId = "host:001"

    // ── Helpers ───────────────────────────────────────────────────────────────

    private fun game(subPhase: String = VotingSubPhase.VOTING.name, sheriff: String? = null, shooter: String? = null) =
        Game(roomId = 1, hostUserId = hostId).also {
            val f = Game::class.java.getDeclaredField("gameId"); f.isAccessible = true; f.set(it, gameId)
            it.phase = GamePhase.DAY_VOTING
            it.subPhase = subPhase
            it.dayNumber = 1
            it.sheriffUserId = sheriff
            it.pendingShooterUserId = shooter
        }

    private fun room(mode: WinConditionMode = WinConditionMode.CLASSIC) =
        Room(roomCode = "ABCD", hostUserId = hostId, totalPlayers = 6)

    private fun player(userId: String, seat: Int, role: PlayerRole = PlayerRole.VILLAGER, alive: Boolean = true) =
        GamePlayer(gameId = gameId, userId = userId, seatIndex = seat, role = role).also { it.alive = alive }

    private fun ctx(game: Game = game(), vararg players: GamePlayer) =
        GameContext(game, room(), players.toList())

    private fun vote(voter: String, target: String?) =
        Vote(gameId = gameId, voteContext = VoteContext.ELIMINATION, dayNumber = 1, voterUserId = voter, targetUserId = target)

    private fun req(actorId: String, actionType: ActionType, target: String? = null) =
        GameActionRequest(gameId = gameId, actorUserId = actorId, actionType = actionType, targetUserId = target)

    /** Stub today's elimination row: [userId] was voted out, so is the voting-path shooter. */
    private fun votedOut(userId: String, role: PlayerRole = PlayerRole.HUNTER) =
        EliminationHistory(gameId = gameId, dayNumber = 1, eliminatedUserId = userId, eliminatedRole = role).also {
            whenever(eliminationHistoryRepository.findByGameIdAndDayNumber(gameId, 1)).thenReturn(Optional.of(it))
        }

    /** Stub contextLoader to return a context with the given players. */
    private fun stubLoader(vararg players: GamePlayer) {
        whenever(contextLoader.load(gameId)).thenReturn(ctx(game(), *players))
    }

    // ── revealTally — tie handling ────────────────────────────────────────────

    @Test
    fun `revealTally - first-round tie clears the votes and opens the PK speeches`() {
        val host = player(hostId, 0)
        val p1 = player("u1", 1)
        val p2 = player("u2", 2)
        val context = ctx(game(VotingSubPhase.VOTING.name), host, p1, p2)

        // Both u1 and u2 have 1 vote each → tie
        val tiedVotes = listOf(vote("u3", "u1"), vote("u4", "u2"))
        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumber(gameId, VoteContext.ELIMINATION, 1))
            .thenReturn(tiedVotes)
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }

        val result = votingPipeline.revealTally(req(hostId, ActionType.VOTING_REVEAL_TALLY), context)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        // Votes cleared for re-vote
        verify(voteRepository).deleteAll(tiedVotes)
        // The tied players speak first, in seat order; the re-vote opens after the last one.
        assertThat(context.game.subPhase).isEqualTo(VotingSubPhase.PK_SPEECH.name)
        assertThat(context.game.speechOrder).isEqualTo("u1,u2")
        assertThat(context.game.speechIdx).isEqualTo(0)
        // PhaseChanged broadcast with PK_SPEECH
        verify(stompPublisher, atLeastOnce()).broadcastGame(eq(gameId), any())
    }

    @Test
    fun `revealTally - a first-round tie opens a PK re-vote between the tied players`() {
        val context = ctx(game(), player(hostId, 0), player("u1", 1), player("u2", 2), player("u3", 3))
        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumber(gameId, VoteContext.ELIMINATION, 1))
            .thenReturn(listOf(vote(hostId, "u1"), vote("u3", "u2")))
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }

        votingPipeline.revealTally(req(hostId, ActionType.VOTING_REVEAL_TALLY), context)

        assertThat(context.game.subPhase).isEqualTo(VotingSubPhase.PK_SPEECH.name)
        assertThat(context.game.pkCandidateUserIds?.split(",")).containsExactlyInAnyOrder("u1", "u2")
    }

    @Test
    fun `submitVote - in a PK re-vote a tied player cannot vote`() {
        val g = game(VotingSubPhase.RE_VOTING.name).also { it.pkCandidateUserIds = "u1,u2" }
        val context = ctx(g, player(hostId, 0), player("u1", 1), player("u2", 2))
        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumber(gameId, VoteContext.ELIMINATION, 1))
            .thenReturn(emptyList())

        val result = votingPipeline.submitVote(req("u1", ActionType.SUBMIT_VOTE, "u2"), context)

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
    }

    @Test
    fun `submitVote - in a PK re-vote only a tied player can be voted for`() {
        val g = game(VotingSubPhase.RE_VOTING.name).also { it.pkCandidateUserIds = "u1,u2" }
        val context = ctx(g, player(hostId, 0), player("u1", 1), player("u2", 2), player("u3", 3))
        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumber(gameId, VoteContext.ELIMINATION, 1))
            .thenReturn(emptyList())

        assertThat(votingPipeline.submitVote(req(hostId, ActionType.SUBMIT_VOTE, "u3"), context))
            .isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat(votingPipeline.submitVote(req(hostId, ActionType.SUBMIT_VOTE, "u1"), context))
            .isInstanceOf(GameActionResult.Success::class.java)
    }

    @Test
    fun `revealTally - re-vote round tie goes directly to night`() {
        val host = player(hostId, 0)
        val p1 = player("u1", 1)
        val p2 = player("u2", 2)
        val context = ctx(game(VotingSubPhase.RE_VOTING.name), host, p1, p2)

        // Second tie
        val tiedVotes = listOf(vote("u3", "u1"), vote("u4", "u2"))
        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumber(gameId, VoteContext.ELIMINATION, 1))
            .thenReturn(tiedVotes)
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }

        votingPipeline.revealTally(req(hostId, ActionType.VOTING_REVEAL_TALLY), context)

        // No re-vote deletion should happen
        verify(voteRepository, never()).deleteAll(any<Collection<Vote>>())
        // initNight called (goToNight path)
        verify(nightOrchestrator).initNight(any(), any(), anyOrNull(), any())
    }

    // ── revealTally — elimination ─────────────────────────────────────────────

    @Test
    fun `revealTally - single winner villager eliminated, player alive set to false`() {
        val host = player(hostId, 0)
        val victim = player("u1", 1)
        val wolf = player("u2", 2, PlayerRole.WEREWOLF)
        val context = ctx(game(), host, victim, wolf)

        val votes = listOf(vote("u2", "u1"), vote("u3", "u1"), vote("u4", "u1"))
        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumber(gameId, VoteContext.ELIMINATION, 1))
            .thenReturn(votes)
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "u1")).thenReturn(Optional.of(victim))
        stubLoader(wolf) // after kill: only wolf alive
        whenever(winConditionChecker.check(any(),any(), any(), any(), any())).thenReturn(null)

        val result = votingPipeline.revealTally(req(hostId, ActionType.VOTING_REVEAL_TALLY), context)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        assertThat(victim.alive).isFalse()
        verify(gamePlayerRepository).save(victim)
    }

    @Test
    fun `revealTally - a voted-out hunter gets a private shot and the day stays on VOTE_RESULT`() {
        val host = player(hostId, 0)
        val hunter = player("u1", 1, PlayerRole.HUNTER)
        val context = ctx(game(), host, hunter)

        val votes = listOf(vote("u2", "u1"), vote("u3", "u1"))
        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumber(gameId, VoteContext.ELIMINATION, 1))
            .thenReturn(votes)
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "u1")).thenReturn(Optional.of(hunter))
        stubLoader(host, hunter)

        votingPipeline.revealTally(req(hostId, ActionType.VOTING_REVEAL_TALLY), context)

        assertThat(context.game.pendingShooterUserId).isEqualTo("u1")
        assertThat(context.game.subPhase).isEqualTo(VotingSubPhase.VOTE_RESULT.name)
    }

    @Test
    fun `voted-out mechanical wolf with learned BLACK_WOLF_KING gets the shot`() {
        val host = player(hostId, 0)
        val mech = player("u1", 1, PlayerRole.MECHANICAL_WOLF).also { it.learnedRole = PlayerRole.BLACK_WOLF_KING }
        val context = ctx(game(), host, mech)
        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumber(gameId, VoteContext.ELIMINATION, 1))
            .thenReturn(listOf(vote("u2", "u1"), vote("u3", "u1")))
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "u1")).thenReturn(Optional.of(mech))
        stubLoader(host, mech)

        votingPipeline.revealTally(req(hostId, ActionType.VOTING_REVEAL_TALLY), context)

        assertThat(context.game.pendingShooterUserId).isEqualTo("u1")
    }

    @Test
    fun `voted-out mechanical wolf with learned SEER gets no shot`() {
        val host = player(hostId, 0)
        val mech = player("u1", 1, PlayerRole.MECHANICAL_WOLF).also { it.learnedRole = PlayerRole.SEER }
        val context = ctx(game(), host, mech)
        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumber(gameId, VoteContext.ELIMINATION, 1))
            .thenReturn(listOf(vote("u2", "u1"), vote("u3", "u1")))
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "u1")).thenReturn(Optional.of(mech))
        stubLoader(host, mech)

        votingPipeline.revealTally(req(hostId, ActionType.VOTING_REVEAL_TALLY), context)

        assertThat(context.game.pendingShooterUserId).isNull()
    }

    @Test
    fun `revealTally - a voted-out hunter-sheriff gets the private shot and the public badge handover`() {
        val host = player(hostId, 0)
        val hunter = player("u1", 1, PlayerRole.HUNTER)
        val context = ctx(game(sheriff = "u1"), host, hunter)

        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumber(gameId, VoteContext.ELIMINATION, 1))
            .thenReturn(listOf(vote("u2", "u1"), vote("u3", "u1")))
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "u1")).thenReturn(Optional.of(hunter))
        stubLoader(host, hunter)

        votingPipeline.revealTally(req(hostId, ActionType.VOTING_REVEAL_TALLY), context)

        assertThat(context.game.pendingShooterUserId).isEqualTo("u1")
        assertThat(context.game.subPhase).isEqualTo(VotingSubPhase.BADGE_HANDOVER.name)
    }

    @Test
    fun `revealTally - sheriff eliminated transitions to BADGE_HANDOVER sub-phase`() {
        val host = player(hostId, 0)
        val sheriff = player("u1", 1)
        val context = ctx(game(sheriff = "u1"), host, sheriff)

        val votes = listOf(vote("u2", "u1"), vote("u3", "u1"))
        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumber(gameId, VoteContext.ELIMINATION, 1))
            .thenReturn(votes)
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "u1")).thenReturn(Optional.of(sheriff))
        stubLoader(host, sheriff)

        votingPipeline.revealTally(req(hostId, ActionType.VOTING_REVEAL_TALLY), context)

        val captor = argumentCaptor<Game>()
        verify(gameRepository, atLeastOnce()).save(captor.capture())
        assertThat(captor.allValues).anyMatch { it.subPhase == VotingSubPhase.BADGE_HANDOVER.name }
    }

    @Test
    fun `revealTally - voted-out hunter whose death ends the game - GAME_OVER with no shot`() {
        val host = player(hostId, 0)
        val hunter = player("u1", 1, PlayerRole.HUNTER)
        val context = ctx(game(), host, hunter)

        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumber(gameId, VoteContext.ELIMINATION, 1))
            .thenReturn(listOf(vote("u2", "u1"), vote("u3", "u1")))
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "u1")).thenReturn(Optional.of(hunter))
        stubLoader(host, hunter)
        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(WinnerSide.WEREWOLF)

        votingPipeline.revealTally(req(hostId, ActionType.VOTING_REVEAL_TALLY), context)

        val captor = argumentCaptor<Game>()
        verify(gameRepository, atLeastOnce()).save(captor.capture())
        assertThat(captor.allValues).anyMatch { it.phase == GamePhase.GAME_OVER }
        assertThat(context.game.pendingShooterUserId).isNull()
    }

    @Test
    fun `revealTally - voted-out sheriff whose death ends the game - GAME_OVER with no BADGE_HANDOVER`() {
        val host = player(hostId, 0)
        val sheriff = player("u1", 1)
        val context = ctx(game(sheriff = "u1"), host, sheriff)

        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumber(gameId, VoteContext.ELIMINATION, 1))
            .thenReturn(listOf(vote("u2", "u1"), vote("u3", "u1")))
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "u1")).thenReturn(Optional.of(sheriff))
        stubLoader(host, sheriff)
        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(WinnerSide.WEREWOLF)

        votingPipeline.revealTally(req(hostId, ActionType.VOTING_REVEAL_TALLY), context)

        val captor = argumentCaptor<Game>()
        verify(gameRepository, atLeastOnce()).save(captor.capture())
        assertThat(captor.allValues).anyMatch { it.phase == GamePhase.GAME_OVER }
        assertThat(captor.allValues).noneMatch { it.subPhase == VotingSubPhase.BADGE_HANDOVER.name }
    }

    // ── handleHunterShoot ─────────────────────────────────────────────────────

    @Test
    fun `handleHunterShoot - a shot at the sheriff that ends the game kills at once with no BADGE_HANDOVER`() {
        val hunter = player(hostId, 0, PlayerRole.HUNTER, alive = false)
        val wolfSheriff = player("u2", 2, PlayerRole.WEREWOLF).also { it.sheriff = true }
        val context = ctx(game(VotingSubPhase.VOTE_RESULT.name, sheriff = "u2", shooter = hostId), hunter, wolfSheriff)

        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "u2")).thenReturn(Optional.of(wolfSheriff))
        votedOut(hostId)
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        stubLoader(hunter, wolfSheriff)
        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(WinnerSide.VILLAGER)

        votingPipeline.handleHunterShoot(req(hostId, ActionType.HUNTER_SHOOT, "u2"), context)

        assertThat(wolfSheriff.alive).isFalse()
        val captor = argumentCaptor<Game>()
        verify(gameRepository, atLeastOnce()).save(captor.capture())
        assertThat(captor.allValues).anyMatch { it.phase == GamePhase.GAME_OVER }
        assertThat(captor.allValues).noneMatch { it.subPhase == VotingSubPhase.BADGE_HANDOVER.name }
    }

    @Test
    fun `handleHunterShoot - hunter shoots non-sheriff, pauses on VOTE_RESULT for the victim's last words (no auto-night)`() {
        val hunter = player(hostId, 0, PlayerRole.HUNTER, alive = false)
        val target = player("u2", 2)
        val context = ctx(game(VotingSubPhase.VOTE_RESULT.name, shooter = hostId), hunter, target)

        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "u2")).thenReturn(Optional.of(target))
        votedOut(hostId)
        stubLoader(hunter) // after shot
        whenever(winConditionChecker.check(any(),any(), any(), any(), any())).thenReturn(null)

        val result = votingPipeline.handleHunterShoot(req(hostId, ActionType.HUNTER_SHOOT, "u2"), context)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        assertThat(target.alive).isFalse()
        // The shot victim needs a last-words window: the day must NOT auto-jump
        // to night. It pauses on VOTE_RESULT (like every other day-death); the
        // host then advances via VOTING_CONTINUE / continueToNight.
        verify(nightOrchestrator, never()).initNight(any(), any(), anyOrNull(), any())
        val captor = argumentCaptor<Game>()
        verify(gameRepository, atLeastOnce()).save(captor.capture())
        assertThat(captor.allValues).anyMatch { it.subPhase == VotingSubPhase.VOTE_RESULT.name }
    }

    @Test
    fun `handleHunterShoot - hunter shoots sheriff, transitions to BADGE_HANDOVER and defers the kill`() {
        // 国标 rule: the dying sheriff performs the badge handover BEFORE
        // being marked dead. handleBadge commits the deferred kill once the
        // heir is chosen (see BADGE_PASS / BADGE_DESTROY tests below).
        val hunter = player(hostId, 0, PlayerRole.HUNTER, alive = false)
        val sheriff = player("u2", 2).also { it.sheriff = true }
        val context = ctx(game(VotingSubPhase.VOTE_RESULT.name, sheriff = "u2", shooter = hostId), hunter, sheriff)

        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "u2")).thenReturn(Optional.of(sheriff))
        votedOut(hostId)
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }

        votingPipeline.handleHunterShoot(req(hostId, ActionType.HUNTER_SHOOT, "u2"), context)

        val captor = argumentCaptor<Game>()
        verify(gameRepository).save(captor.capture())
        assertThat(captor.firstValue.subPhase).isEqualTo(VotingSubPhase.BADGE_HANDOVER.name)
        // Deferred kill: sheriff must still be alive at the end of HUNTER_SHOOT.
        assertThat(sheriff.alive)
            .withFailMessage("sheriff must stay alive during BADGE_HANDOVER; kill is deferred to BADGE_PASS/DESTROY")
            .isTrue()
        verify(gamePlayerRepository, never()).save(sheriff)
        // PlayerEliminated must NOT be broadcast yet — only HunterShot + PhaseChanged.
        val eventCaptor = argumentCaptor<com.werewolf.game.DomainEvent>()
        verify(stompPublisher, atLeastOnce()).broadcastGameAfterCommit(eq(gameId), eventCaptor.capture())
        assertThat(eventCaptor.allValues).noneMatch {
            it is com.werewolf.game.DomainEvent.PlayerEliminated && it.userId == "u2"
        }
        verify(nightOrchestrator, never()).initNight(any(), any(), anyOrNull(), any())
    }

    @Test
    fun `handleHunterShoot - a voted-out hunter-sheriff fires during the handover, the handover stays open`() {
        val hunterSheriff = player(hostId, 0, PlayerRole.HUNTER, alive = false).also { it.sheriff = true }
        val target = player("u2", 2)
        val survivor = player("u3", 3)
        val context = ctx(game(VotingSubPhase.BADGE_HANDOVER.name, sheriff = hostId, shooter = hostId), hunterSheriff, target, survivor)

        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "u2")).thenReturn(Optional.of(target))
        votedOut(hostId)
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        whenever(contextLoader.load(gameId)).thenReturn(ctx(game(VotingSubPhase.BADGE_HANDOVER.name, sheriff = hostId), hunterSheriff, target, survivor))

        votingPipeline.handleHunterShoot(req(hostId, ActionType.HUNTER_SHOOT, "u2"), context)

        assertThat(target.alive).isFalse()
        assertThat(context.game.subPhase).isEqualTo(VotingSubPhase.BADGE_HANDOVER.name)
    }

    @Test
    fun `handleBadge - the dying sheriff cannot pass the badge to himself`() {
        val sheriff = player("u2", 2).also { it.sheriff = true }
        val other = player("u3", 3)
        val context = ctx(game(VotingSubPhase.BADGE_HANDOVER.name, sheriff = "u2"), sheriff, other)

        val result = votingPipeline.handleBadge(req("u2", ActionType.BADGE_PASS, "u2"), context)

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat(context.game.sheriffUserId).isEqualTo("u2")
    }

    @Test
    fun `handleBadge BADGE_PASS - commits deferred hunter-shot kill on the dying sheriff`() {
        val dyingSheriff = player("u2", 2).also { it.sheriff = true; it.alive = true } // deferred from HUNTER_SHOOT
        val heir = player("u3", 3)
        val context = ctx(
            game(VotingSubPhase.BADGE_HANDOVER.name, sheriff = "u2"),
            dyingSheriff, heir,
        )

        // The discriminator for "commit deferred kill" is the elimination
        // history's hunterShotUserId, which HUNTER_SHOOT wrote before
        // transitioning to BADGE_HANDOVER.
        val history = EliminationHistory(gameId = gameId, dayNumber = 1).also {
            it.hunterShotUserId = "u2"
            it.hunterShotRole = PlayerRole.VILLAGER
        }
        whenever(eliminationHistoryRepository.findByGameIdAndDayNumber(gameId, 1))
            .thenReturn(Optional.of(history))
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "u2")).thenReturn(Optional.of(dyingSheriff))
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "u3")).thenReturn(Optional.of(heir))
        stubLoader(heir) // post-elimination roster (sheriff dead, heir alive)
        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(null)
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }

        val result = votingPipeline.handleBadge(req("u2", ActionType.BADGE_PASS, "u3"), context)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        // Kill committed AFTER the heir is chosen.
        assertThat(dyingSheriff.alive)
            .withFailMessage("BADGE_PASS must commit the deferred kill on the dying sheriff")
            .isFalse()
        assertThat(dyingSheriff.sheriff).isFalse()
        assertThat(heir.sheriff).isTrue()

        val captor = argumentCaptor<Game>()
        verify(gameRepository, atLeastOnce()).save(captor.capture())
        assertThat(captor.allValues).anyMatch {
            it.sheriffUserId == "u3" && it.subPhase == VotingSubPhase.VOTE_RESULT.name
        }
        // PlayerEliminated must now be broadcast for the sheriff.
        val eventCaptor = argumentCaptor<com.werewolf.game.DomainEvent>()
        verify(stompPublisher, atLeastOnce()).broadcastGameAfterCommit(eq(gameId), eventCaptor.capture())
        assertThat(eventCaptor.allValues).anyMatch {
            it is com.werewolf.game.DomainEvent.PlayerEliminated && it.userId == "u2"
        }
    }

    @Test
    fun `handleBadge BADGE_DESTROY - commits deferred hunter-shot kill on the dying sheriff`() {
        val dyingSheriff = player("u2", 2).also { it.sheriff = true; it.alive = true }
        val context = ctx(
            game(VotingSubPhase.BADGE_HANDOVER.name, sheriff = "u2"),
            dyingSheriff,
        )

        val history = EliminationHistory(gameId = gameId, dayNumber = 1).also {
            it.hunterShotUserId = "u2"
            it.hunterShotRole = PlayerRole.VILLAGER
        }
        whenever(eliminationHistoryRepository.findByGameIdAndDayNumber(gameId, 1))
            .thenReturn(Optional.of(history))
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "u2")).thenReturn(Optional.of(dyingSheriff))
        stubLoader()
        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(null)
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }

        val result = votingPipeline.handleBadge(req("u2", ActionType.BADGE_DESTROY), context)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        assertThat(dyingSheriff.alive)
            .withFailMessage("BADGE_DESTROY must also commit the deferred kill")
            .isFalse()
        assertThat(dyingSheriff.sheriff).isFalse()

        val captor = argumentCaptor<Game>()
        verify(gameRepository, atLeastOnce()).save(captor.capture())
        assertThat(captor.allValues).anyMatch {
            it.sheriffUserId == null && it.subPhase == VotingSubPhase.VOTE_RESULT.name
        }
        val eventCaptor = argumentCaptor<com.werewolf.game.DomainEvent>()
        verify(stompPublisher, atLeastOnce()).broadcastGameAfterCommit(eq(gameId), eventCaptor.capture())
        assertThat(eventCaptor.allValues).anyMatch {
            it is com.werewolf.game.DomainEvent.PlayerEliminated && it.userId == "u2"
        }
    }

    @Test
    fun `handleBadge BADGE_PASS - vote-out path (actor already dead) does NOT re-broadcast PlayerEliminated`() {
        // Voted-out sheriff path: the sheriff was killed during revealTally's
        // applyElimination, so alive=false BEFORE BADGE_HANDOVER. handleBadge
        // must not fire a second PlayerEliminated event for them.
        val deadSheriff = player("u2", 2, alive = false).also { it.sheriff = true }
        val heir = player("u3", 3)
        val context = ctx(
            game(VotingSubPhase.BADGE_HANDOVER.name, sheriff = "u2"),
            deadSheriff, heir,
        )

        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "u2")).thenReturn(Optional.of(deadSheriff))
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "u3")).thenReturn(Optional.of(heir))
        stubLoader(heir)
        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(null)
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }

        votingPipeline.handleBadge(req("u2", ActionType.BADGE_PASS, "u3"), context)

        val eventCaptor = argumentCaptor<com.werewolf.game.DomainEvent>()
        verify(stompPublisher, atLeastOnce()).broadcastGameAfterCommit(eq(gameId), eventCaptor.capture())
        assertThat(eventCaptor.allValues).noneMatch {
            it is com.werewolf.game.DomainEvent.PlayerEliminated && it.userId == "u2"
        }
    }

    // ── Night-reveal badge handover path ──────────────────────────────────────

    /**
     * Game state for the night-reveal handover branch: phase=DAY_DISCUSSION,
     * subPhase=DaySubPhase.BADGE_HANDOVER (set by GamePhasePipeline.revealNightResult
     * when sheriff is among pending kills).
     */
    private fun nightRevealGame(sheriff: String) = Game(roomId = 1, hostUserId = hostId).also {
        val f = Game::class.java.getDeclaredField("gameId"); f.isAccessible = true; f.set(it, gameId)
        it.phase = GamePhase.DAY_DISCUSSION
        it.subPhase = DaySubPhase.BADGE_HANDOVER.name
        it.dayNumber = 2
        it.sheriffUserId = sheriff
    }

    @Test
    fun `handleHunterShoot - the morning shot of a night-killed hunter is checked as post-night (no vote yet)`() {
        val hunter = player("h", 1, PlayerRole.HUNTER, alive = false)
        val target = player("u2", 2)
        val g = nightRevealGame(sheriff = "x").also {
            it.subPhase = DaySubPhase.RESULT_REVEALED.name
            it.sheriffUserId = null
            it.pendingShooterUserId = "h"
        }
        val context = GameContext(g, room(), listOf(hunter, target))
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "u2")).thenReturn(Optional.of(target))
        whenever(contextLoader.load(gameId)).thenReturn(GameContext(g, room(), listOf(hunter, target)))
        whenever(dayRevealAdvancer.nextSubPhase(gameId)).thenReturn(DaySubPhase.RESULT_REVEALED)
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }

        votingPipeline.handleHunterShoot(req("h", ActionType.HUNTER_SHOOT, "u2"), context)

        val trigger = argumentCaptor<WinCheckTrigger>()
        verify(winConditionChecker).check(any(), any(), trigger.capture(), any(), any())
        assertThat(trigger.firstValue).isEqualTo(WinCheckTrigger.POST_NIGHT)
    }

    @Test
    fun `handleBadge BADGE_PASS from night-reveal transitions to RESULT_REVEALED and does NOT run afterElimination`() {
        // Night-killed sheriff hands the badge to an heir. Post-handover the
        // game must land on DAY_DISCUSSION/RESULT_REVEALED so the host can run
        // dayAdvance into voting. No elimination happened, so afterElimination
        // (and its win-condition check via contextLoader) must NOT fire.
        val dyingSheriff = player("u2", 2, alive = false).also { it.sheriff = true }
        val heir = player("u3", 3)
        val game = nightRevealGame(sheriff = "u2")
        val context = GameContext(game, room(), listOf(dyingSheriff, heir))

        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "u2")).thenReturn(Optional.of(dyingSheriff))
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "u3")).thenReturn(Optional.of(heir))
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        // Night-reveal handover now defers the next sub-phase to the advancer.
        whenever(dayRevealAdvancer.nextSubPhase(gameId)).thenReturn(DaySubPhase.RESULT_REVEALED)

        val result = makeVotingPipelineWithLog().handleBadge(req("u2", ActionType.BADGE_PASS, "u3"), context)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        assertThat(game.sheriffUserId).isEqualTo("u3")
        assertThat(game.subPhase).isEqualTo(DaySubPhase.RESULT_REVEALED.name)
        assertThat(game.phase).isEqualTo(GamePhase.DAY_DISCUSSION)
        verify(actionLogService).recordBadgeHandover(gameId, game.dayNumber, "u2", "u3")
        // No afterElimination — contextLoader.load must NOT be called.
        verify(contextLoader, never()).load(any())
        verify(winConditionChecker, never()).check(any(), any(), any(), any(), any())
    }

    @Test
    fun `handleBadge BADGE_DESTROY from night-reveal transitions to RESULT_REVEALED with sheriff cleared`() {
        val dyingSheriff = player("u2", 2, alive = false).also { it.sheriff = true }
        val game = nightRevealGame(sheriff = "u2")
        val context = GameContext(game, room(), listOf(dyingSheriff))

        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "u2")).thenReturn(Optional.of(dyingSheriff))
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        whenever(dayRevealAdvancer.nextSubPhase(gameId)).thenReturn(DaySubPhase.RESULT_REVEALED)

        val result = makeVotingPipelineWithLog().handleBadge(req("u2", ActionType.BADGE_DESTROY), context)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        assertThat(game.sheriffUserId).isNull()
        assertThat(game.subPhase).isEqualTo(DaySubPhase.RESULT_REVEALED.name)
        assertThat(game.phase).isEqualTo(GamePhase.DAY_DISCUSSION)
        verify(actionLogService).recordBadgeHandover(gameId, game.dayNumber, "u2", null)
        verify(contextLoader, never()).load(any())
    }

    @Test
    fun `handleBadge rejected when not in any BADGE_HANDOVER sub-phase`() {
        val sheriff = player("u2", 2)
        val game = Game(roomId = 1, hostUserId = hostId).also {
            val f = Game::class.java.getDeclaredField("gameId"); f.isAccessible = true; f.set(it, gameId)
            it.phase = GamePhase.DAY_DISCUSSION
            it.subPhase = DaySubPhase.RESULT_REVEALED.name
            it.sheriffUserId = "u2"
        }
        val context = GameContext(game, room(), listOf(sheriff))

        val result = votingPipeline.handleBadge(req("u2", ActionType.BADGE_PASS, "u3"), context)
        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat((result as GameActionResult.Rejected).reason).contains("BADGE_HANDOVER")
    }

    @Test
    fun `handleHunterShoot - hunter shoots last wolf, game ends with VILLAGER win`() {
        val hunter = player(hostId, 0, PlayerRole.HUNTER, alive = false)
        val wolf = player("wolf", 1, PlayerRole.WEREWOLF)
        val context = ctx(game(VotingSubPhase.VOTE_RESULT.name, shooter = hostId), hunter, wolf)

        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "wolf")).thenReturn(Optional.of(wolf))
        votedOut(hostId)
        // Don't pre-kill wolf here; the handler sets wolf.alive = false before contextLoader.load is called.
        // Since alivePlayers is computed dynamically, afterCtx will correctly exclude wolf at that point.
        val afterCtx = ctx(game(), hunter, wolf)
        whenever(contextLoader.load(gameId)).thenReturn(afterCtx)
        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(WinnerSide.VILLAGER)
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }

        votingPipeline.handleHunterShoot(req(hostId, ActionType.HUNTER_SHOOT, "wolf"), context)

        verify(nightOrchestrator, never()).initNight(any(), any(), anyOrNull(), any())
        val captor = argumentCaptor<Game>()
        verify(gameRepository).save(captor.capture())
        assertThat(captor.firstValue.phase).isEqualTo(GamePhase.GAME_OVER)
        assertThat(captor.firstValue.winner).isEqualTo(WinnerSide.VILLAGER)
        // The hunter-shoot game-over path must also settle rewards.
        verify(rewardSettlementService).settle(gameId, WinnerSide.VILLAGER)
    }

    @Test
    fun `revealTally - last wolf voted out, game ends with VILLAGER win`() {
        val host = player(hostId, 0)
        val lastWolf = player("wolf", 1, PlayerRole.WEREWOLF)
        val villager = player("v1", 2)
        val context = ctx(game(), host, lastWolf, villager)

        val votes = listOf(vote(hostId, "wolf"), vote("v1", "wolf"))
        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumber(gameId, VoteContext.ELIMINATION, 1))
            .thenReturn(votes)
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "wolf")).thenReturn(Optional.of(lastWolf))
        // After wolf elimination: only host and villager alive
        stubLoader(host, villager)
        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(WinnerSide.VILLAGER)

        votingPipeline.revealTally(req(hostId, ActionType.VOTING_REVEAL_TALLY), context)

        verify(nightOrchestrator, never()).initNight(any(), any(), anyOrNull(), any())
        val captor = argumentCaptor<Game>()
        verify(gameRepository, atLeastOnce()).save(captor.capture())
        assertThat(captor.allValues).anyMatch { it.phase == GamePhase.GAME_OVER }
        assertThat(captor.allValues).anyMatch { it.winner == WinnerSide.VILLAGER }
    }

    @Test
    fun `revealTally - day-vote win settles rewards and stamps diedDay on the eliminated wolf`() {
        val host = player(hostId, 0)
        val lastWolf = player("wolf", 1, PlayerRole.WEREWOLF)
        val villager = player("v1", 2)
        val context = ctx(game(), host, lastWolf, villager) // game().dayNumber == 1

        val votes = listOf(vote(hostId, "wolf"), vote("v1", "wolf"))
        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumber(gameId, VoteContext.ELIMINATION, 1))
            .thenReturn(votes)
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "wolf")).thenReturn(Optional.of(lastWolf))
        stubLoader(host, villager)
        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(WinnerSide.VILLAGER)

        votingPipeline.revealTally(req(hostId, ActionType.VOTING_REVEAL_TALLY), context)

        // endGame on the day-vote path invokes settlement exactly once...
        verify(rewardSettlementService).settle(gameId, WinnerSide.VILLAGER)
        // ...and the voted-out wolf is persisted, stamped with the day it died
        // (reward scaling input).
        verify(gamePlayerRepository).save(lastWolf)
        assertThat(lastWolf.alive).isFalse()
        assertThat(lastWolf.diedDay).isEqualTo(1)
    }

    @Test
    fun `handleHunterShoot - a pass is private - nothing is broadcast and the day stays on VOTE_RESULT`() {
        val hunter = player(hostId, 0, PlayerRole.HUNTER, alive = false)
        val context = ctx(game(VotingSubPhase.VOTE_RESULT.name, shooter = hostId), hunter)
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }

        val result = votingPipeline.handleHunterShoot(req(hostId, ActionType.HUNTER_PASS), context)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        assertThat(context.game.pendingShooterUserId).isNull()
        assertThat(context.game.subPhase).isEqualTo(VotingSubPhase.VOTE_RESULT.name)
        verify(stompPublisher, never()).broadcastGameAfterCommit(any(), any())
        verify(stompPublisher, never()).broadcastGame(any(), any())
        verify(nightOrchestrator, never()).initNight(any(), any(), anyOrNull(), any())
        // A second action is rejected: the shot is used up.
        assertThat(votingPipeline.handleHunterShoot(req(hostId, ActionType.HUNTER_PASS), context))
            .isInstanceOf(GameActionResult.Rejected::class.java)
    }

    @Test
    fun `handleHunterShoot - a hunter-sheriff passes during the handover, the handover stays open`() {
        val hunter = player(hostId, 0, PlayerRole.HUNTER, alive = false)
        val context = ctx(game(VotingSubPhase.BADGE_HANDOVER.name, sheriff = hostId, shooter = hostId), hunter)
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }

        votingPipeline.handleHunterShoot(req(hostId, ActionType.HUNTER_PASS), context)

        assertThat(context.game.subPhase).isEqualTo(VotingSubPhase.BADGE_HANDOVER.name)
        assertThat(context.game.pendingShooterUserId).isNull()
    }

    @Test
    fun `handleHunterShoot - no shot outside the post-death sub-phases, even for the pending shooter`() {
        val hunter = player(hostId, 0, PlayerRole.HUNTER, alive = false)
        val context = ctx(game(VotingSubPhase.VOTING.name, shooter = hostId), hunter, player("u2", 2))

        assertThat(votingPipeline.handleHunterShoot(req(hostId, ActionType.HUNTER_SHOOT, "u2"), context))
            .isInstanceOf(GameActionResult.Rejected::class.java)
    }

    // ── BLACK_WOLF_KING + chained shots ───────────────────────────────────────

    @Test
    fun `revealTally - a voted-out BLACK_WOLF_KING gets a private shot`() {
        val host = player(hostId, 0)
        val king = player("k", 1, PlayerRole.BLACK_WOLF_KING)
        val context = ctx(game(), host, king)

        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumber(gameId, VoteContext.ELIMINATION, 1))
            .thenReturn(listOf(vote("u2", "k"), vote("u3", "k")))
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "k")).thenReturn(Optional.of(king))
        stubLoader(host, king)

        votingPipeline.revealTally(req(hostId, ActionType.VOTING_REVEAL_TALLY), context)

        assertThat(context.game.subPhase).isEqualTo(VotingSubPhase.VOTE_RESULT.name)
        assertThat(context.game.pendingShooterUserId).isEqualTo("k")
    }

    @Test
    fun `handleHunterShoot - a living BLACK_WOLF_KING cannot fire during the hunter's shot`() {
        val hunter = player("h", 1, PlayerRole.HUNTER, alive = false)
        val king = player("k", 2, PlayerRole.BLACK_WOLF_KING)
        val context = ctx(game(VotingSubPhase.VOTE_RESULT.name, shooter = "h"), hunter, king, player("v", 3))

        val result = votingPipeline.handleHunterShoot(req("k", ActionType.HUNTER_SHOOT, "v"), context)

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
    }

    @Test
    fun `handleHunterShoot - a hunter dead since an earlier day cannot fire during the BLACK_WOLF_KING's shot`() {
        val hunter = player("h", 1, PlayerRole.HUNTER, alive = false)
        val king = player("k", 2, PlayerRole.BLACK_WOLF_KING, alive = false)
        val context = ctx(game(VotingSubPhase.VOTE_RESULT.name, shooter = "k"), hunter, king, player("v", 3))

        val result = votingPipeline.handleHunterShoot(req("h", ActionType.HUNTER_SHOOT, "v"), context)

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
    }

    @Test
    fun `handleHunterShoot - BLACK_WOLF_KING shoots the hunter - hunter dies at once and becomes the chain shooter`() {
        val king = player("k", 1, PlayerRole.BLACK_WOLF_KING, alive = false)
        val hunter = player("h", 2, PlayerRole.HUNTER)
        val context = ctx(game(VotingSubPhase.VOTE_RESULT.name, shooter = "k"), king, hunter, player("v", 3))
        votedOut("k", PlayerRole.BLACK_WOLF_KING)
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "h")).thenReturn(Optional.of(hunter))
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        stubLoader(king, hunter, player("v", 3))
        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(null)

        val result = votingPipeline.handleHunterShoot(req("k", ActionType.HUNTER_SHOOT, "h"), context)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        assertThat(hunter.alive).isFalse()
        assertThat(context.game.pendingShooterUserId).isEqualTo("h")
        assertThat(context.game.subPhase).isEqualTo(VotingSubPhase.VOTE_RESULT.name)
        verify(nightOrchestrator, never()).initNight(any(), any(), anyOrNull(), any())
    }


    @Test
    fun `handleHunterShoot - a shot at a mechanical wolf that learned HUNTER chains the next shot to it`() {
        val king = player("k", 1, PlayerRole.BLACK_WOLF_KING, alive = false)
        val mech = player("m", 2, PlayerRole.MECHANICAL_WOLF).also { it.learnedRole = PlayerRole.HUNTER }
        val context = ctx(game(VotingSubPhase.VOTE_RESULT.name, shooter = "k"), king, mech, player("v", 3))
        votedOut("k", PlayerRole.BLACK_WOLF_KING)
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "m")).thenReturn(Optional.of(mech))
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        stubLoader(king, mech, player("v", 3))
        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(null)

        votingPipeline.handleHunterShoot(req("k", ActionType.HUNTER_SHOOT, "m"), context)

        assertThat(mech.alive).isFalse()
        assertThat(context.game.pendingShooterUserId).isEqualTo("m")
    }

    @Test
    fun `handleHunterShoot - a shot kills an unrevealed IDIOT (no reveal, only the day vote does that)`() {
        val hunter = player("h", 1, PlayerRole.HUNTER, alive = false)
        val idiot = player("i", 2, PlayerRole.IDIOT)
        val context = ctx(game(VotingSubPhase.VOTE_RESULT.name, shooter = "h"), hunter, idiot, player("v", 3))
        votedOut("h", PlayerRole.HUNTER)
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "i")).thenReturn(Optional.of(idiot))
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        stubLoader(hunter, idiot, player("v", 3))
        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(null)

        val result = votingPipeline.handleHunterShoot(req("h", ActionType.HUNTER_SHOOT, "i"), context)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        assertThat(idiot.alive).isFalse()
        assertThat(idiot.idiotRevealed).isFalse()
    }

    @Test
    fun `handleHunterShoot - the chain shooter fires, the chain clears and the day pauses on VOTE_RESULT`() {
        val king = player("k", 1, PlayerRole.BLACK_WOLF_KING, alive = false)
        val hunter = player("h", 2, PlayerRole.HUNTER, alive = false)
        val villager = player("v", 3)
        val context = ctx(game(VotingSubPhase.VOTE_RESULT.name, shooter = "h"), king, hunter, villager)
        votedOut("k", PlayerRole.BLACK_WOLF_KING)
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "v")).thenReturn(Optional.of(villager))
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        stubLoader(king, hunter, villager)
        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(null)

        // The voted-out king already fired: only the chain shooter may act now.
        assertThat(votingPipeline.handleHunterShoot(req("k", ActionType.HUNTER_SHOOT, "v"), context))
            .isInstanceOf(GameActionResult.Rejected::class.java)

        val result = votingPipeline.handleHunterShoot(req("h", ActionType.HUNTER_SHOOT, "v"), context)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        assertThat(villager.alive).isFalse()
        assertThat(context.game.pendingShooterUserId).isNull()
        assertThat(context.game.subPhase).isEqualTo(VotingSubPhase.VOTE_RESULT.name)
    }

    @Test
    fun `handleHunterShoot - a shooter-role sheriff target dies at once (no deferral) - its shot and the handover are open`() {
        val king = player("k", 1, PlayerRole.BLACK_WOLF_KING, alive = false)
        val hunterSheriff = player("h", 2, PlayerRole.HUNTER).also { it.sheriff = true }
        val context = ctx(game(VotingSubPhase.VOTE_RESULT.name, sheriff = "h", shooter = "k"), king, hunterSheriff, player("v", 3))
        votedOut("k", PlayerRole.BLACK_WOLF_KING)
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "h")).thenReturn(Optional.of(hunterSheriff))
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        stubLoader(king, hunterSheriff, player("v", 3))
        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(null)

        votingPipeline.handleHunterShoot(req("k", ActionType.HUNTER_SHOOT, "h"), context)

        assertThat(hunterSheriff.alive).isFalse()
        assertThat(context.game.pendingShooterUserId).isEqualTo("h")
        assertThat(context.game.subPhase).isEqualTo(VotingSubPhase.BADGE_HANDOVER.name)
    }

    @Test
    fun `handleHunterShoot - the chain shooter shoots a non-shooter sheriff - kill deferred to BADGE_HANDOVER`() {
        val king = player("k", 1, PlayerRole.BLACK_WOLF_KING, alive = false)
        val hunter = player("h", 2, PlayerRole.HUNTER, alive = false)
        val sheriff = player("s", 3).also { it.sheriff = true }
        val context = ctx(
            game(VotingSubPhase.VOTE_RESULT.name, sheriff = "s", shooter = "h"),
            king, hunter, sheriff, player("v", 4),
        )
        val history = votedOut("k", PlayerRole.BLACK_WOLF_KING).also { it.hunterShotUserId = "h" }
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "s")).thenReturn(Optional.of(sheriff))
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }

        votingPipeline.handleHunterShoot(req("h", ActionType.HUNTER_SHOOT, "s"), context)

        assertThat(sheriff.alive).isTrue()
        assertThat(context.game.subPhase).isEqualTo(VotingSubPhase.BADGE_HANDOVER.name)
        assertThat(context.game.pendingShooterUserId).isNull()
        // Latest shot overwrites the day's row: it is the deferred-kill marker handleBadge reads.
        assertThat(history.hunterShotUserId).isEqualTo("s")
    }

    @Test
    fun `handleHunterShoot - a voted-out sheriff BLACK_WOLF_KING's handover stays open after the chain shot`() {
        val kingSheriff = player("k", 1, PlayerRole.BLACK_WOLF_KING, alive = false).also { it.sheriff = true }
        val hunter = player("h", 2, PlayerRole.HUNTER, alive = false)
        val villager = player("v", 3)
        val context = ctx(
            game(VotingSubPhase.BADGE_HANDOVER.name, sheriff = "k", shooter = "h"),
            kingSheriff, hunter, villager, player("v2", 4),
        )
        votedOut("k", PlayerRole.BLACK_WOLF_KING)
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "v")).thenReturn(Optional.of(villager))
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        stubLoader(kingSheriff, hunter, villager, player("v2", 4))
        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(null)

        votingPipeline.handleHunterShoot(req("h", ActionType.HUNTER_SHOOT, "v"), context)

        assertThat(context.game.subPhase).isEqualTo(VotingSubPhase.BADGE_HANDOVER.name)
    }

    @Test
    fun `handleHunterShoot - the chain shooter passes, the chain clears and the day pauses on VOTE_RESULT`() {
        val king = player("k", 1, PlayerRole.BLACK_WOLF_KING, alive = false)
        val hunter = player("h", 2, PlayerRole.HUNTER, alive = false)
        val context = ctx(game(VotingSubPhase.VOTE_RESULT.name, shooter = "h"), king, hunter, player("v", 3))
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }

        votingPipeline.handleHunterShoot(req("h", ActionType.HUNTER_PASS), context)

        assertThat(context.game.pendingShooterUserId).isNull()
        assertThat(context.game.subPhase).isEqualTo(VotingSubPhase.VOTE_RESULT.name)
    }

    @Test
    fun `handleHunterShoot - a shot that decides the game ends it with no chain shot`() {
        val king = player("k", 1, PlayerRole.BLACK_WOLF_KING, alive = false)
        val hunter = player("h", 2, PlayerRole.HUNTER)
        val context = ctx(game(VotingSubPhase.VOTE_RESULT.name, shooter = "k"), king, hunter)
        votedOut("k", PlayerRole.BLACK_WOLF_KING)
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "h")).thenReturn(Optional.of(hunter))
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        stubLoader(king, hunter)
        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(WinnerSide.WEREWOLF)

        votingPipeline.handleHunterShoot(req("k", ActionType.HUNTER_SHOOT, "h"), context)

        assertThat(context.game.pendingShooterUserId).isNull()
        val captor = argumentCaptor<Game>()
        verify(gameRepository, atLeastOnce()).save(captor.capture())
        assertThat(captor.allValues).anyMatch { it.phase == GamePhase.GAME_OVER }
    }

    @Test
    fun `handleHunterShoot - night - a self-knifed BLACK_WOLF_KING shoots the hunter - hunter becomes the chain shooter`() {
        val king = player("k", 1, PlayerRole.BLACK_WOLF_KING, alive = false)
        val hunter = player("h", 2, PlayerRole.HUNTER)
        val g = nightRevealGame(sheriff = "x").also {
            it.subPhase = DaySubPhase.RESULT_REVEALED.name
            it.sheriffUserId = null
            it.pendingShooterUserId = "k"
        }
        val context = GameContext(g, room(), listOf(king, hunter, player("v", 3)))
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "h")).thenReturn(Optional.of(hunter))
        whenever(contextLoader.load(gameId)).thenReturn(context)
        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(null)
        whenever(dayRevealAdvancer.nextSubPhase(gameId)).thenReturn(DaySubPhase.RESULT_REVEALED)
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }

        votingPipeline.handleHunterShoot(req("k", ActionType.HUNTER_SHOOT, "h"), context)

        assertThat(hunter.alive).isFalse()
        assertThat(g.pendingShooterUserId).isEqualTo("h")
        assertThat(g.subPhase).isEqualTo(DaySubPhase.RESULT_REVEALED.name)
    }

    @Test
    fun `handleHunterShoot - night - a shot at a mechanical wolf that learned HUNTER chains the next shot to it`() {
        val king = player("k", 1, PlayerRole.BLACK_WOLF_KING, alive = false)
        val mech = player("m", 2, PlayerRole.MECHANICAL_WOLF).also { it.learnedRole = PlayerRole.HUNTER }
        val g = nightRevealGame(sheriff = "x").also {
            it.subPhase = DaySubPhase.RESULT_REVEALED.name
            it.sheriffUserId = null
            it.pendingShooterUserId = "k"
        }
        val context = GameContext(g, room(), listOf(king, mech, player("v", 3)))
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "m")).thenReturn(Optional.of(mech))
        whenever(contextLoader.load(gameId)).thenReturn(context)
        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(null)
        whenever(dayRevealAdvancer.nextSubPhase(gameId)).thenReturn(DaySubPhase.RESULT_REVEALED)
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }

        votingPipeline.handleHunterShoot(req("k", ActionType.HUNTER_SHOOT, "m"), context)

        assertThat(mech.alive).isFalse()
        assertThat(g.pendingShooterUserId).isEqualTo("m")
    }

    @Test
    fun `handleHunterShoot - night - after the first shot only the chain shooter may act`() {
        val king = player("k", 1, PlayerRole.BLACK_WOLF_KING, alive = false)
        val hunter = player("h", 2, PlayerRole.HUNTER, alive = false)
        val g = nightRevealGame(sheriff = "x").also {
            it.subPhase = DaySubPhase.RESULT_REVEALED.name
            it.sheriffUserId = null
            it.pendingShooterUserId = "h"
        }
        val context = GameContext(g, room(), listOf(king, hunter, player("v", 3)))

        val result = votingPipeline.handleHunterShoot(req("k", ActionType.HUNTER_SHOOT, "v"), context)

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
    }

    // ── handleBadge ───────────────────────────────────────────────────────────

    @Test
    fun `handleBadge - sheriff passes badge to living player, badge transferred and transitions to VOTE_RESULT`() {
        val sheriff = player(hostId, 0)
        val newSheriff = player("u2", 2)
        val context = ctx(game(VotingSubPhase.BADGE_HANDOVER.name, sheriff = hostId), sheriff, newSheriff)

        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, hostId)).thenReturn(Optional.of(sheriff))
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "u2")).thenReturn(Optional.of(newSheriff))
        stubLoader(sheriff, newSheriff)
        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(null)

        val result = votingPipeline.handleBadge(req(hostId, ActionType.BADGE_PASS, "u2"), context)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        val gameCaptor = argumentCaptor<Game>()
        verify(gameRepository).save(gameCaptor.capture())
        assertThat(gameCaptor.firstValue.sheriffUserId).isEqualTo("u2")
        // Bug fix: after badge handover, phase should transition to VOTE_RESULT
        assertThat(gameCaptor.firstValue.subPhase).isEqualTo(VotingSubPhase.VOTE_RESULT.name)
    }

    @Test
    fun `handleBadge - sheriff destroys badge, sheriffUserId becomes null and transitions to VOTE_RESULT`() {
        val sheriff = player(hostId, 0)
        val context = ctx(game(VotingSubPhase.BADGE_HANDOVER.name, sheriff = hostId), sheriff)

        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, hostId)).thenReturn(Optional.of(sheriff))
        stubLoader(sheriff)
        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(null)

        val result = votingPipeline.handleBadge(req(hostId, ActionType.BADGE_DESTROY), context)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        val gameCaptor = argumentCaptor<Game>()
        verify(gameRepository).save(gameCaptor.capture())
        assertThat(gameCaptor.firstValue.sheriffUserId).isNull()
        // Bug fix: after badge destruction, phase should transition to VOTE_RESULT
        assertThat(gameCaptor.firstValue.subPhase).isEqualTo(VotingSubPhase.VOTE_RESULT.name)
    }

    // ── Idiot interception ────────────────────────────────────────────────────

    @Test
    fun `revealTally - unrevealed Idiot voted out, survives with canVote=false and idiotRevealed=true`() {
        val host = player(hostId, 0)
        val idiot = player("u1", 1, PlayerRole.IDIOT)
        val wolf = player("u2", 2, PlayerRole.WEREWOLF)
        val context = ctx(game(), host, idiot, wolf)

        val votes = listOf(vote("u2", "u1"), vote("u3", "u1"))
        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumber(gameId, VoteContext.ELIMINATION, 1))
            .thenReturn(votes)
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "u1")).thenReturn(Optional.of(idiot))
        stubLoader(host, idiot, wolf) // everyone still alive (idiot survives)
        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(null)

        votingPipeline.revealTally(req(hostId, ActionType.VOTING_REVEAL_TALLY), context)

        assertThat(idiot.alive).isTrue()          // survived
        assertThat(idiot.canVote).isFalse()        // lost vote
        assertThat(idiot.idiotRevealed).isTrue()   // revealed
        verify(gamePlayerRepository).save(idiot)
    }

    @Test
    fun `idiot reveal writes no elimination_history`() {
        // The gravekeeper reads elimination_history: a revealed idiot is not a vote-out (G2).
        val host = player(hostId, 0)
        val idiot = player("u1", 1, PlayerRole.IDIOT)
        val wolf = player("u2", 2, PlayerRole.WEREWOLF)
        val context = ctx(game(), host, idiot, wolf)
        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumber(gameId, VoteContext.ELIMINATION, 1))
            .thenReturn(listOf(vote("u2", "u1"), vote("u3", "u1")))
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "u1")).thenReturn(Optional.of(idiot))
        stubLoader(host, idiot, wolf)
        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(null)

        votingPipeline.revealTally(req(hostId, ActionType.VOTING_REVEAL_TALLY), context)

        assertThat(idiot.idiotRevealed).isTrue()
        verify(eliminationHistoryRepository, never()).save(any<EliminationHistory>())
    }

    @Test
    fun `revealTally - already-revealed Idiot voted out again, eliminated normally`() {
        val host = player(hostId, 0)
        val idiot = player("u1", 1, PlayerRole.IDIOT).also { it.canVote = false; it.idiotRevealed = true }
        val context = ctx(game(), host, idiot)

        val votes = listOf(vote("u2", "u1"), vote("u3", "u1"))
        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumber(gameId, VoteContext.ELIMINATION, 1))
            .thenReturn(votes)
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "u1")).thenReturn(Optional.of(idiot))
        stubLoader(host) // after kill: only host alive
        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(null)

        votingPipeline.revealTally(req(hostId, ActionType.VOTING_REVEAL_TALLY), context)

        assertThat(idiot.alive).isFalse() // eliminated this time
        verify(gamePlayerRepository).save(idiot)
    }

    @Test
    fun `submitVote - revealed Idiot with canVote=false cannot vote, gets Rejected`() {
        val idiot = player(hostId, 0, PlayerRole.IDIOT).also { it.canVote = false; it.idiotRevealed = true }
        val context = ctx(game(), idiot)

        val result = votingPipeline.submitVote(req(hostId, ActionType.SUBMIT_VOTE, "u2"), context)

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        val rejected = result as GameActionResult.Rejected
        assertThat(rejected.reason).contains("voting right")
    }

    @Test
    fun `revealTally - unrevealed Idiot sheriff voted out, survives and keeps sheriff badge`() {
        val host = player(hostId, 0)
        val idiot = player("u1", 1, PlayerRole.IDIOT).also { it.sheriff = true }
        val wolf = player("u2", 2, PlayerRole.WEREWOLF)
        val context = ctx(game(), host, idiot, wolf)

        val votes = listOf(vote("u2", "u1"), vote("u3", "u1"))
        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumber(gameId, VoteContext.ELIMINATION, 1))
            .thenReturn(votes)
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "u1")).thenReturn(Optional.of(idiot))
        stubLoader(host, idiot, wolf) // everyone still alive (idiot survives)
        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(null)

        votingPipeline.revealTally(req(hostId, ActionType.VOTING_REVEAL_TALLY), context)

        // Idiot survives and keeps sheriff badge
        assertThat(idiot.alive).isTrue()
        assertThat(idiot.sheriff).isTrue()
        assertThat(idiot.canVote).isFalse()
        assertThat(idiot.idiotRevealed).isTrue()
        verify(gamePlayerRepository).save(idiot)
    }

    @Test
    fun `handleBadge - revealed Idiot sheriff can pass badge despite canVote=false`() {
        val host = player(hostId, 0)
        val idiot = player("u1", 1, PlayerRole.IDIOT).also {
            it.sheriff = true
            it.canVote = false
            it.idiotRevealed = true
            it.alive = true
        }
        val target = player("u2", 2, PlayerRole.VILLAGER)
        // Create game with idiot as sheriff
        val gameWithSheriff = game(VotingSubPhase.BADGE_HANDOVER.name, "u1")
        val context = ctx(gameWithSheriff, host, idiot, target)

        // Idiot sheriff is passing badge - use idiot's userId as actor
        val req = req("u1", ActionType.BADGE_PASS, "u2")

        // Mock game player repository to return players
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "u1")).thenReturn(Optional.of(idiot))
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "u2")).thenReturn(Optional.of(target))
        whenever(gamePlayerRepository.save(any<GamePlayer>())).thenAnswer { it.arguments[0] }
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        stubLoader(host, idiot, target)
        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(null)

        val result = votingPipeline.handleBadge(req, context)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        // Idiot loses sheriff badge but stays alive
        assertThat(idiot.sheriff).isFalse()
        assertThat(idiot.alive).isTrue()
        assertThat(idiot.canVote).isFalse()  // still can't vote
        assertThat(idiot.idiotRevealed).isTrue()  // still revealed
        // Target gets sheriff badge
        assertThat(target.sheriff).isTrue()
    }

    @Test
    fun `submitVote - success, vote saved and broadcast`() {
        val voter = player(hostId, 0)
        val target = player("u2", 2)
        val context = ctx(game(), voter, target)

        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumber(gameId, VoteContext.ELIMINATION, 1))
            .thenReturn(emptyList())
        whenever(voteRepository.save(any<Vote>())).thenAnswer { it.arguments[0] }

        val result = votingPipeline.submitVote(req(hostId, ActionType.SUBMIT_VOTE, "u2"), context)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        verify(voteRepository).save(any<Vote>())
        verify(stompPublisher, atLeastOnce()).broadcastGameAfterCommit(eq(gameId), any())
    }

    // ── submitVote — sheriff weight snapshot ──────────────────────────────────
    // The 1.5x weight is frozen onto the vote when it is cast (whoever holds the
    // badge at that moment), so a later badge handover cannot re-weight it.

    /** Submits a vote from [actorId] for u2 and returns the Vote that was saved. */
    private fun savedVote(actorId: String, game: Game, vararg players: GamePlayer): Vote {
        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumber(gameId, VoteContext.ELIMINATION, game.dayNumber))
            .thenReturn(emptyList())
        whenever(voteRepository.save(any<Vote>())).thenAnswer { it.arguments[0] }

        val result = votingPipeline.submitVote(req(actorId, ActionType.SUBMIT_VOTE, "u2"), ctx(game, *players))

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        val saved = argumentCaptor<Vote>()
        verify(voteRepository).save(saved.capture())
        return saved.firstValue
    }

    @Test
    fun `submitVote - the sheriff's vote is saved as a sheriff vote`() {
        val vote = savedVote(hostId, game(sheriff = hostId), player(hostId, 0), player("u2", 2))
        assertThat(vote.sheriffVote).isTrue()
    }

    @Test
    fun `submitVote - a non-sheriff's vote is not a sheriff vote`() {
        val vote = savedVote("u1", game(sheriff = hostId), player(hostId, 0), player("u1", 1), player("u2", 2))
        assertThat(vote.sheriffVote).isFalse()
    }

    @Test
    fun `submitVote - with no sheriff (badge destroyed) no vote is a sheriff vote`() {
        val vote = savedVote(hostId, game(sheriff = null), player(hostId, 0), player("u2", 2))
        assertThat(vote.sheriffVote).isFalse()
    }

    @Test
    fun `submitVote - the sheriff re-casting in RE_VOTING is saved as a sheriff vote`() {
        val vote = savedVote(
            hostId, game(VotingSubPhase.RE_VOTING.name, sheriff = hostId), player(hostId, 0), player("u2", 2),
        )
        assertThat(vote.sheriffVote).isTrue()
    }

    @Test
    fun `submitVote - rejected when actor is dead`() {
        val deadVoter = player(hostId, 0).also { it.alive = false }
        val context = ctx(game(), deadVoter)

        val result = votingPipeline.submitVote(req(hostId, ActionType.SUBMIT_VOTE, "u2"), context)

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat((result as GameActionResult.Rejected).reason).contains("Dead")
    }

    @Test
    fun `submitVote - rejected when actor already voted this round`() {
        val voter = player(hostId, 0)
        val context = ctx(game(), voter)

        // Voter already has a vote this round
        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumber(gameId, VoteContext.ELIMINATION, 1))
            .thenReturn(listOf(vote(hostId, "u2")))

        val result = votingPipeline.submitVote(req(hostId, ActionType.SUBMIT_VOTE, "u2"), context)

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat((result as GameActionResult.Rejected).reason).contains("voted")
    }

    @Test
    fun `submitVote - rejected when not in VOTING sub-phase`() {
        val voter = player(hostId, 0)
        val context = ctx(game(VotingSubPhase.VOTE_RESULT.name), voter)

        val result = votingPipeline.submitVote(req(hostId, ActionType.SUBMIT_VOTE, "u2"), context)

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
    }

    @Test
    fun `submitVote - rejected when target is dead`() {
        val voter = player(hostId, 0)
        val deadTarget = player("u2", 2).also { it.alive = false }
        val context = ctx(game(), voter, deadTarget)

        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumber(gameId, VoteContext.ELIMINATION, 1))
            .thenReturn(emptyList())

        val result = votingPipeline.submitVote(req(hostId, ActionType.SUBMIT_VOTE, "u2"), context)

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat((result as GameActionResult.Rejected).reason).contains("not found or dead")
    }

    // ── unvote ────────────────────────────────────────────────────────────────

    @Test
    fun `unvote - rejected when not in VOTING phase`() {
        val voter = player(hostId, 0)
        val game = game().also { it.phase = GamePhase.DAY_DISCUSSION }
        val context = ctx(game, voter)

        val result = votingPipeline.unvote(req(hostId, ActionType.VOTING_UNVOTE), context)

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat((result as GameActionResult.Rejected).reason).contains("Not in voting phase")
    }

    @Test
    fun `unvote - rejected when sub-phase is VOTE_RESULT`() {
        val voter = player(hostId, 0)
        val context = ctx(game(VotingSubPhase.VOTE_RESULT.name), voter)

        val result = votingPipeline.unvote(req(hostId, ActionType.VOTING_UNVOTE), context)

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat((result as GameActionResult.Rejected).reason).contains("Voting is not open")
    }

    @Test
    fun `unvote - rejected when player has no vote to retract`() {
        val voter = player(hostId, 0)
        val context = ctx(game(), voter)

        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumber(gameId, VoteContext.ELIMINATION, 1))
            .thenReturn(emptyList())

        val result = votingPipeline.unvote(req(hostId, ActionType.VOTING_UNVOTE), context)

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat((result as GameActionResult.Rejected).reason).contains("No vote to retract")
    }

    @Test
    fun `unvote - success, vote deleted from DB and broadcast sent`() {
        val voter = player(hostId, 0)
        val context = ctx(game(), voter)

        val existingVote = vote(hostId, "u2")
        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumber(gameId, VoteContext.ELIMINATION, 1))
            .thenReturn(listOf(existingVote))

        val result = votingPipeline.unvote(req(hostId, ActionType.VOTING_UNVOTE), context)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        verify(voteRepository).delete(existingVote)
        verify(stompPublisher).broadcastGameAfterCommit(eq(gameId), any())
    }

    @Test
    fun `unvote - works in RE_VOTING sub-phase`() {
        val voter = player(hostId, 0)
        val context = ctx(game(VotingSubPhase.RE_VOTING.name), voter)

        val existingVote = vote(hostId, "u2")
        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumber(gameId, VoteContext.ELIMINATION, 1))
            .thenReturn(listOf(existingVote))

        val result = votingPipeline.unvote(req(hostId, ActionType.VOTING_UNVOTE), context)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        verify(voteRepository).delete(existingVote)
    }

    // ── continueToNight ──────────────────────────────────────────────────────

    @Test
    fun `continueToNight - rejected when actor is not host`() {
        val context = ctx(game(VotingSubPhase.VOTE_RESULT.name))

        val result = votingPipeline.continueToNight(req("guest:001", ActionType.VOTING_CONTINUE), context)

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat((result as GameActionResult.Rejected).reason).contains("Only host")
    }

    @Test
    fun `continueToNight - rejected when in DAY_DISCUSSION without daySkipVoting`() {
        val game = game().also { it.phase = GamePhase.DAY_DISCUSSION; it.daySkipVoting = false }
        val context = ctx(game)

        val result = votingPipeline.continueToNight(req(hostId, ActionType.VOTING_CONTINUE), context)

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        // daySkipVoting is false so voting was not skipped — cannot advance to night
        assertThat((result as GameActionResult.Rejected).reason).contains("skipped")
    }

    @Test
    fun `continueToNight - rejected when in an unrelated phase (NIGHT)`() {
        val g = Game(roomId = 1, hostUserId = hostId).also {
            val f = Game::class.java.getDeclaredField("gameId"); f.isAccessible = true; f.set(it, gameId)
            it.phase = GamePhase.NIGHT
        }
        val context = ctx(g)

        val result = votingPipeline.continueToNight(req(hostId, ActionType.VOTING_CONTINUE), context)

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat((result as GameActionResult.Rejected).reason).contains("Not in voting phase")
    }

    @Test
    fun `continueToNight - rejected when sub-phase is not VOTE_RESULT`() {
        val context = ctx(game(VotingSubPhase.VOTING.name))

        val result = votingPipeline.continueToNight(req(hostId, ActionType.VOTING_CONTINUE), context)

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat((result as GameActionResult.Rejected).reason).contains("VOTE_RESULT")
    }

    @Test
    fun `continueToNight - success, initiates night with correct day number`() {
        val context = ctx(game(VotingSubPhase.VOTE_RESULT.name))

        val result = votingPipeline.continueToNight(req(hostId, ActionType.VOTING_CONTINUE), context)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        // dayNumber is 1, so next night should be day 2
        verify(nightOrchestrator).initNight(eq(gameId), eq(2), anyOrNull(), any())
    }

    // ── continueToNight skip-voting path (wolf self-destruct) ──────────────────

    @Test
    fun `continueToNight - rejected while the night result is still hidden`() {
        val g = Game(roomId = 1, hostUserId = hostId).also {
            val f = Game::class.java.getDeclaredField("gameId"); f.isAccessible = true; f.set(it, gameId)
            it.phase = GamePhase.DAY_DISCUSSION
            it.subPhase = DaySubPhase.RESULT_HIDDEN.name
            it.dayNumber = 1
            it.daySkipVoting = true
        }

        val result = votingPipeline.continueToNight(req(hostId, ActionType.VOTING_CONTINUE), ctx(g))

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        verify(nightOrchestrator, never()).initNight(any(), any(), anyOrNull(), any())
    }

    @Test
    fun `continueToNight - DAY_DISCUSSION with daySkipVoting true succeeds and calls goToNight`() {
        val g = Game(roomId = 1, hostUserId = hostId).also {
            val f = Game::class.java.getDeclaredField("gameId"); f.isAccessible = true; f.set(it, gameId)
            it.phase = GamePhase.DAY_DISCUSSION
            it.subPhase = DaySubPhase.RESULT_REVEALED.name
            it.dayNumber = 1
            it.daySkipVoting = true
        }
        val context = ctx(g)

        val result = votingPipeline.continueToNight(req(hostId, ActionType.VOTING_CONTINUE), context)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        verify(nightOrchestrator).initNight(eq(gameId), eq(2), anyOrNull(), any())
    }

    @Test
    fun `continueToNight - DAY_DISCUSSION with daySkipVoting false is rejected`() {
        val g = Game(roomId = 1, hostUserId = hostId).also {
            val f = Game::class.java.getDeclaredField("gameId"); f.isAccessible = true; f.set(it, gameId)
            it.phase = GamePhase.DAY_DISCUSSION
            it.subPhase = DaySubPhase.RESULT_REVEALED.name
            it.dayNumber = 1
            it.daySkipVoting = false
        }
        val context = ctx(g)

        val result = votingPipeline.continueToNight(req(hostId, ActionType.VOTING_CONTINUE), context)

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat((result as GameActionResult.Rejected).reason).contains("skipped")
    }

    // ── WinConditionMode ──────────────────────────────────────────────────────

    @Test
    fun `WinConditionChecker CLASSIC - wolves win when every god is dead`() {
        val checker = WinConditionChecker()
        val wolf1 = player("w1", 1, PlayerRole.WEREWOLF)
        val wolf2 = player("w2", 2, PlayerRole.WEREWOLF)
        val villager = player("v1", 3)
        val deadSeer = player("s1", 4, PlayerRole.SEER).also { it.alive = false }

        val result = checker.check(
            alivePlayers = listOf(wolf1, wolf2, villager),
            mode = WinConditionMode.CLASSIC,
            trigger = WinCheckTrigger.POST_VOTE,
            counterplay = HardModeCounterplay(false, false, false),
            roster = listOf(wolf1, wolf2, villager, deadSeer),
        )
        assertThat(result).isEqualTo(WinnerSide.WEREWOLF)
    }

    @Test
    fun `WinConditionChecker CLASSIC - wolves do not win when outnumbered by others`() {
        val checker = WinConditionChecker()
        val wolf = player("w1", 1, PlayerRole.WEREWOLF)
        val v1 = player("v1", 2)
        val v2 = player("v2", 3)

        val result = checker.check(
            alivePlayers = listOf(wolf, v1, v2),
            mode = WinConditionMode.CLASSIC,
            trigger = WinCheckTrigger.POST_VOTE,
            counterplay = HardModeCounterplay(false, false, false),
            roster = listOf(wolf, v1, v2),
        )
        assertThat(result).isNull()
    }

    @Test
    fun `WinConditionChecker HARD_MODE POST_NIGHT - logical branch suppressed while humans remain`() {
        // Post-night the logical branch never fires, so a state that would win post-vote
        // stays at null post-night. This invariant protects mid-game night transitions.
        val checker = WinConditionChecker()
        val wolf1 = player("w1", 1, PlayerRole.WEREWOLF)
        val wolf2 = player("w2", 2, PlayerRole.WEREWOLF)
        val villager = player("v1", 3)

        val result = checker.check(
            alivePlayers = listOf(wolf1, wolf2, villager),
            mode = WinConditionMode.HARD_MODE,
            trigger = WinCheckTrigger.POST_NIGHT,
            counterplay = HardModeCounterplay(false, false, false),
            roster = listOf(wolf1, wolf2, villager),
        )
        assertThat(result).isNull()
    }

    @Test
    fun `WinConditionChecker HARD_MODE POST_VOTE - logical branch fires at parity with no counterplay`() {
        // Same 2W+1V board as above but POST_VOTE — logical win should fire.
        val checker = WinConditionChecker()
        val wolf1 = player("w1", 1, PlayerRole.WEREWOLF)
        val wolf2 = player("w2", 2, PlayerRole.WEREWOLF)
        val villager = player("v1", 3)

        val result = checker.check(
            alivePlayers = listOf(wolf1, wolf2, villager),
            mode = WinConditionMode.HARD_MODE,
            trigger = WinCheckTrigger.POST_VOTE,
            counterplay = HardModeCounterplay(false, false, false),
            roster = listOf(wolf1, wolf2, villager),
        )
        assertThat(result).isEqualTo(WinnerSide.WEREWOLF)
    }

    @Test
    fun `WinConditionChecker HARD_MODE - literal win when all non-wolves eliminated`() {
        val checker = WinConditionChecker()
        val wolf1 = player("w1", 1, PlayerRole.WEREWOLF)
        val wolf2 = player("w2", 2, PlayerRole.WEREWOLF)

        val result = checker.check(
            alivePlayers = listOf(wolf1, wolf2),
            mode = WinConditionMode.HARD_MODE,
            trigger = WinCheckTrigger.POST_VOTE,
            counterplay = HardModeCounterplay(false, false, false),
            roster = listOf(wolf1, wolf2),
        )
        assertThat(result).isEqualTo(WinnerSide.WEREWOLF)
    }

    // ── Action log recording ─────────────────────────────────────────────────

    @Mock lateinit var actionLogService: com.werewolf.service.ActionLogService

    private fun makeVotingPipelineWithLog(handlers: List<RoleHandler> = emptyList()) = VotingPipeline(
        handlers = handlers,
        voteRepository = voteRepository,
        gameRepository = gameRepository,
        gamePlayerRepository = gamePlayerRepository,
        eliminationHistoryRepository = eliminationHistoryRepository,
        winConditionChecker = winConditionChecker,
        stompPublisher = stompPublisher,
        contextLoader = contextLoader,
        nightOrchestrator = nightOrchestrator,
        actionLogService = actionLogService,
        hostTimerService = mock(),
        dayRevealAdvancer = dayRevealAdvancer,
        rewardSettlementService = mock(),
        charmDeathService = charmDeathService,
    )

    @Test
    fun `revealTally - records VOTE_RESULT when a player is eliminated`() {
        val target = player("u1", 1, PlayerRole.VILLAGER)
        val context = GameContext(game(VotingSubPhase.VOTING.name), room(), listOf(player(hostId, 0), target))
        val votes = listOf(vote("u2", "u1"), vote("u3", "u1"))
        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumber(gameId, VoteContext.ELIMINATION, 1))
            .thenReturn(votes)
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "u1")).thenReturn(Optional.of(target))
        whenever(gamePlayerRepository.save(any<GamePlayer>())).thenAnswer { it.arguments[0] }
        whenever(eliminationHistoryRepository.save(any<EliminationHistory>())).thenAnswer { it.arguments[0] }
        whenever(contextLoader.load(gameId)).thenReturn(context)
        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(null)

        makeVotingPipelineWithLog().revealTally(req(hostId, ActionType.VOTING_REVEAL_TALLY), context)

        verify(actionLogService).recordVoteResult(
            eq(gameId), eq(1), any(), any(), isNull(), eq("u1"), eq(false)
        )
    }

    @Test
    fun `revealTally - a first-round tie is logged as followed by a re-vote, a re-vote tie is not`() {
        val context = ctx(game(), player(hostId, 0), player("u1", 1), player("u2", 2), player("u3", 3))
        val tied = listOf(vote(hostId, "u1"), vote("u3", "u2"))
        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumber(gameId, VoteContext.ELIMINATION, 1)).thenReturn(tied)
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        val pipeline = makeVotingPipelineWithLog()

        pipeline.revealTally(req(hostId, ActionType.VOTING_REVEAL_TALLY), context)
        verify(actionLogService).recordVoteResult(eq(gameId), eq(1), eq(tied), any(), isNull(), isNull(), eq(true))

        context.game.subPhase = VotingSubPhase.RE_VOTING.name
        pipeline.revealTally(req(hostId, ActionType.VOTING_REVEAL_TALLY), context)
        verify(actionLogService).recordVoteResult(eq(gameId), eq(1), eq(tied), any(), isNull(), isNull(), eq(false))
    }

    @Test
    fun `handleHunterShoot - records HUNTER_SHOT when hunter shoots`() {
        val hunter = player("hunter1", 1, PlayerRole.HUNTER).also { it.alive = false }
        val target = player("u1", 2, PlayerRole.VILLAGER)
        val context = GameContext(
            game(VotingSubPhase.VOTE_RESULT.name, shooter = "hunter1"), room(), listOf(player(hostId, 0), hunter, target)
        )
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "u1")).thenReturn(Optional.of(target))
        whenever(gamePlayerRepository.save(any<GamePlayer>())).thenAnswer { it.arguments[0] }
        votedOut("hunter1")
        whenever(contextLoader.load(gameId)).thenReturn(context)
        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(null)

        val req = GameActionRequest(gameId = gameId, actorUserId = "hunter1", actionType = ActionType.HUNTER_SHOOT, targetUserId = "u1")
        makeVotingPipelineWithLog().handleHunterShoot(req, context)

        verify(actionLogService).recordHunterShot(gameId, 1, "hunter1", "u1")
    }

    @Test
    fun `revealTally - records IDIOT_REVEAL when idiot survives first elimination`() {
        val idiot = player("u1", 1, PlayerRole.IDIOT)
        val context = GameContext(game(VotingSubPhase.VOTING.name), room(), listOf(player(hostId, 0), idiot))
        val votes = listOf(vote("u2", "u1"), vote("u3", "u1"))
        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumber(gameId, VoteContext.ELIMINATION, 1))
            .thenReturn(votes)
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "u1")).thenReturn(Optional.of(idiot))
        whenever(gamePlayerRepository.save(any<GamePlayer>())).thenAnswer { it.arguments[0] }
        whenever(contextLoader.load(gameId)).thenReturn(context)
        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(null)

        makeVotingPipelineWithLog().revealTally(req(hostId, ActionType.VOTING_REVEAL_TALLY), context)

        verify(actionLogService).recordIdiotReveal(gameId, 1, "u1")
    }

    // ── 狼美人 殉情 on every day exit (X2–X5) ───────────────────────────────────

    private fun beauty(alive: Boolean = true) = player("wb", 5, PlayerRole.WOLF_BEAUTY, alive)

    /**
     * [outId]'s exit takes [victim] along. The real service kills the victim; [kill] = false
     * leaves the context row alive, to prove the caller does not rely on it.
     */
    private fun stubCharm(outId: String, victim: GamePlayer, winner: WinnerSide? = null, kill: Boolean = true) {
        whenever(charmDeathService.onDayExit(any(), eq(outId))).thenAnswer {
            if (kill) victim.alive = false
            CharmOutcome(victim.userId, winner)
        }
    }

    private fun voteOut(target: String) {
        whenever(voteRepository.findByGameIdAndVoteContextAndDayNumber(gameId, VoteContext.ELIMINATION, 1))
            .thenReturn(listOf(vote(hostId, target), vote("u3", target)))
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
    }

    @Test
    fun `X2 - a voted-out WOLF_BEAUTY takes its charmed hunter, who gets no history row and no shot`() {
        val host = player(hostId, 0)
        val wb = beauty()
        val hunter = player("u1", 1, PlayerRole.HUNTER)
        val wolf = player("u2", 2, PlayerRole.WEREWOLF)
        val context = ctx(game(), host, wb, hunter, wolf)
        voteOut("wb")
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "wb")).thenReturn(Optional.of(wb))
        stubCharm("wb", hunter)
        stubLoader(host, wb, hunter, wolf)

        votingPipeline.revealTally(req(hostId, ActionType.VOTING_REVEAL_TALLY), context)

        assertThat(wb.alive).isFalse()
        assertThat(hunter.alive).isFalse()
        val history = argumentCaptor<EliminationHistory>()
        verify(eliminationHistoryRepository).save(history.capture())
        assertThat(history.allValues.map { it.eliminatedUserId }).containsExactly("wb")
        assertThat(context.game.pendingShooterUserId).isNull()
        assertThat(context.game.subPhase).isEqualTo(VotingSubPhase.VOTE_RESULT.name)
    }

    @Test
    fun `X2 - the charmed player is the sheriff - the day goes to BADGE_HANDOVER`() {
        val host = player(hostId, 0)
        val wb = beauty()
        val sheriff = player("u1", 1).also { it.sheriff = true }
        val wolf = player("u2", 2, PlayerRole.WEREWOLF)
        val context = ctx(game(sheriff = "u1"), host, wb, sheriff, wolf)
        voteOut("wb")
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "wb")).thenReturn(Optional.of(wb))
        stubCharm("wb", sheriff)
        stubLoader(host, wb, sheriff, wolf)

        votingPipeline.revealTally(req(hostId, ActionType.VOTING_REVEAL_TALLY), context)

        assertThat(context.game.subPhase).isEqualTo(VotingSubPhase.BADGE_HANDOVER.name)
    }

    @Test
    fun `X2 W15 - a last-wolf WOLF_BEAUTY whose charm takes the last god wins for the wolves, no handover`() {
        val host = player(hostId, 0)
        val wb = beauty()
        val seerSheriff = player("u1", 1, PlayerRole.SEER).also { it.sheriff = true }
        val context = ctx(game(sheriff = "u1"), host, wb, seerSheriff)
        voteOut("wb")
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "wb")).thenReturn(Optional.of(wb))
        stubCharm("wb", seerSheriff, WinnerSide.WEREWOLF)

        votingPipeline.revealTally(req(hostId, ActionType.VOTING_REVEAL_TALLY), context)

        assertThat(context.game.phase).isEqualTo(GamePhase.GAME_OVER)
        assertThat(context.game.winner).isEqualTo(WinnerSide.WEREWOLF)
        assertThat(context.game.subPhase).isNotEqualTo(VotingSubPhase.BADGE_HANDOVER.name)
        assertThat(wb.alive).isFalse()
        verify(winConditionChecker, never()).check(any(), any(), any(), any(), any())
        verify(rewardSettlementService).settle(gameId, WinnerSide.WEREWOLF)
    }

    @Test
    fun `X3 - a hunter shoots the WOLF_BEAUTY - the charmed sheriff dies and hands over the badge`() {
        val hunter = player(hostId, 0, PlayerRole.HUNTER, alive = false)
        val wb = beauty()
        val sheriff = player("u2", 2).also { it.sheriff = true }
        val wolf = player("u3", 3, PlayerRole.WEREWOLF)
        val context = ctx(game(VotingSubPhase.VOTE_RESULT.name, sheriff = "u2", shooter = hostId), hunter, wb, sheriff, wolf)
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "wb")).thenReturn(Optional.of(wb))
        votedOut(hostId)
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        stubCharm("wb", sheriff)
        stubLoader(hunter, wb, sheriff, wolf)

        votingPipeline.handleHunterShoot(req(hostId, ActionType.HUNTER_SHOOT, "wb"), context)

        assertThat(wb.alive).isFalse()
        assertThat(sheriff.alive).isFalse()
        assertThat(context.game.subPhase).isEqualTo(VotingSubPhase.BADGE_HANDOVER.name)
    }

    @Test
    fun `X4 Q10 - a shot WOLF_BEAUTY sheriff - the charmed player dies at the shot, then the handover`() {
        val hunter = player(hostId, 0, PlayerRole.HUNTER, alive = false)
        val wb = beauty().also { it.sheriff = true }
        val seer = player("u2", 2, PlayerRole.SEER)
        val wolf = player("u3", 3, PlayerRole.WEREWOLF)
        val villager = player("u4", 4)
        val context = ctx(game(VotingSubPhase.VOTE_RESULT.name, sheriff = "wb", shooter = hostId), hunter, wb, seer, wolf, villager)
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "wb")).thenReturn(Optional.of(wb))
        votedOut(hostId)
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        stubCharm("wb", seer, kill = false)

        votingPipeline.handleHunterShoot(req(hostId, ActionType.HUNTER_SHOOT, "wb"), context)

        verify(charmDeathService).onDayExit(any(), eq("wb"))
        assertThat(context.game.subPhase).isEqualTo(VotingSubPhase.BADGE_HANDOVER.name)
        assertThat(wb.alive).describedAs("the sheriff's own death still waits for the handover").isTrue()
        // The projection leaves out both, even though the context row of the victim was loaded alive.
        val alive = argumentCaptor<List<GamePlayer>>()
        verify(winConditionChecker).check(alive.capture(), any(), any(), any(), any())
        assertThat(alive.firstValue.map { it.userId }).containsExactlyInAnyOrder("u3", "u4")
    }

    @Test
    fun `X4 Q10 - the shot WOLF_BEAUTY sheriff cannot pass the badge to the dead charmed player`() {
        val wb = beauty().also { it.sheriff = true }
        val seer = player("u2", 2, PlayerRole.SEER, alive = false)
        val context = ctx(game(VotingSubPhase.BADGE_HANDOVER.name, sheriff = "wb"), wb, seer, player("u4", 4))

        val result = votingPipeline.handleBadge(req("wb", ActionType.BADGE_PASS, "u2"), context)

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat(context.game.sheriffUserId).isEqualTo("wb")
    }

    @Test
    fun `X4 W15 - a shot WOLF_BEAUTY sheriff whose charm wins ends the game at once with no handover`() {
        val hunter = player(hostId, 0, PlayerRole.HUNTER, alive = false)
        val wb = beauty().also { it.sheriff = true }
        val seer = player("u2", 2, PlayerRole.SEER)
        val villager = player("u4", 4)
        val context = ctx(game(VotingSubPhase.VOTE_RESULT.name, sheriff = "wb", shooter = hostId), hunter, wb, seer, villager)
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "wb")).thenReturn(Optional.of(wb))
        votedOut(hostId)
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        stubCharm("wb", seer, WinnerSide.WEREWOLF)

        votingPipeline.handleHunterShoot(req(hostId, ActionType.HUNTER_SHOOT, "wb"), context)

        assertThat(context.game.phase).isEqualTo(GamePhase.GAME_OVER)
        assertThat(context.game.winner).isEqualTo(WinnerSide.WEREWOLF)
        assertThat(context.game.subPhase).isNotEqualTo(VotingSubPhase.BADGE_HANDOVER.name)
        assertThat(context.game.pendingShooterUserId).isNull()
        assertThat(wb.alive).isFalse()
        verify(winConditionChecker, never()).check(any(), any(), any(), any(), any())
    }

    @Test
    fun `X5 - a night-killed hunter shoots the WOLF_BEAUTY - the charmed sheriff dies and hands over the badge`() {
        val hunter = player("h", 1, PlayerRole.HUNTER, alive = false)
        val wb = beauty()
        val sheriff = player("u2", 2).also { it.sheriff = true }
        val wolf = player("u3", 3, PlayerRole.WEREWOLF)
        val g = nightRevealGame(sheriff = "u2").also {
            it.subPhase = DaySubPhase.RESULT_REVEALED.name
            it.pendingShooterUserId = "h"
        }
        val context = GameContext(g, room(), listOf(hunter, wb, sheriff, wolf))
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "wb")).thenReturn(Optional.of(wb))
        whenever(contextLoader.load(gameId)).thenReturn(GameContext(g, room(), listOf(hunter, wb, sheriff, wolf)))
        whenever(dayRevealAdvancer.nextSubPhase(gameId)).thenReturn(DaySubPhase.BADGE_HANDOVER)
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        stubCharm("wb", sheriff)

        votingPipeline.handleHunterShoot(req("h", ActionType.HUNTER_SHOOT, "wb"), context)

        verify(charmDeathService).onDayExit(any(), eq("wb"))
        assertThat(sheriff.alive).isFalse()
        assertThat(g.subPhase).isEqualTo(DaySubPhase.BADGE_HANDOVER.name)
    }

    @Test
    fun `X5 W15 - a night-killed hunter's shot on a last-wolf WOLF_BEAUTY whose charm wins ends the game for the wolves`() {
        val hunter = player("h", 1, PlayerRole.HUNTER, alive = false)
        val wb = beauty()
        val seer = player("u2", 2, PlayerRole.SEER)
        val g = nightRevealGame(sheriff = "x").also {
            it.subPhase = DaySubPhase.RESULT_REVEALED.name
            it.sheriffUserId = null
            it.pendingShooterUserId = "h"
        }
        val context = GameContext(g, room(), listOf(hunter, wb, seer))
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "wb")).thenReturn(Optional.of(wb))
        whenever(gameRepository.save(any<Game>())).thenAnswer { it.arguments[0] }
        stubCharm("wb", seer, WinnerSide.WEREWOLF)

        votingPipeline.handleHunterShoot(req("h", ActionType.HUNTER_SHOOT, "wb"), context)

        assertThat(g.phase).isEqualTo(GamePhase.GAME_OVER)
        assertThat(g.winner).isEqualTo(WinnerSide.WEREWOLF)
        assertThat(g.pendingShooterUserId).isNull()
        verify(winConditionChecker, never()).check(any(), any(), any(), any(), any())
    }

}
