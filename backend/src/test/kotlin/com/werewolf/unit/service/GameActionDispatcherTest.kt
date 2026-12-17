package com.werewolf.unit.service

import com.werewolf.game.DomainEvent
import com.werewolf.game.GameContext
import com.werewolf.game.action.GameActionDispatcher
import com.werewolf.game.action.GameActionRequest
import com.werewolf.game.action.GameActionResult
import com.werewolf.game.night.NightOrchestrator
import com.werewolf.game.night.NightTurnLedger
import com.werewolf.game.phase.GamePhasePipeline
import com.werewolf.game.role.RoleHandler
import com.werewolf.game.voting.VotingPipeline
import com.werewolf.model.*
import com.werewolf.service.GameContextLoader
import com.werewolf.service.KnightDuelService
import com.werewolf.service.SelfDestructService
import com.werewolf.service.StompPublisher
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*

@ExtendWith(MockitoExtension::class)
class GameActionDispatcherTest {

    @Mock lateinit var nightOrchestrator: NightOrchestrator
    @Mock lateinit var votingPipeline: VotingPipeline
    @Mock lateinit var gamePhasePipeline: GamePhasePipeline
    @Mock lateinit var contextLoader: GameContextLoader
    @Mock lateinit var stompPublisher: StompPublisher
    @Mock lateinit var selfDestructService: SelfDestructService
    @Mock lateinit var knightDuelService: KnightDuelService
    @Mock lateinit var hostDeclareOutService: com.werewolf.service.HostDeclareOutService
    @Mock lateinit var speechService: com.werewolf.game.speech.SpeechService

    private val gameId = 1
    private val hostId = "host:001"
    private val wolfId = "wolf:001"
    private val wolf2Id = "wolf:002"
    private val deadWolfId = "wolf:003"
    private val seerActorId = "seer:001"

    private fun game(phase: GamePhase = GamePhase.NIGHT, subPhase: String = NightSubPhase.WEREWOLF_PICK.name) =
        Game(roomId = 1, hostUserId = hostId).also {
            val f = Game::class.java.getDeclaredField("gameId"); f.isAccessible = true; f.set(it, gameId)
            it.phase = phase
            it.subPhase = subPhase
        }

    private fun room() = Room(roomCode = "ABCD", hostUserId = hostId, totalPlayers = 6)

    private fun player(userId: String, seat: Int, role: PlayerRole = PlayerRole.VILLAGER, alive: Boolean = true) =
        GamePlayer(gameId = gameId, userId = userId, seatIndex = seat, role = role).also { it.alive = alive }

    private fun req(actorId: String, actionType: ActionType, target: String? = null) =
        GameActionRequest(gameId = gameId, actorUserId = actorId, actionType = actionType, targetUserId = target)

    /** Build a stub RoleHandler that returns the given result for any handle() call. */
    private fun stubHandler(role: PlayerRole, result: GameActionResult): RoleHandler = object : RoleHandler {
        override val role = role
        override fun acceptedActions(phase: GamePhase, subPhase: String?) = emptySet<ActionType>()
        override fun nightSubPhases() = emptyList<NightSubPhase>()
        override fun handle(action: GameActionRequest, context: GameContext) = result
    }

    private fun makeDispatcher(handlers: List<RoleHandler>) = GameActionDispatcher(
        handlers = handlers,
        nightOrchestrator = nightOrchestrator,
        nightTurnLedger = NightTurnLedger(),
        votingPipeline = votingPipeline,
        gamePhasePipeline = gamePhasePipeline,
        contextLoader = contextLoader,
        stompPublisher = stompPublisher,
        selfDestructService = selfDestructService,
        knightDuelService = knightDuelService,
        hostDeclareOutService = hostDeclareOutService,
        activityTracker = activityTracker,
        speechService = speechService,
    )

    private val activityTracker = com.werewolf.game.GameActivityTracker()

    // ── Activity: what keeps a game from being cancelled as abandoned ─────────

    @Test
    fun `an accepted action marks the game as active`() {
        val ctx = GameContext(game(), room(), emptyList())
        whenever(contextLoader.loadForUpdate(gameId)).thenReturn(ctx)
        val before = java.time.LocalDateTime.now()

        makeDispatcher(listOf(stubHandler(PlayerRole.WEREWOLF, GameActionResult.Success())))
            .dispatch(req(wolfId, ActionType.WOLF_KILL, "u2"))

        assertThat(activityTracker.lastActivity(gameId)).isNotNull().isAfterOrEqualTo(before)
    }

    @Test
    fun `HOST_RESUME_NIGHT goes to the night orchestrator`() {
        val ctx = GameContext(game(), room(), emptyList())
        whenever(contextLoader.loadForUpdate(gameId)).thenReturn(ctx)
        val request = req(hostId, ActionType.HOST_RESUME_NIGHT)
        whenever(nightOrchestrator.resumeNight(request, ctx)).thenReturn(GameActionResult.Success())

        val result = makeDispatcher(emptyList()).dispatch(request)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        verify(nightOrchestrator).resumeNight(request, ctx)
    }

    @Test
    fun `a rejected action does not count as activity`() {
        val ctx = GameContext(game(), room(), emptyList())
        whenever(contextLoader.loadForUpdate(gameId)).thenReturn(ctx)

        makeDispatcher(listOf(stubHandler(PlayerRole.WEREWOLF, GameActionResult.Rejected("no"))))
            .dispatch(req(wolfId, ActionType.WOLF_KILL, "u2"))

        assertThat(activityTracker.lastActivity(gameId)).isNull()
    }

    // ── WOLF_KILL routing ─────────────────────────────────────────────────────

    @Nested
    inner class WolfKillRoutingTests {

        @Test
        fun `WOLF_KILL success - advances WEREWOLF_PICK sub-phase`() {
            val wolfHandler = stubHandler(PlayerRole.WEREWOLF, GameActionResult.Success())
            val ctx = GameContext(game(), room(), emptyList())
            whenever(contextLoader.loadForUpdate(gameId)).thenReturn(ctx)

            makeDispatcher(listOf(wolfHandler)).dispatch(req(wolfId, ActionType.WOLF_KILL, "u2"))

            verify(nightOrchestrator).submitAction(gameId)
        }

        @Test
        fun `WOLF_KILL rejected - does NOT advance sub-phase`() {
            val wolfHandler = stubHandler(PlayerRole.WEREWOLF, GameActionResult.Rejected("actor is dead"))
            val ctx = GameContext(game(), room(), emptyList())
            whenever(contextLoader.loadForUpdate(gameId)).thenReturn(ctx)

            makeDispatcher(listOf(wolfHandler)).dispatch(req(wolfId, ActionType.WOLF_KILL, "u2"))

            verify(nightOrchestrator, never()).submitAction(any())
        }
    }

    // ── One completing action per night turn ──────────────────────────────────

    @Nested
    inner class NightTurnTests {

        private val witchId = "witch:001"

        private fun witchTurn() = GameContext(
            game(subPhase = NightSubPhase.WITCH_ACT.name),
            room(),
            listOf(player(witchId, 1, PlayerRole.WITCH), player(wolfId, 2, PlayerRole.WEREWOLF)),
            nightPhase = NightPhase(gameId = gameId, dayNumber = 1).also { it.subPhase = NightSubPhase.WITCH_ACT },
        )

        @Test
        fun `a repeated WITCH_ACT in the same turn is rejected and signals the night loop once`() {
            whenever(contextLoader.loadForUpdate(gameId)).thenReturn(witchTurn())
            val dispatcher = makeDispatcher(listOf(stubHandler(PlayerRole.WITCH, GameActionResult.Success())))

            val first = dispatcher.dispatch(req(witchId, ActionType.WITCH_ACT))
            val repeat = dispatcher.dispatch(req(witchId, ActionType.WITCH_ACT))

            assertThat(first).isInstanceOf(GameActionResult.Success::class.java)
            assertThat(repeat).isInstanceOf(GameActionResult.Rejected::class.java)
            assertThat((repeat as GameActionResult.Rejected).reason).contains("already confirmed")
            verify(nightOrchestrator, times(1)).submitAction(gameId)
        }

        @Test
        fun `second MECH_LEARN in the same turn is rejected`() {
            val mechId = "mech:001"
            val ctx = GameContext(
                game(subPhase = NightSubPhase.MECH_WOLF_PICK.name),
                room(),
                listOf(player(mechId, 1, PlayerRole.MECHANICAL_WOLF), player(wolfId, 2, PlayerRole.WEREWOLF)),
                nightPhase = NightPhase(gameId = gameId, dayNumber = 1).also { it.subPhase = NightSubPhase.MECH_WOLF_PICK },
            )
            whenever(contextLoader.loadForUpdate(gameId)).thenReturn(ctx)
            val dispatcher = makeDispatcher(listOf(stubHandler(PlayerRole.MECHANICAL_WOLF,
                GameActionResult.Success(listOf(DomainEvent.MechWolfResult(gameId))))))

            val first = dispatcher.dispatch(req(mechId, ActionType.MECH_LEARN, "u2"))
            val repeat = dispatcher.dispatch(req(mechId, ActionType.MECH_LEARN, "u3"))

            assertThat(first).isInstanceOf(GameActionResult.Success::class.java)
            assertThat(repeat).isInstanceOf(GameActionResult.Rejected::class.java)
            assertThat((repeat as GameActionResult.Rejected).reason).contains("already confirmed")
            verify(nightOrchestrator, times(1)).submitAction(gameId)
            verify(stompPublisher, times(1)).sendPrivateAfterCommit(eq(mechId), eq(DomainEvent.MechWolfResult(gameId)))
        }

        @Test
        fun `a rejected turn action reopens the turn so the player can retry`() {
            whenever(contextLoader.loadForUpdate(gameId)).thenReturn(witchTurn())
            var calls = 0
            val flaky = object : RoleHandler {
                override val role = PlayerRole.WITCH
                override fun acceptedActions(phase: GamePhase, subPhase: String?) = emptySet<ActionType>()
                override fun nightSubPhases() = emptyList<NightSubPhase>()
                override fun handle(action: GameActionRequest, context: GameContext): GameActionResult =
                    if (calls++ == 0) GameActionResult.Rejected("Poison target not found or dead") else GameActionResult.Success()
            }
            val dispatcher = makeDispatcher(listOf(flaky))

            assertThat(dispatcher.dispatch(req(witchId, ActionType.WITCH_ACT))).isInstanceOf(GameActionResult.Rejected::class.java)
            assertThat(dispatcher.dispatch(req(witchId, ActionType.WITCH_ACT))).isInstanceOf(GameActionResult.Success::class.java)
            verify(nightOrchestrator, times(1)).submitAction(gameId)
        }

        @Test
        fun `a non-holder cannot use up the witch's turn`() {
            whenever(contextLoader.loadForUpdate(gameId)).thenReturn(witchTurn())
            val witchHandler = object : RoleHandler {
                override val role = PlayerRole.WITCH
                override fun acceptedActions(phase: GamePhase, subPhase: String?) = emptySet<ActionType>()
                override fun nightSubPhases() = emptyList<NightSubPhase>()
                override fun handle(action: GameActionRequest, context: GameContext): GameActionResult =
                    if (action.actorUserId == witchId) GameActionResult.Success() else GameActionResult.Rejected("Not the witch")
            }
            val dispatcher = makeDispatcher(listOf(witchHandler))

            dispatcher.dispatch(req(wolfId, ActionType.WITCH_ACT))
            assertThat(dispatcher.dispatch(req(witchId, ActionType.WITCH_ACT))).isInstanceOf(GameActionResult.Success::class.java)
        }

        @Test
        fun `an out-of-turn action never holds the live turn (guard request during WITCH_ACT)`() {
            val guardId = "guard:001"
            val ctx = GameContext(
                game(subPhase = NightSubPhase.WITCH_ACT.name), room(),
                listOf(player(witchId, 1, PlayerRole.WITCH), player(guardId, 2, PlayerRole.GUARD)),
                nightPhase = NightPhase(gameId = gameId, dayNumber = 1).also { it.subPhase = NightSubPhase.WITCH_ACT },
            )
            whenever(contextLoader.loadForUpdate(gameId)).thenReturn(ctx)
            val guardInHandler = java.util.concurrent.CountDownLatch(1)
            val releaseGuard = java.util.concurrent.CountDownLatch(1)
            val slowGuard = object : RoleHandler {
                override val role = PlayerRole.GUARD
                override fun acceptedActions(phase: GamePhase, subPhase: String?) = emptySet<ActionType>()
                override fun nightSubPhases() = emptyList<NightSubPhase>()
                override fun handle(action: GameActionRequest, context: GameContext): GameActionResult {
                    guardInHandler.countDown()
                    releaseGuard.await()
                    return GameActionResult.Rejected("Not in GUARD_PICK sub-phase")
                }
            }
            val dispatcher = makeDispatcher(listOf(slowGuard, stubHandler(PlayerRole.WITCH, GameActionResult.Success())))

            val guardCall = java.util.concurrent.Executors.newSingleThreadExecutor()
                .submit<GameActionResult> { dispatcher.dispatch(req(guardId, ActionType.GUARD_PROTECT, witchId)) }
            guardInHandler.await()
            val witchResult = dispatcher.dispatch(req(witchId, ActionType.WITCH_ACT))
            releaseGuard.countDown()
            guardCall.get()

            assertThat(witchResult).isInstanceOf(GameActionResult.Success::class.java)
        }

        @Test
        fun `WOLF_SKIP completes the wolves' turn`() {
            val ctx = GameContext(
                game(), room(), listOf(player(wolfId, 1, PlayerRole.WEREWOLF)),
                nightPhase = NightPhase(gameId = gameId, dayNumber = 1).also { it.subPhase = NightSubPhase.WEREWOLF_PICK },
            )
            whenever(contextLoader.loadForUpdate(gameId)).thenReturn(ctx)

            makeDispatcher(listOf(stubHandler(PlayerRole.WEREWOLF, GameActionResult.Success())))
                .dispatch(req(wolfId, ActionType.WOLF_SKIP))

            verify(nightOrchestrator).submitAction(gameId)
        }
    }

    // ── WOLF_SELECT routing ───────────────────────────────────────────────────

    @Nested
    inner class WolfSelectRoutingTests {

        private val selectionEvent = DomainEvent.WolfSelectionChanged(gameId, "u2")

        @Test
        fun `WOLF_SELECT success - sends WolfSelectionChanged to all alive wolves`() {
            val wolf1 = player(wolfId, 1, PlayerRole.WEREWOLF)
            val wolf2 = player(wolf2Id, 2, PlayerRole.WEREWOLF)
            val villager = player("v1", 3, PlayerRole.VILLAGER)
            val wolfHandler = stubHandler(PlayerRole.WEREWOLF, GameActionResult.Success(events = listOf(selectionEvent)))
            val ctx = GameContext(game(), room(), listOf(wolf1, wolf2, villager))
            whenever(contextLoader.loadForUpdate(gameId)).thenReturn(ctx)

            makeDispatcher(listOf(wolfHandler)).dispatch(req(wolfId, ActionType.WOLF_SELECT, "u2"))

            // Only the 2 alive wolves receive the private broadcast
            verify(stompPublisher).sendPrivateAfterCommit(wolfId, selectionEvent)
            verify(stompPublisher).sendPrivateAfterCommit(wolf2Id, selectionEvent)
            verify(stompPublisher, never()).sendPrivate(eq("v1"), any())
        }

        @Test
        fun `WOLF_SELECT success - WHITE_WOLF_KING also receives the selection`() {
            val wolf = player(wolfId, 1, PlayerRole.WEREWOLF)
            val king = player(wolf2Id, 2, PlayerRole.WHITE_WOLF_KING)
            val wolfHandler = stubHandler(PlayerRole.WEREWOLF, GameActionResult.Success(events = listOf(selectionEvent)))
            val ctx = GameContext(game(), room(), listOf(wolf, king))
            whenever(contextLoader.loadForUpdate(gameId)).thenReturn(ctx)

            makeDispatcher(listOf(wolfHandler)).dispatch(req(wolfId, ActionType.WOLF_SELECT, "u2"))

            verify(stompPublisher).sendPrivateAfterCommit(wolf2Id, selectionEvent)
        }

        @Test
        fun `WOLF_SELECT success - dead wolves are excluded from broadcast`() {
            val aliveWolf = player(wolfId, 1, PlayerRole.WEREWOLF, alive = true)
            val deadWolf  = player(deadWolfId, 3, PlayerRole.WEREWOLF, alive = false)
            val wolfHandler = stubHandler(PlayerRole.WEREWOLF, GameActionResult.Success(events = listOf(selectionEvent)))
            val ctx = GameContext(game(), room(), listOf(aliveWolf, deadWolf))
            whenever(contextLoader.loadForUpdate(gameId)).thenReturn(ctx)

            makeDispatcher(listOf(wolfHandler)).dispatch(req(wolfId, ActionType.WOLF_SELECT, "u2"))

            verify(stompPublisher).sendPrivateAfterCommit(wolfId, selectionEvent)
            verify(stompPublisher, never()).sendPrivate(eq(deadWolfId), any())
        }

        @Test
        fun `WOLF_SELECT success - does NOT advance sub-phase`() {
            val wolf = player(wolfId, 1, PlayerRole.WEREWOLF)
            val wolfHandler = stubHandler(PlayerRole.WEREWOLF, GameActionResult.Success(events = listOf(selectionEvent)))
            val ctx = GameContext(game(), room(), listOf(wolf))
            whenever(contextLoader.loadForUpdate(gameId)).thenReturn(ctx)

            makeDispatcher(listOf(wolfHandler)).dispatch(req(wolfId, ActionType.WOLF_SELECT, "u2"))

            verify(nightOrchestrator, never()).submitAction(any())
        }

        @Test
        fun `WOLF_SELECT rejected - does NOT call sendPrivate`() {
            val wolfHandler = stubHandler(PlayerRole.WEREWOLF, GameActionResult.Rejected("actor is dead"))
            val ctx = GameContext(game(), room(), emptyList())
            whenever(contextLoader.loadForUpdate(gameId)).thenReturn(ctx)

            makeDispatcher(listOf(wolfHandler)).dispatch(req(wolfId, ActionType.WOLF_SELECT, "u2"))

            verify(stompPublisher, never()).sendPrivate(any(), any())
        }

        @Test
        fun `WOLF_SELECT with single alive wolf - only that wolf gets the broadcast`() {
            val aliveWolf = player(wolfId, 1, PlayerRole.WEREWOLF, alive = true)
            val wolfHandler = stubHandler(PlayerRole.WEREWOLF, GameActionResult.Success(events = listOf(selectionEvent)))
            val ctx = GameContext(game(), room(), listOf(aliveWolf))
            whenever(contextLoader.loadForUpdate(gameId)).thenReturn(ctx)

            makeDispatcher(listOf(wolfHandler)).dispatch(req(wolfId, ActionType.WOLF_SELECT, "u2"))

            verify(stompPublisher, times(1)).sendPrivateAfterCommit(any(), any())
            verify(stompPublisher).sendPrivateAfterCommit(wolfId, selectionEvent)
        }
    }

    // ── SEER_CHECK routing ────────────────────────────────────────────────────

    @Nested
    inner class SeerCheckRoutingTests {

        private val seerResultEvent = DomainEvent.SeerResult(gameId, "u2", isWerewolf = false)

        @Test
        fun `SEER_CHECK success - sends result privately to seer and advances SEER_PICK`() {
            val seerHandler = stubHandler(PlayerRole.SEER, GameActionResult.Success(events = listOf(seerResultEvent)))
            val ctx = GameContext(game(), room(), emptyList())
            whenever(contextLoader.loadForUpdate(gameId)).thenReturn(ctx)

            makeDispatcher(listOf(seerHandler)).dispatch(req(seerActorId, ActionType.SEER_CHECK, "u2"))

            verify(stompPublisher).sendPrivateAfterCommit(seerActorId, seerResultEvent)
            verify(nightOrchestrator).submitAction(gameId)
        }

        @Test
        fun `SEER_CHECK rejected - does NOT advance sub-phase`() {
            val seerHandler = stubHandler(PlayerRole.SEER, GameActionResult.Rejected("not the seer"))
            val ctx = GameContext(game(), room(), emptyList())
            whenever(contextLoader.loadForUpdate(gameId)).thenReturn(ctx)

            makeDispatcher(listOf(seerHandler)).dispatch(req(seerActorId, ActionType.SEER_CHECK, "u2"))

            verify(nightOrchestrator, never()).submitAction(any())
            verify(stompPublisher, never()).sendPrivate(any(), any())
        }
    }

    // ── SEER_CONFIRM routing ──────────────────────────────────────────────────

    @Test
    fun `SEER_CONFIRM success - advances SEER_RESULT sub-phase`() {
        val seerHandler = stubHandler(PlayerRole.SEER, GameActionResult.Success())
        val ctx = GameContext(game(subPhase = NightSubPhase.SEER_RESULT.name), room(), emptyList())
        whenever(contextLoader.loadForUpdate(gameId)).thenReturn(ctx)

        makeDispatcher(listOf(seerHandler)).dispatch(req(seerActorId, ActionType.SEER_CONFIRM))

        verify(nightOrchestrator).submitAction(gameId)
    }

    // ── WITCH_ACT routing ─────────────────────────────────────────────────────

    @Test
    fun `WITCH_ACT rejected - does NOT advance sub-phase`() {
        val witchHandler = stubHandler(PlayerRole.WITCH, GameActionResult.Rejected("antidote already used"))
        val ctx = GameContext(game(subPhase = NightSubPhase.WITCH_ACT.name), room(), emptyList())
        whenever(contextLoader.loadForUpdate(gameId)).thenReturn(ctx)

        makeDispatcher(listOf(witchHandler)).dispatch(req("witch:001", ActionType.WITCH_ACT))

        verify(nightOrchestrator, never()).submitAction(any())
    }

    // ── GUARD routing ─────────────────────────────────────────────────────────

    @Test
    fun `GUARD_PROTECT success - advances GUARD_PICK sub-phase`() {
        val guardHandler = stubHandler(PlayerRole.GUARD, GameActionResult.Success())
        val ctx = GameContext(game(subPhase = NightSubPhase.GUARD_PICK.name), room(), emptyList())
        whenever(contextLoader.loadForUpdate(gameId)).thenReturn(ctx)

        makeDispatcher(listOf(guardHandler)).dispatch(req("guard:001", ActionType.GUARD_PROTECT, "u2"))

        verify(nightOrchestrator).submitAction(gameId)
    }

    @Test
    fun `GUARD_SKIP success - advances GUARD_PICK sub-phase`() {
        val guardHandler = stubHandler(PlayerRole.GUARD, GameActionResult.Success())
        val ctx = GameContext(game(subPhase = NightSubPhase.GUARD_PICK.name), room(), emptyList())
        whenever(contextLoader.loadForUpdate(gameId)).thenReturn(ctx)

        makeDispatcher(listOf(guardHandler)).dispatch(req("guard:001", ActionType.GUARD_SKIP))

        verify(nightOrchestrator).submitAction(gameId)
    }

    @Test
    fun `GUARD_PROTECT rejected - does NOT advance sub-phase`() {
        val guardHandler = stubHandler(PlayerRole.GUARD, GameActionResult.Rejected("same player two nights"))
        val ctx = GameContext(game(subPhase = NightSubPhase.GUARD_PICK.name), room(), emptyList())
        whenever(contextLoader.loadForUpdate(gameId)).thenReturn(ctx)

        makeDispatcher(listOf(guardHandler)).dispatch(req("guard:001", ActionType.GUARD_PROTECT, "u2"))

        verify(nightOrchestrator, never()).submitAction(any())
    }

    // ── WITCH_ACT auto-advance logic ─────────────────────────────────────────

    @Test
    fun `WITCH_ACT - both potions used in current night, advances to next phase`() {
        // 女巫在当前夜晚使用了两种药水，自动推进
        val witchHandler = stubHandler(PlayerRole.WITCH, GameActionResult.Success())
        val witch = player("witch:001", 1, PlayerRole.WITCH)
        val target = player("target:001", 2)

        // 当前夜晚阶段（第一夜）
        val currentNightPhase = NightPhase(gameId = gameId, dayNumber = 1).also {
            it.subPhase = NightSubPhase.WITCH_ACT
            it.witchAntidoteUsed = true  // 女巫使用了解药
            it.witchPoisonTargetUserId = "target:001"  // 女巫使用了毒药
        }

        val ctx = GameContext(
            game(subPhase = NightSubPhase.WITCH_ACT.name),
            Room(roomCode = "ABCD", hostUserId = hostId, totalPlayers = 6, hasWitch = true),
            listOf(witch, target),
            nightPhase = currentNightPhase,
            allNightPhases = emptyList()
        )

        whenever(contextLoader.loadForUpdate(gameId)).thenReturn(ctx)

        makeDispatcher(listOf(witchHandler)).dispatch(req("witch:001", ActionType.WITCH_ACT))

        // 应该自动推进
        verify(nightOrchestrator).submitAction(gameId)
    }

    @Test
    fun `WITCH_ACT - only antidote used in current night, advances to next phase`() {
        // 女巫在当前夜晚只使用了解药，应该推进
        val witchHandler = stubHandler(PlayerRole.WITCH, GameActionResult.Success())
        val witch = player("witch:001", 1, PlayerRole.WITCH)

        // 当前夜晚阶段（第一夜）
        val currentNightPhase = NightPhase(gameId = gameId, dayNumber = 1).also {
            it.subPhase = NightSubPhase.WITCH_ACT
            it.witchAntidoteUsed = true  // 女巫使用了解药
            it.witchPoisonTargetUserId = null  // 没有使用毒药
        }

        val ctx = GameContext(
            game(subPhase = NightSubPhase.WITCH_ACT.name),
            Room(roomCode = "ABCD", hostUserId = hostId, totalPlayers = 6, hasWitch = true),
            listOf(witch),
            nightPhase = currentNightPhase,
            allNightPhases = emptyList()
        )

        whenever(contextLoader.loadForUpdate(gameId)).thenReturn(ctx)

        makeDispatcher(listOf(witchHandler)).dispatch(req("witch:001", ActionType.WITCH_ACT))

        // 应该推进
        verify(nightOrchestrator).submitAction(gameId)
    }

    @Test
    fun `WITCH_ACT - only poison used in current night, advances to next phase`() {
        // 女巫在当前夜晚只使用了毒药，应该推进
        val witchHandler = stubHandler(PlayerRole.WITCH, GameActionResult.Success())
        val witch = player("witch:001", 1, PlayerRole.WITCH)
        val target = player("target:001", 2)

        // 当前夜晚阶段（第一夜）
        val currentNightPhase = NightPhase(gameId = gameId, dayNumber = 1).also {
            it.subPhase = NightSubPhase.WITCH_ACT
            it.witchAntidoteUsed = false  // 没有使用解药
            it.witchPoisonTargetUserId = "target:001"  // 女巫使用了毒药
        }

        val ctx = GameContext(
            game(subPhase = NightSubPhase.WITCH_ACT.name),
            Room(roomCode = "ABCD", hostUserId = hostId, totalPlayers = 6, hasWitch = true),
            listOf(witch, target),
            nightPhase = currentNightPhase,
            allNightPhases = emptyList()
        )

        whenever(contextLoader.loadForUpdate(gameId)).thenReturn(ctx)

        makeDispatcher(listOf(witchHandler)).dispatch(req("witch:001", ActionType.WITCH_ACT))

        // 应该推进
        verify(nightOrchestrator).submitAction(gameId)
    }

    @Test
    fun `WITCH_ACT - both potions available but not used, advances to next phase`() {
        // 女巫有两种药水但都没有使用（放弃），应该推进
        val witchHandler = stubHandler(PlayerRole.WITCH, GameActionResult.Success())
        val witch = player("witch:001", 1, PlayerRole.WITCH)

        // 当前夜晚阶段（第一夜）
        val currentNightPhase = NightPhase(gameId = gameId, dayNumber = 1).also {
            it.subPhase = NightSubPhase.WITCH_ACT
            it.witchAntidoteUsed = false  // 没有使用解药
            it.witchPoisonTargetUserId = null  // 没有使用毒药
        }

        val ctx = GameContext(
            game(subPhase = NightSubPhase.WITCH_ACT.name),
            Room(roomCode = "ABCD", hostUserId = hostId, totalPlayers = 6, hasWitch = true),
            listOf(witch),
            nightPhase = currentNightPhase,
            allNightPhases = emptyList()
        )

        whenever(contextLoader.loadForUpdate(gameId)).thenReturn(ctx)

        makeDispatcher(listOf(witchHandler)).dispatch(req("witch:001", ActionType.WITCH_ACT))

        // 应该推进
        verify(nightOrchestrator).submitAction(gameId)
    }


    // ── Mechanical wolf is outside the pack ───────────────────────────────────

    @Nested
    inner class MechanicalWolfPackTests {

        private val mechId = "mech:001"
        private val selectionEvent = DomainEvent.WolfSelectionChanged(gameId, "u2")

        @Test
        fun `WOLF_SELECT is pushed to pack wolves only`() {
            val ctx = GameContext(
                game(), room(),
                listOf(player(wolfId, 1, PlayerRole.WEREWOLF), player(mechId, 2, PlayerRole.MECHANICAL_WOLF)),
            )
            whenever(contextLoader.loadForUpdate(gameId)).thenReturn(ctx)
            val handler = stubHandler(PlayerRole.WEREWOLF, GameActionResult.Success(events = listOf(selectionEvent)))

            makeDispatcher(listOf(handler)).dispatch(req(wolfId, ActionType.WOLF_SELECT, "u2"))

            verify(stompPublisher).sendPrivateAfterCommit(wolfId, selectionEvent)
            verify(stompPublisher, never()).sendPrivateAfterCommit(eq(mechId), any())
        }

        @Test
        fun `mechanical wolf does not hold the WEREWOLF turn while the pack lives`() {
            val ctx = GameContext(
                game(), room(),
                listOf(player(wolfId, 1, PlayerRole.WEREWOLF), player(mechId, 2, PlayerRole.MECHANICAL_WOLF)),
                nightPhase = NightPhase(gameId = gameId, dayNumber = 1).also { it.subPhase = NightSubPhase.WEREWOLF_PICK },
            )
            whenever(contextLoader.loadForUpdate(gameId)).thenReturn(ctx)
            val dispatcher = makeDispatcher(listOf(stubHandler(PlayerRole.WEREWOLF, GameActionResult.Success())))

            // If the mech wolf's action claimed the turn, the pack's own action would be refused.
            dispatcher.dispatch(req(mechId, ActionType.WOLF_SKIP))
            val packResult = dispatcher.dispatch(req(wolfId, ActionType.WOLF_SKIP))

            assertThat(packResult).isInstanceOf(GameActionResult.Success::class.java)
        }

        @Test
        fun `the lone mechanical wolf's kill in MECH_WOLF_PICK does not end its turn`() {
            val ctx = GameContext(
                game(), room(),
                listOf(player(wolfId, 1, PlayerRole.WEREWOLF, alive = false), player(mechId, 2, PlayerRole.MECHANICAL_WOLF)),
                nightPhase = NightPhase(gameId = gameId, dayNumber = 1).also { it.subPhase = NightSubPhase.MECH_WOLF_PICK },
            )
            whenever(contextLoader.loadForUpdate(gameId)).thenReturn(ctx)
            val handler = stubHandler(PlayerRole.WEREWOLF, GameActionResult.Success())

            val result = makeDispatcher(listOf(handler)).dispatch(req(mechId, ActionType.WOLF_KILL, "u2"))

            assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
            verify(nightOrchestrator, never()).submitAction(any())
        }

        @Test
        fun `G8 - the lone gargoyle's kill in GARGOYLE_RESULT does not end its turn`() {
            val ctx = GameContext(
                game(), room(),
                listOf(player(wolfId, 1, PlayerRole.WEREWOLF, alive = false), player("gargoyle", 2, PlayerRole.GARGOYLE)),
                nightPhase = NightPhase(gameId = gameId, dayNumber = 1).also { it.subPhase = NightSubPhase.GARGOYLE_RESULT },
            )
            whenever(contextLoader.loadForUpdate(gameId)).thenReturn(ctx)
            val handler = stubHandler(PlayerRole.WEREWOLF, GameActionResult.Success())

            val result = makeDispatcher(listOf(handler)).dispatch(req("gargoyle", ActionType.WOLF_KILL, "u2"))

            assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
            verify(nightOrchestrator, never()).submitAction(any())
        }
    }

    // ── Mechanical wolf + medium routes ───────────────────────────────────────

    @ParameterizedTest(name = "{0} claims {2} and pushes privately = {3}")
    @CsvSource(
        "MEDIUM_CHECK,MEDIUM,MEDIUM_PICK,true",
        "MEDIUM_CONFIRM,MEDIUM,MEDIUM_RESULT,false",
        "MECH_LEARN,MECHANICAL_WOLF,MECH_WOLF_PICK,true",
        "MECH_CHECK,MECHANICAL_WOLF,MECH_WOLF_PICK,true",
        "MECH_POISON,MECHANICAL_WOLF,MECH_WOLF_PICK,true",
        "MECH_PROTECT,MECHANICAL_WOLF,MECH_WOLF_PICK,true",
        "MECH_SKIP,MECHANICAL_WOLF,MECH_WOLF_PICK,true",
        "MECH_CONFIRM,MECHANICAL_WOLF,MECH_WOLF_RESULT,false",
        "GARGOYLE_CHECK,GARGOYLE,GARGOYLE_PICK,true",
        "GARGOYLE_SKIP,GARGOYLE,GARGOYLE_PICK,true",
        "GARGOYLE_CONFIRM,GARGOYLE,GARGOYLE_RESULT,false",
        "WOLF_BEAUTY_CHARM,WOLF_BEAUTY,WOLF_BEAUTY_PICK,false",
        "WOLF_BEAUTY_SKIP,WOLF_BEAUTY,WOLF_BEAUTY_PICK,false",
    )
    fun `mech wolf and medium actions claim their sub-phase turn and only the picks push privately`(
        action: ActionType, role: PlayerRole, subPhase: NightSubPhase, pushes: Boolean,
    ) {
        val actorId = "actor:001"
        val ctx = GameContext(
            game(subPhase = subPhase.name),
            room(),
            listOf(player(actorId, 1, role), player(wolfId, 2, PlayerRole.WEREWOLF)),
            nightPhase = NightPhase(gameId = gameId, dayNumber = 1).also { it.subPhase = subPhase },
        )
        whenever(contextLoader.loadForUpdate(gameId)).thenReturn(ctx)
        val event = DomainEvent.MechWolfResult(gameId)
        val dispatcher = makeDispatcher(listOf(stubHandler(role, GameActionResult.Success(listOf(event)))))

        val first = dispatcher.dispatch(req(actorId, action, "u2"))
        val repeat = dispatcher.dispatch(req(actorId, action, "u2"))

        assertThat(first).isInstanceOf(GameActionResult.Success::class.java)
        // The repeat is refused only if the first claimed the turn for exactly this sub-phase.
        assertThat(repeat).isInstanceOf(GameActionResult.Rejected::class.java)
        verify(stompPublisher, times(if (pushes) 1 else 0)).sendPrivateAfterCommit(actorId, event)
        verify(nightOrchestrator, times(1)).submitAction(gameId)
    }

    @Test
    fun `MIXED_BLOOD_PICK routes to the handler, completes MIXED_BLOOD_PICK once and sends nothing about the target`() {
        val actorId = "actor:001"
        val ctx = GameContext(
            game(subPhase = NightSubPhase.MIXED_BLOOD_PICK.name),
            room(),
            listOf(player(actorId, 1, PlayerRole.MIXED_BLOOD), player(wolfId, 2, PlayerRole.WEREWOLF)),
            nightPhase = NightPhase(gameId = gameId, dayNumber = 1).also { it.subPhase = NightSubPhase.MIXED_BLOOD_PICK },
        )
        whenever(contextLoader.loadForUpdate(gameId)).thenReturn(ctx)
        // Even if the handler returned an event, the dispatcher must not push or broadcast it.
        val handler = stubHandler(PlayerRole.MIXED_BLOOD, GameActionResult.Success(listOf(DomainEvent.MechWolfResult(gameId))))
        val dispatcher = makeDispatcher(listOf(handler))

        val first = dispatcher.dispatch(req(actorId, ActionType.MIXED_BLOOD_PICK, "u2"))
        val repeat = dispatcher.dispatch(req(actorId, ActionType.MIXED_BLOOD_PICK, "u2"))

        assertThat(first).isInstanceOf(GameActionResult.Success::class.java)
        // The repeat is refused only if the first claimed the turn for exactly MIXED_BLOOD_PICK.
        assertThat(repeat).isInstanceOf(GameActionResult.Rejected::class.java)
        verifyNoInteractions(stompPublisher)
        verify(nightOrchestrator, times(1)).submitAction(gameId)
    }

    @Test
    fun `GRAVEKEEPER_CONFIRM completes the gravekeeper turn once`() {
        val actorId = "actor:001"
        val ctx = GameContext(
            game(subPhase = NightSubPhase.GRAVEKEEPER_RESULT.name),
            room(),
            listOf(player(actorId, 1, PlayerRole.GRAVEKEEPER), player(wolfId, 2, PlayerRole.WEREWOLF)),
            nightPhase = NightPhase(gameId = gameId, dayNumber = 1).also { it.subPhase = NightSubPhase.GRAVEKEEPER_RESULT },
        )
        whenever(contextLoader.loadForUpdate(gameId)).thenReturn(ctx)
        val dispatcher = makeDispatcher(listOf(stubHandler(PlayerRole.GRAVEKEEPER, GameActionResult.Success())))

        val first = dispatcher.dispatch(req(actorId, ActionType.GRAVEKEEPER_CONFIRM))
        val repeat = dispatcher.dispatch(req(actorId, ActionType.GRAVEKEEPER_CONFIRM))

        assertThat(first).isInstanceOf(GameActionResult.Success::class.java)
        assertThat(repeat).isInstanceOf(GameActionResult.Rejected::class.java)
        verify(stompPublisher, never()).sendPrivateAfterCommit(eq(actorId), any())
        verify(nightOrchestrator, times(1)).submitAction(gameId)
    }
}
