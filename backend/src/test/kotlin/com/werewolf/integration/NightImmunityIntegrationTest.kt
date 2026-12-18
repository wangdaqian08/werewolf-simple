package com.werewolf.integration

import com.werewolf.service.Night1Immunity
import com.werewolf.game.GameContext
import com.werewolf.game.night.NightOrchestrator
import com.werewolf.game.night.NightTurnLedger
import com.werewolf.model.*
import com.werewolf.repository.GamePlayerRepository
import com.werewolf.repository.GameRepository
import com.werewolf.repository.NightPhaseRepository
import com.werewolf.service.GameContextLoader
import com.werewolf.service.PerkService
import com.werewolf.service.StompPublisher
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.*
import org.mockito.quality.Strictness

/**
 * Verifies the night-1 immunity WIRING inside NightOrchestrator.resolveNightKills
 * (the pure kill maths is covered by Night1ImmunityTest): the resolver folds the
 * perk holders into the kill computation and records the decisive-save trigger on
 * night 1 only — status stays ACTIVE; CONSUMED/REFUNDED is decided at game end
 * by PerkSettlementService.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class NightImmunityIntegrationTest {

    @Mock lateinit var gameRepository: GameRepository
    @Mock lateinit var gamePlayerRepository: GamePlayerRepository
    @Mock lateinit var nightPhaseRepository: NightPhaseRepository
    @Mock lateinit var winConditionChecker: com.werewolf.game.phase.WinConditionChecker
    @Mock lateinit var stompPublisher: StompPublisher
    @Mock lateinit var contextLoader: GameContextLoader
    @Mock lateinit var audioService: com.werewolf.service.AudioService
    @Mock lateinit var perkService: PerkService
    @Mock lateinit var rewardSettlementService: com.werewolf.service.RewardSettlementService

    private lateinit var nightOrchestrator: NightOrchestrator

    private val gameId = 1
    private val hostId = "host:001"
    private val wolfId = "wolf:001"
    private val immuneId = "immune:001"

    @BeforeEach
    fun setUp() {
        nightOrchestrator = NightOrchestrator(
            handlers = emptyList(),
            gameRepository = gameRepository,
            gamePlayerRepository = gamePlayerRepository,
            nightPhaseRepository = nightPhaseRepository,
            sheriffElectionRepository = mock(),
            winConditionChecker = winConditionChecker,
            stompPublisher = stompPublisher,
            contextLoader = contextLoader,
            audioService = audioService,
            coroutineScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default),
            actionLogService = mock(),
            timing = com.werewolf.config.GameTimingProperties(),
            rewardSettlementService = rewardSettlementService,
            perkService = perkService,
            nightTurnLedger = NightTurnLedger(),
            loopMaxAttempts = 3,
            loopRetryDelayMs = 0,
        )
        whenever(winConditionChecker.check(any(), any(), any(), any(), any())).thenReturn(null)
        whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }
        whenever(
            audioService.calculatePhaseTransition(eq(gameId), eq(GamePhase.NIGHT), eq(GamePhase.DAY_DISCUSSION), isNull(), any(), any()),
        ).thenReturn(
            AudioSequence(
                id = "$gameId-day", phase = GamePhase.DAY_DISCUSSION, subPhase = DaySubPhase.RESULT_HIDDEN.name,
                audioFiles = listOf("day_time.mp3"), priority = 10, timestamp = 0L,
            ),
        )
    }

    private fun game(dayNumber: Int = 1) = Game(roomId = 1, hostUserId = hostId).also {
        val f = Game::class.java.getDeclaredField("gameId"); f.isAccessible = true; f.set(it, gameId)
        it.phase = GamePhase.NIGHT
        it.subPhase = NightSubPhase.WEREWOLF_PICK.name
        it.dayNumber = dayNumber
    }

    // hasSheriff=false keeps resolveNightKills on the DAY_DISCUSSION end-of-night branch.
    private fun room() = Room(roomCode = "ABC", hostUserId = hostId, totalPlayers = 6, hasSheriff = false)

    private fun player(userId: String, seat: Int, role: PlayerRole = PlayerRole.VILLAGER) =
        GamePlayer(gameId = gameId, userId = userId, seatIndex = seat, role = role)

    private fun nightPhase(dayNumber: Int, wolfTarget: String) =
        NightPhase(gameId = gameId, dayNumber = dayNumber).also {
            it.subPhase = NightSubPhase.WEREWOLF_PICK
            it.wolfTargetUserId = wolfTarget
        }

    @Test
    fun `night 1 - wolf target holding immunity is excluded from kills and the trigger is recorded`() {
        whenever(perkService.night1Immunity(gameId)).thenReturn(Night1Immunity(knife = setOf(immuneId)))
        val np = nightPhase(dayNumber = 1, wolfTarget = immuneId)
        val ctx = GameContext(
            game(1), room(),
            listOf(player(wolfId, 1, PlayerRole.WEREWOLF), player(immuneId, 2), player("v2", 3)),
            nightPhase = np,
        )

        nightOrchestrator.resolveNightKills(ctx, np)

        // Wiring proof: the resolver fed the perk holders into its kill
        // computation (computeKills' use of that set to spare the target is
        // unit-tested in Night1ImmunityTest) — if resolveNightKills reverted to
        // the perk-blind overload, night1Immunity would never be called.
        verify(perkService, atLeastOnce()).night1Immunity(gameId)
        // The decisive save is recorded as triggered — status flips happen only
        // at game-end settlement, never mid-game.
        verify(perkService).markNight1Triggered(gameId, setOf(immuneId))
    }

    @Test
    fun `a wolf holding knife immunity survives a self-knife on night 1`() {
        // Owner 2026-12-19: wolves keep their cards; 免刀 blocks the pack's own knife.
        val selfKnifed = "wolf:002"
        whenever(perkService.night1Immunity(gameId)).thenReturn(Night1Immunity(knife = setOf(selfKnifed)))
        val np = nightPhase(dayNumber = 1, wolfTarget = selfKnifed)
        val ctx = GameContext(
            game(1), room(),
            listOf(player(wolfId, 1, PlayerRole.WEREWOLF), player(selfKnifed, 2, PlayerRole.WEREWOLF), player("v2", 3)),
            nightPhase = np,
        )

        nightOrchestrator.resolveNightKills(ctx, np)

        verify(perkService).markNight1Triggered(gameId, setOf(selfKnifed))
        assertThat(NightOrchestrator.computeKills(np, Night1Immunity(knife = setOf(selfKnifed)), ctx.players)).isEmpty()
    }

    @Test
    fun `night 1 - non-immune wolf target records no trigger`() {
        whenever(perkService.night1Immunity(gameId)).thenReturn(Night1Immunity(knife = setOf(immuneId)))
        val np = nightPhase(dayNumber = 1, wolfTarget = "v2")
        val ctx = GameContext(
            game(1), room(),
            listOf(player(wolfId, 1, PlayerRole.WEREWOLF), player(immuneId, 2), player("v2", 3)),
            nightPhase = np,
        )

        nightOrchestrator.resolveNightKills(ctx, np)

        // Holder was never attacked → no trigger; settlement gives the card back.
        verify(perkService, never()).markNight1Triggered(any(), any())
    }

    @Test
    fun `night 1 decisive save with immediate game over - trigger is recorded before settlement`() {
        whenever(perkService.night1Immunity(gameId)).thenReturn(Night1Immunity(knife = setOf(immuneId)))
        // Immediate game over on night 1 (e.g. wolf parity short-circuit).
        whenever(winConditionChecker.check( any(),any(), any(), any(), any())).thenReturn(WinnerSide.WEREWOLF)
        val np = nightPhase(dayNumber = 1, wolfTarget = immuneId)
        val ctx = GameContext(
            game(1), room(),
            listOf(player(wolfId, 1, PlayerRole.WEREWOLF), player(immuneId, 2), player("v2", 3)),
            nightPhase = np,
        )

        nightOrchestrator.resolveNightKills(ctx, np)

        // Ordering invariant in resolveNightKills: the decisive-save trigger
        // must be recorded BEFORE settle(), or settlement would read a
        // null triggeredAt and give back a card that actually took effect.
        val order = inOrder(perkService, rewardSettlementService)
        order.verify(perkService).markNight1Triggered(gameId, setOf(immuneId))
        order.verify(rewardSettlementService).settle(gameId, WinnerSide.WEREWOLF)
    }

    @Test
    fun `night 1 - guard also protected the immune wolf target - no trigger is recorded`() {
        whenever(perkService.night1Immunity(gameId)).thenReturn(Night1Immunity(knife = setOf(immuneId)))
        val np = nightPhase(dayNumber = 1, wolfTarget = immuneId)
        np.guardTargetUserId = immuneId
        val ctx = GameContext(
            game(1), room(),
            listOf(player(wolfId, 1, PlayerRole.WEREWOLF), player(immuneId, 2), player("v2", 3)),
            nightPhase = np,
        )

        nightOrchestrator.resolveNightKills(ctx, np)

        // The guard save covered the attack — the perk was not decisive,
        // so no trigger; settlement gives the card back.
        verify(perkService, never()).markNight1Triggered(any(), any())
    }

    @Test
    fun `night 1 - witch antidote also saved the immune wolf target - no trigger is recorded`() {
        whenever(perkService.night1Immunity(gameId)).thenReturn(Night1Immunity(knife = setOf(immuneId)))
        val np = nightPhase(dayNumber = 1, wolfTarget = immuneId)
        np.witchAntidoteUsed = true
        val ctx = GameContext(
            game(1), room(),
            listOf(player(wolfId, 1, PlayerRole.WEREWOLF), player(immuneId, 2), player("v2", 3)),
            nightPhase = np,
        )

        nightOrchestrator.resolveNightKills(ctx, np)

        // The antidote covered the attack — the perk was not decisive,
        // so no trigger; settlement gives the card back.
        verify(perkService, never()).markNight1Triggered(any(), any())
    }

    @Test
    fun `night 2 - immunity no longer applies and no trigger is recorded`() {
        // Even though the user is still reported immune, day 2 ignores it.
        whenever(perkService.night1Immunity(gameId)).thenReturn(Night1Immunity(knife = setOf(immuneId)))
        val np = nightPhase(dayNumber = 2, wolfTarget = immuneId)
        val ctx = GameContext(
            game(2), room(),
            listOf(player(wolfId, 1, PlayerRole.WEREWOLF), player(immuneId, 2), player("v2", 3)),
            nightPhase = np,
        )

        nightOrchestrator.resolveNightKills(ctx, np)

        // The night-1 trigger guard (if dayNumber == 1) must not fire on a
        // later night — an immunity bought for night 1 never covers night 2+,
        // and a spurious trigger would make settlement use the card up instead of giving it back.
        verify(perkService, never()).markNight1Triggered(any(), any())
    }

    @Test
    fun `night 1 - witch poisons a 免毒 holder - holder lives and the trigger is recorded`() {
        whenever(perkService.night1Immunity(gameId)).thenReturn(Night1Immunity(poison = setOf(immuneId)))
        val np = nightPhase(dayNumber = 1, wolfTarget = "v2")
        np.witchPoisonTargetUserId = immuneId
        val ctx = GameContext(
            game(1), room(),
            listOf(player(wolfId, 1, PlayerRole.WEREWOLF), player(immuneId, 2), player("v2", 3)),
            nightPhase = np,
        )

        nightOrchestrator.resolveNightKills(ctx, np)

        verify(perkService).markNight1Triggered(gameId, setOf(immuneId))
    }

    // ── 首夜免查 blocks only the seer: other check-like skills still see the real role (spec rule 3) ──

    private fun checkCtx(np: NightPhase, vararg players: GamePlayer) =
        GameContext(game(1), room(), players.toList(), nightPhase = np, allNightPhases = listOf(np))

    private fun act(actor: String, type: ActionType, target: String) =
        com.werewolf.game.action.GameActionRequest(gameId = gameId, actorUserId = actor, actionType = type, targetUserId = target)

    @Test
    fun `night 1 - MEDIUM_CHECK on a check-immunity holder still shows the real role`() {
        whenever(perkService.night1CheckImmune(gameId)).thenReturn(setOf(immuneId))
        val np = NightPhase(gameId = gameId, dayNumber = 1).also { it.subPhase = NightSubPhase.MEDIUM_PICK }
        val ctx = checkCtx(np, player("medium:1", 1, PlayerRole.MEDIUM), player(immuneId, 2, PlayerRole.WITCH))

        val r = com.werewolf.game.role.MediumHandler(nightPhaseRepository).handle(act("medium:1", ActionType.MEDIUM_CHECK, immuneId), ctx)

        assertThat(r).isInstanceOf(com.werewolf.game.action.GameActionResult.Success::class.java)
        assertThat(np.mediumResultRole).isEqualTo(PlayerRole.WITCH)
    }

    @Test
    fun `night 1 - GARGOYLE_CHECK on a check-immunity holder still shows the real role`() {
        whenever(perkService.night1CheckImmune(gameId)).thenReturn(setOf(immuneId))
        val np = NightPhase(gameId = gameId, dayNumber = 1).also { it.subPhase = NightSubPhase.GARGOYLE_PICK }
        val ctx = checkCtx(
            np, player("gargoyle:1", 1, PlayerRole.GARGOYLE), player(wolfId, 3, PlayerRole.WEREWOLF), player(immuneId, 2, PlayerRole.WITCH),
        )

        val r = com.werewolf.game.role.GargoyleHandler(nightPhaseRepository).handle(act("gargoyle:1", ActionType.GARGOYLE_CHECK, immuneId), ctx)

        assertThat(r).isInstanceOf(com.werewolf.game.action.GameActionResult.Success::class.java)
        assertThat(np.gargoyleResultRole).isEqualTo(PlayerRole.WITCH)
    }

    @Test
    fun `night 1 - MECH_LEARN on a check-immunity holder still learns the real role`() {
        whenever(gamePlayerRepository.save(any<GamePlayer>())).thenAnswer { it.arguments[0] }
        whenever(perkService.night1CheckImmune(gameId)).thenReturn(setOf(immuneId))
        val np = NightPhase(gameId = gameId, dayNumber = 1).also { it.subPhase = NightSubPhase.MECH_WOLF_PICK }
        val mech = player("mech:1", 1, PlayerRole.MECHANICAL_WOLF)
        val ctx = checkCtx(np, mech, player(wolfId, 3, PlayerRole.WEREWOLF), player(immuneId, 2, PlayerRole.WITCH))

        val r = com.werewolf.game.role.MechanicalWolfHandler(nightPhaseRepository, gamePlayerRepository)
            .handle(act("mech:1", ActionType.MECH_LEARN, immuneId), ctx)

        assertThat(r).isInstanceOf(com.werewolf.game.action.GameActionResult.Success::class.java)
        assertThat(mech.learnedRole).isEqualTo(PlayerRole.WITCH)
    }
}
