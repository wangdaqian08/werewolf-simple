package com.werewolf.unit.role

import com.werewolf.game.DomainEvent
import com.werewolf.game.GameContext
import com.werewolf.game.action.GameActionRequest
import com.werewolf.game.action.GameActionResult
import com.werewolf.game.role.GuardHandler
import com.werewolf.game.role.SeerHandler
import com.werewolf.game.role.WerewolfHandler
import com.werewolf.game.role.WitchHandler
import com.werewolf.model.*
import com.werewolf.repository.NightPhaseRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*

@ExtendWith(MockitoExtension::class)
class RoleHandlerTest {

    @Mock lateinit var nightPhaseRepository: NightPhaseRepository
    @Mock lateinit var perkService: com.werewolf.service.PerkService


    private val gameId = 1
    private val hostId = "host:001"

    // ── Shared helpers ────────────────────────────────────────────────────────

    private fun game() = Game(roomId = 1, hostUserId = hostId).also {
        val f = Game::class.java.getDeclaredField("gameId"); f.isAccessible = true; f.set(it, gameId)
        it.phase = GamePhase.NIGHT
    }

    private fun room() = Room(roomCode = "ABCD", hostUserId = hostId, totalPlayers = 6)

    private fun player(userId: String, seat: Int, role: PlayerRole, alive: Boolean = true) =
        GamePlayer(gameId = gameId, userId = userId, seatIndex = seat, role = role).also { it.alive = alive }

    private fun nightPhase(
        subPhase: NightSubPhase,
        prevGuardTarget: String? = null,
        day: Int = 1,
    ) = NightPhase(gameId = gameId, dayNumber = day).also {
        it.subPhase = subPhase
        it.prevGuardTargetUserId = prevGuardTarget
    }

    private fun req(actorId: String, actionType: ActionType, target: String? = null, payload: Map<String, Any?> = emptyMap()) =
        GameActionRequest(gameId = gameId, actorUserId = actorId, actionType = actionType, targetUserId = target, payload = payload)

    // ── Wake order ────────────────────────────────────────────────────────────

    @Test
    fun `night handlers wake in @Order - mixed blood, gargoyle, wolves, wolf beauty, mech wolf, witch, seer, medium, gravekeeper, guard`() {
        val order = listOf(
            com.werewolf.game.role.MixedBloodHandler::class,
            com.werewolf.game.role.GargoyleHandler::class,
            WerewolfHandler::class,
            com.werewolf.game.role.WolfBeautyHandler::class,
            com.werewolf.game.role.MechanicalWolfHandler::class,
            WitchHandler::class,
            SeerHandler::class,
            com.werewolf.game.role.MediumHandler::class,
            com.werewolf.game.role.GravekeeperHandler::class,
            GuardHandler::class,
        ).map { it.java.getAnnotation(org.springframework.core.annotation.Order::class.java).value }

        assertThat(order).containsExactly(-1, 0, 1, 2, 3, 4, 5, 6, 7, 8)
    }

    // ── WerewolfHandler ───────────────────────────────────────────────────────

    @Nested
    inner class WerewolfHandlerTests {

        private lateinit var handler: WerewolfHandler

        @BeforeEach
        fun setUp() {
            handler = WerewolfHandler(nightPhaseRepository)
        }

        private fun wolfCtx(
            wolfAlive: Boolean = true,
            targetAlive: Boolean = true,
            noKillAllowed: Boolean = false,
        ): GameContext {
            val np = nightPhase(NightSubPhase.WEREWOLF_PICK)
            val wolf = player("wolf", 1, PlayerRole.WEREWOLF, wolfAlive)
            val victim = player("u2", 2, PlayerRole.VILLAGER, targetAlive)
            val room = room().also { it.config = GameConfig(noKillAllowed = noKillAllowed) }
            return GameContext(game(), room, listOf(wolf, victim), nightPhase = np)
        }

        @Test
        fun `wolf kill - rejected when actor is not a werewolf`() {
            val np = nightPhase(NightSubPhase.WEREWOLF_PICK)
            val villager = player("v1", 1, PlayerRole.VILLAGER)
            val ctx = GameContext(game(), room(), listOf(villager), nightPhase = np)
            val result = handler.handle(req("v1", ActionType.WOLF_KILL, "u2"), ctx)
            assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
            assertThat((result as GameActionResult.Rejected).reason).contains("werewolf")
        }

        @Test
        fun `wolf kill - rejected when actor is dead`() {
            val np = nightPhase(NightSubPhase.WEREWOLF_PICK)
            val deadWolf = player("wolf", 1, PlayerRole.WEREWOLF, alive = false)
            val ctx = GameContext(game(), room(), listOf(deadWolf), nightPhase = np)
            val result = handler.handle(req("wolf", ActionType.WOLF_KILL, "u2"), ctx)
            assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
            assertThat((result as GameActionResult.Rejected).reason).contains("dead")
        }

        @Test
        fun `wolf kill - rejected when target not found`() {
            val ctx = wolfCtx()
            val result = handler.handle(req("wolf", ActionType.WOLF_KILL, "nonexistent"), ctx)
            assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
            assertThat((result as GameActionResult.Rejected).reason).contains("not found")
        }

        @Test
        fun `wolf kill - an invalid target does not lock the teammates out`() {
            val ctx = wolfCtx()
            whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }

            assertThat(handler.handle(req("wolf", ActionType.WOLF_KILL, "nonexistent"), ctx))
                .isInstanceOf(GameActionResult.Rejected::class.java)
            assertThat(handler.handle(req("wolf", ActionType.WOLF_KILL, "u2"), ctx))
                .isInstanceOf(GameActionResult.Success::class.java)
        }

        @Test
        fun `wolf skip - rejected when 空刀 is not enabled for the room (default)`() {
            val ctx = wolfCtx()
            whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }

            val result = handler.handle(req("wolf", ActionType.WOLF_SKIP), ctx)

            assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
            // The wolves must still be able to pick a target afterwards.
            assertThat(handler.handle(req("wolf", ActionType.WOLF_KILL, "u2"), ctx))
                .isInstanceOf(GameActionResult.Success::class.java)
        }

        @Test
        fun `wolf skip - 空刀 clears any selection and locks the turn`() {
            val ctx = wolfCtx(noKillAllowed = true).also { it.nightPhase!!.wolfTargetUserId = "u2" }
            whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }

            val result = handler.handle(req("wolf", ActionType.WOLF_SKIP), ctx)

            assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
            assertThat(ctx.nightPhase!!.wolfTargetUserId).isNull()
            assertThat(handler.handle(req("wolf", ActionType.WOLF_SELECT, "u2"), ctx))
                .isInstanceOf(GameActionResult.Rejected::class.java)
        }

        @Test
        fun `wolf kill - sets wolfTargetUserId and saves on valid action`() {
            val ctx = wolfCtx()
            whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }

            val result = handler.handle(req("wolf", ActionType.WOLF_KILL, "u2"), ctx)

            assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
            val captor = argumentCaptor<NightPhase>()
            verify(nightPhaseRepository).save(captor.capture())
            assertThat(captor.firstValue.wolfTargetUserId).isEqualTo("u2")
        }

        @Test
        fun `wolf kill - accepts a fellow WEREWOLF as target (内刀 - no role check on the victim)`() {
            val np = nightPhase(NightSubPhase.WEREWOLF_PICK)
            val wolf1 = player("wolf1", 1, PlayerRole.WEREWOLF)
            val wolf2 = player("wolf2", 2, PlayerRole.WEREWOLF)
            val ctx = GameContext(game(), room(), listOf(wolf1, wolf2), nightPhase = np)
            whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }

            val result = handler.handle(req("wolf1", ActionType.WOLF_KILL, "wolf2"), ctx)

            assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
            val captor = argumentCaptor<NightPhase>()
            verify(nightPhaseRepository).save(captor.capture())
            assertThat(captor.firstValue.wolfTargetUserId).isEqualTo("wolf2")
        }


        @Test
        fun `wolf kill - a plain WEREWOLF may target itself (自刀)`() {
            val np = nightPhase(NightSubPhase.WEREWOLF_PICK)
            val wolf = player("wolf", 1, PlayerRole.WEREWOLF)
            val ctx = GameContext(game(), room(), listOf(wolf), nightPhase = np)
            whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }

            val result = handler.handle(req("wolf", ActionType.WOLF_KILL, "wolf"), ctx)

            assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
            val captor = argumentCaptor<NightPhase>()
            verify(nightPhaseRepository).save(captor.capture())
            assertThat(captor.firstValue.wolfTargetUserId).isEqualTo("wolf")
        }

        @Test
        fun `wolf kill - rejected when target is dead`() {
            val np = nightPhase(NightSubPhase.WEREWOLF_PICK)
            val wolf = player("wolf", 1, PlayerRole.WEREWOLF)
            val deadTarget = player("u2", 2, PlayerRole.VILLAGER, alive = false)
            val ctx = GameContext(game(), room(), listOf(wolf, deadTarget), nightPhase = np)
            val result = handler.handle(req("wolf", ActionType.WOLF_KILL, "u2"), ctx)
            assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        }

        @Test
        fun `wolf kill - WHITE_WOLF_KING kills with the wolves`() {
            val np = nightPhase(NightSubPhase.WEREWOLF_PICK)
            val king = player("king", 1, PlayerRole.WHITE_WOLF_KING)
            val victim = player("u2", 2, PlayerRole.VILLAGER)
            val ctx = GameContext(game(), room(), listOf(king, victim), nightPhase = np)
            whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }

            val result = handler.handle(req("king", ActionType.WOLF_KILL, "u2"), ctx)

            assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        }

        @Test
        fun `wolf select - WHITE_WOLF_KING selects with the wolves`() {
            val np = nightPhase(NightSubPhase.WEREWOLF_PICK)
            val king = player("king", 1, PlayerRole.WHITE_WOLF_KING)
            val victim = player("u2", 2, PlayerRole.VILLAGER)
            val ctx = GameContext(game(), room(), listOf(king, victim), nightPhase = np)
            whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }

            val result = handler.handle(req("king", ActionType.WOLF_SELECT, "u2"), ctx)

            assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        }

        @Test
        fun `wolf kill - second wolf kill rejected after first confirmed`() {
            val np = nightPhase(NightSubPhase.WEREWOLF_PICK)
            val wolf1 = player("wolf1", 1, PlayerRole.WEREWOLF)
            val wolf2 = player("wolf2", 2, PlayerRole.WEREWOLF)
            val target = player("u3", 3, PlayerRole.VILLAGER)
            val ctx = GameContext(game(), room(), listOf(wolf1, wolf2, target), nightPhase = np)
            whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }

            // First wolf kill succeeds
            val result1 = handler.handle(req("wolf1", ActionType.WOLF_KILL, "u3"), ctx)
            assertThat(result1).isInstanceOf(GameActionResult.Success::class.java)

            // Second wolf kill is rejected
            val result2 = handler.handle(req("wolf2", ActionType.WOLF_KILL, "u3"), ctx)
            assertThat(result2).isInstanceOf(GameActionResult.Rejected::class.java)
            assertThat((result2 as GameActionResult.Rejected).reason).contains("already confirmed")
        }

        @Test
        fun `wolf select - rejected after teammate's WOLF_KILL is confirmed (game-15 regression)`() {
            val np = nightPhase(NightSubPhase.WEREWOLF_PICK)
            val wolf1 = player("wolf1", 1, PlayerRole.WEREWOLF)
            val wolf2 = player("wolf2", 2, PlayerRole.WEREWOLF)
            val firstTarget = player("u3", 3, PlayerRole.VILLAGER)
            val secondTarget = player("u4", 4, PlayerRole.VILLAGER)
            val ctx = GameContext(game(), room(), listOf(wolf1, wolf2, firstTarget, secondTarget), nightPhase = np)
            whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }

            // wolf1 confirms kill on u3
            val killResult = handler.handle(req("wolf1", ActionType.WOLF_KILL, "u3"), ctx)
            assertThat(killResult).isInstanceOf(GameActionResult.Success::class.java)

            // wolf2 attempts to SELECT a different target — must be rejected,
            // wolfTargetUserId must NOT be overwritten.
            val selectResult = handler.handle(req("wolf2", ActionType.WOLF_SELECT, "u4"), ctx)
            assertThat(selectResult).isInstanceOf(GameActionResult.Rejected::class.java)
            assertThat((selectResult as GameActionResult.Rejected).reason).contains("already confirmed")

            // Only one save (from the WOLF_KILL); the rejected SELECT did not
            // touch the repository.
            val captor = argumentCaptor<NightPhase>()
            verify(nightPhaseRepository).save(captor.capture())
            assertThat(captor.firstValue.wolfTargetUserId).isEqualTo("u3")
        }

        @Test
        fun `wolf kill - lock resets for new night`() {
            val np = nightPhase(NightSubPhase.WEREWOLF_PICK)
            val wolf1 = player("wolf1", 1, PlayerRole.WEREWOLF)
            val target = player("u3", 3, PlayerRole.VILLAGER)
            val ctx = GameContext(game(), room(), listOf(wolf1, target), nightPhase = np)
            whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }

            // First kill succeeds
            handler.handle(req("wolf1", ActionType.WOLF_KILL, "u3"), ctx)

            // Reset lock (as NightOrchestrator would at start of new night)
            handler.resetKillLock(gameId)

            // Kill succeeds again after reset
            val result = handler.handle(req("wolf1", ActionType.WOLF_KILL, "u3"), ctx)
            assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        }

        @Test
        fun `wolf select - sets wolfTargetUserId and returns WolfSelectionChanged event`() {
            val ctx = wolfCtx()
            whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }

            val result = handler.handle(req("wolf", ActionType.WOLF_SELECT, "u2"), ctx)

            assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
            val success = result as GameActionResult.Success
            assertThat(success.events).hasSize(1)
            assertThat(success.events[0]).isInstanceOf(DomainEvent.WolfSelectionChanged::class.java)
            val event = success.events[0] as DomainEvent.WolfSelectionChanged
            assertThat(event.selectedTargetUserId).isEqualTo("u2")

            val captor = argumentCaptor<NightPhase>()
            verify(nightPhaseRepository).save(captor.capture())
            assertThat(captor.firstValue.wolfTargetUserId).isEqualTo("u2")
        }

        @Test
        fun `wolf select - rejected when actor is dead`() {
            val np = nightPhase(NightSubPhase.WEREWOLF_PICK)
            val deadWolf = player("wolf", 1, PlayerRole.WEREWOLF, alive = false)
            val ctx = GameContext(game(), room(), listOf(deadWolf), nightPhase = np)
            val result = handler.handle(req("wolf", ActionType.WOLF_SELECT, "u2"), ctx)
            assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
            assertThat((result as GameActionResult.Rejected).reason).contains("dead")
        }

        @Test
        fun `wolf select - rejected when target is dead`() {
            val np = nightPhase(NightSubPhase.WEREWOLF_PICK)
            val wolf = player("wolf", 1, PlayerRole.WEREWOLF)
            val deadTarget = player("u2", 2, PlayerRole.VILLAGER, alive = false)
            val ctx = GameContext(game(), room(), listOf(wolf, deadTarget), nightPhase = np)
            val result = handler.handle(req("wolf", ActionType.WOLF_SELECT, "u2"), ctx)
            assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        }

        @Test
        fun `wolf select - rejected when actor is not werewolf`() {
            val np = nightPhase(NightSubPhase.WEREWOLF_PICK)
            val villager = player("v1", 1, PlayerRole.VILLAGER)
            val ctx = GameContext(game(), room(), listOf(villager), nightPhase = np)
            val result = handler.handle(req("v1", ActionType.WOLF_SELECT, "u2"), ctx)
            assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
            assertThat((result as GameActionResult.Rejected).reason).contains("werewolf")
        }

        @Test
        fun `wolf kill - rejected when not in WEREWOLF_PICK sub-phase`() {
            val np = nightPhase(NightSubPhase.SEER_PICK)
            val wolf = player("wolf", 1, PlayerRole.WEREWOLF)
            val target = player("u2", 2, PlayerRole.VILLAGER)
            val ctx = GameContext(game(), room(), listOf(wolf, target), nightPhase = np)
            val result = handler.handle(req("wolf", ActionType.WOLF_KILL, "u2"), ctx)
            assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
            assertThat((result as GameActionResult.Rejected).reason).contains("WEREWOLF_PICK")
        }

        @Test
        fun `wolf select - rejected when not in WEREWOLF_PICK sub-phase`() {
            val np = nightPhase(NightSubPhase.SEER_PICK)
            val wolf = player("wolf", 1, PlayerRole.WEREWOLF)
            val target = player("u2", 2, PlayerRole.VILLAGER)
            val ctx = GameContext(game(), room(), listOf(wolf, target), nightPhase = np)
            val result = handler.handle(req("wolf", ActionType.WOLF_SELECT, "u2"), ctx)
            assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
            assertThat((result as GameActionResult.Rejected).reason).contains("WEREWOLF_PICK")
        }
    }

    // ── SeerHandler ───────────────────────────────────────────────────────────

    @Nested
    inner class SeerHandlerTests {

        private lateinit var handler: SeerHandler

        @BeforeEach
        fun setUp() {
            handler = SeerHandler(nightPhaseRepository, perkService)
        }

        private fun seerCtx(
            subPhase: NightSubPhase = NightSubPhase.SEER_PICK,
            targetRole: PlayerRole = PlayerRole.VILLAGER,
            day: Int = 1,
        ): GameContext {
            val np = nightPhase(subPhase, day = day)
            val seer = player("seer", 1, PlayerRole.SEER)
            val target = player("u2", 2, targetRole)
            return GameContext(game(), room(), listOf(seer, target), nightPhase = np)
        }

        @Test
        fun `seer check - detects werewolf target correctly`() {
            val ctx = seerCtx(targetRole = PlayerRole.WEREWOLF)
            whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }

            val result = handler.handle(req("seer", ActionType.SEER_CHECK, "u2"), ctx)

            assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
            val events = (result as GameActionResult.Success).events
            assertThat(events).hasSize(1)
            val seerResult = events[0] as DomainEvent.SeerResult
            assertThat(seerResult.checkedUserId).isEqualTo("u2")
            assertThat(seerResult.isWerewolf).isTrue()
        }

        @Test
        fun `seer check on night 1 of a check-immunity holder gives no result`() {
            val ctx = seerCtx(targetRole = PlayerRole.WEREWOLF)
            whenever(perkService.night1CheckImmune(gameId)).thenReturn(setOf("u2"))
            whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }

            val result = handler.handle(req("seer", ActionType.SEER_CHECK, "u2"), ctx)

            assertThat(ctx.nightPhase!!.seerCheckedUserId).isEqualTo("u2")
            assertThat(ctx.nightPhase!!.seerResultIsWerewolf).isNull()
            assertThat((result as GameActionResult.Success).events).containsExactly(DomainEvent.SeerResult(gameId, "u2", null))
            verify(perkService).markCheckImmunityTriggered(gameId, "u2")
        }

        @Test
        fun `seer check on night 1 of a good check-immunity holder gives no result`() {
            val ctx = seerCtx(targetRole = PlayerRole.VILLAGER)
            whenever(perkService.night1CheckImmune(gameId)).thenReturn(setOf("u2"))
            whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }

            val result = handler.handle(req("seer", ActionType.SEER_CHECK, "u2"), ctx)

            assertThat(ctx.nightPhase!!.seerResultIsWerewolf).isNull()
            assertThat((result as GameActionResult.Success).events).containsExactly(DomainEvent.SeerResult(gameId, "u2", null))
        }

        @Test
        fun `seer check on night 2 of a check-immunity holder gives the real result`() {
            val ctx = seerCtx(targetRole = PlayerRole.WEREWOLF, day = 2)
            org.mockito.Mockito.lenient().`when`(perkService.night1CheckImmune(gameId)).thenReturn(setOf("u2"))
            whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }

            val result = handler.handle(req("seer", ActionType.SEER_CHECK, "u2"), ctx)

            assertThat(ctx.nightPhase!!.seerResultIsWerewolf).isTrue()
            assertThat((result as GameActionResult.Success).events).containsExactly(DomainEvent.SeerResult(gameId, "u2", true))
            verify(perkService, never()).markCheckImmunityTriggered(any(), any())
        }

        @Test
        fun `seer check on night 1 of a non-holder gives the real result`() {
            val ctx = seerCtx(targetRole = PlayerRole.WEREWOLF)
            whenever(perkService.night1CheckImmune(gameId)).thenReturn(setOf("someone-else"))
            whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }

            handler.handle(req("seer", ActionType.SEER_CHECK, "u2"), ctx)

            assertThat(ctx.nightPhase!!.seerResultIsWerewolf).isTrue()
            verify(perkService, never()).markCheckImmunityTriggered(any(), any())
        }

        @Test
        fun `seer check - detects villager target correctly`() {
            val ctx = seerCtx(targetRole = PlayerRole.VILLAGER)
            whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }

            val result = handler.handle(req("seer", ActionType.SEER_CHECK, "u2"), ctx)

            assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
            val seerResult = (result as GameActionResult.Success).events[0] as DomainEvent.SeerResult
            assertThat(seerResult.isWerewolf).isFalse()
        }

        @Test
        fun `seer sees MIXED_BLOOD as not a werewolf`() {
            val ctx = seerCtx(targetRole = PlayerRole.MIXED_BLOOD)
            whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }

            val result = handler.handle(req("seer", ActionType.SEER_CHECK, "u2"), ctx)

            val seerResult = (result as GameActionResult.Success).events[0] as DomainEvent.SeerResult
            assertThat(seerResult.isWerewolf).isFalse()
        }

        @Test
        fun `G7 - seer sees the GARGOYLE as a werewolf`() {
            val ctx = seerCtx(targetRole = PlayerRole.GARGOYLE)
            whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }

            val result = handler.handle(req("seer", ActionType.SEER_CHECK, "u2"), ctx)

            val seerResult = (result as GameActionResult.Success).events[0] as DomainEvent.SeerResult
            assertThat(seerResult.isWerewolf).isTrue()
        }

        @Test
        fun `seer check - WHITE_WOLF_KING reads as werewolf`() {
            val ctx = seerCtx(targetRole = PlayerRole.WHITE_WOLF_KING)
            whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }

            val result = handler.handle(req("seer", ActionType.SEER_CHECK, "u2"), ctx)

            val seerResult = (result as GameActionResult.Success).events[0] as DomainEvent.SeerResult
            assertThat(seerResult.isWerewolf).isTrue()
        }


        @Test
        fun `seer check - BLACK_WOLF_KING reads as werewolf`() {
            val ctx = seerCtx(targetRole = PlayerRole.BLACK_WOLF_KING)
            whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }

            val result = handler.handle(req("seer", ActionType.SEER_CHECK, "u2"), ctx)

            val seerResult = (result as GameActionResult.Success).events[0] as DomainEvent.SeerResult
            assertThat(seerResult.isWerewolf).isTrue()
        }

        @Test
        fun `seer sees KNIGHT as good`() {
            val ctx = seerCtx(targetRole = PlayerRole.KNIGHT)
            whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }

            val result = handler.handle(req("seer", ActionType.SEER_CHECK, "u2"), ctx)

            val seerResult = (result as GameActionResult.Success).events[0] as DomainEvent.SeerResult
            assertThat(seerResult.isWerewolf).isFalse()
        }

        @Test
        fun `seer sees GRAVEKEEPER as good`() {
            val ctx = seerCtx(targetRole = PlayerRole.GRAVEKEEPER)
            whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }

            val result = handler.handle(req("seer", ActionType.SEER_CHECK, "u2"), ctx)

            val seerResult = (result as GameActionResult.Success).events[0] as DomainEvent.SeerResult
            assertThat(seerResult.isWerewolf).isFalse()
        }

        @Test
        fun `seer check - rejected when target is dead`() {
            val np = nightPhase(NightSubPhase.SEER_PICK)
            val seer = player("seer", 1, PlayerRole.SEER)
            val dead = player("u2", 2, PlayerRole.WEREWOLF, alive = false)
            val ctx = GameContext(game(), room(), listOf(seer, dead), nightPhase = np)
            val result = handler.handle(req("seer", ActionType.SEER_CHECK, "u2"), ctx)
            assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        }

        @Test
        fun `seer check - rejected when actor is a villager`() {
            val np = nightPhase(NightSubPhase.SEER_PICK)
            val villager = player("v1", 1, PlayerRole.VILLAGER)
            val target = player("u2", 2, PlayerRole.WEREWOLF)
            val ctx = GameContext(game(), room(), listOf(villager, target), nightPhase = np)
            val result = handler.handle(req("v1", ActionType.SEER_CHECK, "u2"), ctx)
            assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        }

        @Test
        fun `seer check - saves seerCheckedUserId and seerResultIsWerewolf`() {
            val ctx = seerCtx(targetRole = PlayerRole.WEREWOLF)
            whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }

            handler.handle(req("seer", ActionType.SEER_CHECK, "u2"), ctx)

            val captor = argumentCaptor<NightPhase>()
            verify(nightPhaseRepository).save(captor.capture())
            assertThat(captor.firstValue.seerCheckedUserId).isEqualTo("u2")
            assertThat(captor.firstValue.seerResultIsWerewolf).isTrue()
        }

        @Test
        fun `seer check - rejected when seer checks themselves`() {
            val ctx = seerCtx()
            val result = handler.handle(req("seer", ActionType.SEER_CHECK, "seer"), ctx)
            assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
            assertThat((result as GameActionResult.Rejected).reason).contains("Cannot check yourself")
            verifyNoInteractions(nightPhaseRepository)
        }

        @Test
        fun `seer confirm - succeeds without side effects`() {
            val ctx = seerCtx(subPhase = NightSubPhase.SEER_RESULT)
            val result = handler.handle(req("seer", ActionType.SEER_CONFIRM), ctx)
            assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
            assertThat((result as GameActionResult.Success).events).isEmpty()
            verifyNoInteractions(nightPhaseRepository)
        }
    }

    // ── WitchHandler ──────────────────────────────────────────────────────────

    @Nested
    inner class WitchHandlerTests {

        private lateinit var handler: WitchHandler

        @BeforeEach
        fun setUp() {
            handler = WitchHandler(nightPhaseRepository)
        }

        private fun witchCtx(
            allNightPhases: List<NightPhase> = emptyList(),
            wolfTarget: String? = "u2",
            dayNumber: Int = 1,
        ): GameContext {
            val np = NightPhase(gameId = gameId, dayNumber = dayNumber).also {
                it.subPhase = NightSubPhase.WITCH_ACT
                it.wolfTargetUserId = wolfTarget
            }
            val witch = player("witch", 1, PlayerRole.WITCH)
            val victim = player("u2", 2, PlayerRole.VILLAGER)
            val other = player("u3", 3, PlayerRole.VILLAGER)
            return GameContext(game(), room(), listOf(witch, victim, other), nightPhase = np, allNightPhases = allNightPhases)
        }

        @Test
        fun `witch antidote - rejected when antidote already used in previous round`() {
            // id=1 so it.id != nightPhase.id (null) evaluates true, making antidoteEverUsed=true
            val previousNight = NightPhase(id = 1, gameId = gameId, dayNumber = 1).also {
                it.witchAntidoteUsed = true
            }
            val ctx = witchCtx(allNightPhases = listOf(previousNight))
            val result = handler.handle(req("witch", ActionType.WITCH_ACT, payload = mapOf("useAntidote" to true)), ctx)
            assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
            assertThat((result as GameActionResult.Rejected).reason).contains("Antidote already used")
        }

        @Test
        fun `witch - rejected when using antidote and poison on the same night`() {
            val ctx = witchCtx()
            val result = handler.handle(
                req("witch", ActionType.WITCH_ACT, payload = mapOf("useAntidote" to true, "poisonTargetUserId" to "u3")),
                ctx,
            )
            assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
            assertThat((result as GameActionResult.Rejected).reason).contains("antidote and poison")
        }

        @Test
        fun `witch antidote - self-save allowed on night 1`() {
            val ctx = witchCtx(wolfTarget = "witch")
            whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }
            val result = handler.handle(req("witch", ActionType.WITCH_ACT, payload = mapOf("useAntidote" to true)), ctx)
            assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        }

        @Test
        fun `witch antidote - self-save rejected after night 1`() {
            val ctx = witchCtx(wolfTarget = "witch", dayNumber = 2)
            val result = handler.handle(req("witch", ActionType.WITCH_ACT, payload = mapOf("useAntidote" to true)), ctx)
            assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
            assertThat((result as GameActionResult.Rejected).reason).contains("night 1")
        }

        @Test
        fun `witch antidote - rejected when the wolves chose no target (空刀)`() {
            val ctx = witchCtx(wolfTarget = null)
            val result = handler.handle(req("witch", ActionType.WITCH_ACT, payload = mapOf("useAntidote" to true)), ctx)
            assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        }

        @Test
        fun `witch poison - rejected on herself`() {
            val ctx = witchCtx()
            val result = handler.handle(
                req("witch", ActionType.WITCH_ACT, payload = mapOf("poisonTargetUserId" to "witch")),
                ctx,
            )
            assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        }

        @Test
        fun `witch antidote - sets witchAntidoteUsed and saves`() {
            val ctx = witchCtx()
            whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }

            val result = handler.handle(req("witch", ActionType.WITCH_ACT, payload = mapOf("useAntidote" to true)), ctx)

            assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
            val captor = argumentCaptor<NightPhase>()
            verify(nightPhaseRepository).save(captor.capture())
            assertThat(captor.firstValue.witchAntidoteUsed).isTrue()
        }

        @Test
        fun `witch poison - sets witchPoisonTargetUserId and saves`() {
            val ctx = witchCtx()
            whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }

            val result = handler.handle(
                req("witch", ActionType.WITCH_ACT, payload = mapOf("poisonTargetUserId" to "u3")),
                ctx,
            )

            assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
            val captor = argumentCaptor<NightPhase>()
            verify(nightPhaseRepository).save(captor.capture())
            assertThat(captor.firstValue.witchPoisonTargetUserId).isEqualTo("u3")
        }

        @Test
        fun `witch no action - succeeds and saves without changing fields`() {
            val ctx = witchCtx()
            whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }

            val result = handler.handle(req("witch", ActionType.WITCH_ACT, payload = emptyMap()), ctx)

            assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
            val captor = argumentCaptor<NightPhase>()
            verify(nightPhaseRepository).save(captor.capture())
            assertThat(captor.firstValue.witchAntidoteUsed).isFalse()
            assertThat(captor.firstValue.witchPoisonTargetUserId).isNull()
        }
    }

    // ── GuardHandler ──────────────────────────────────────────────────────────

    @Nested
    inner class GuardHandlerTests {

        private lateinit var handler: GuardHandler

        @BeforeEach
        fun setUp() {
            handler = GuardHandler(nightPhaseRepository)
        }

        private fun guardCtx(prevTarget: String? = null, guardSkipAllowed: Boolean = false): GameContext {
            val np = nightPhase(NightSubPhase.GUARD_PICK, prevGuardTarget = prevTarget)
            val guard = player("guard", 1, PlayerRole.GUARD)
            val target = player("u2", 2, PlayerRole.VILLAGER)
            val room = room().also { it.config = GameConfig(guardSkipAllowed = guardSkipAllowed) }
            return GameContext(game(), room, listOf(guard, target), nightPhase = np)
        }

        @Test
        fun `guard protect - rejected when same target as previous night`() {
            val ctx = guardCtx(prevTarget = "u2")
            val result = handler.handle(req("guard", ActionType.GUARD_PROTECT, "u2"), ctx)
            assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
            assertThat((result as GameActionResult.Rejected).reason).contains("same player two nights")
        }

        @Test
        fun `guard protect - sets guardTargetUserId when different target`() {
            val ctx = guardCtx(prevTarget = "u3") // previous was someone else
            whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }

            val result = handler.handle(req("guard", ActionType.GUARD_PROTECT, "u2"), ctx)

            assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
            val captor = argumentCaptor<NightPhase>()
            verify(nightPhaseRepository).save(captor.capture())
            assertThat(captor.firstValue.guardTargetUserId).isEqualTo("u2")
        }

        @Test
        fun `guard skip - rejected when 空守 is not enabled in the room`() {
            val ctx = guardCtx()

            val result = handler.handle(req("guard", ActionType.GUARD_SKIP), ctx)

            assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
            verify(nightPhaseRepository, never()).save(any<NightPhase>())
        }

        @Test
        fun `guard skip - sets guardTargetUserId to null`() {
            val ctx = guardCtx(guardSkipAllowed = true)
            whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }

            val result = handler.handle(req("guard", ActionType.GUARD_SKIP), ctx)

            assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
            val captor = argumentCaptor<NightPhase>()
            verify(nightPhaseRepository).save(captor.capture())
            assertThat(captor.firstValue.guardTargetUserId).isNull()
        }

        @Test
        fun `guard protect - allowed when guard protects themselves`() {
            val np = nightPhase(NightSubPhase.GUARD_PICK)
            val guard = player("guard", 1, PlayerRole.GUARD)
            val ctx = GameContext(game(), room(), listOf(guard), nightPhase = np)
            whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }

            val result = handler.handle(req("guard", ActionType.GUARD_PROTECT, "guard"), ctx)

            assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
            val captor = argumentCaptor<NightPhase>()
            verify(nightPhaseRepository).save(captor.capture())
            assertThat(captor.firstValue.guardTargetUserId).isEqualTo("guard")
        }


        @Test
        fun `guard protect - rejected when target is dead`() {
            val np = nightPhase(NightSubPhase.GUARD_PICK)
            val guard = player("guard", 1, PlayerRole.GUARD)
            val dead = player("u2", 2, PlayerRole.VILLAGER, alive = false)
            val ctx = GameContext(game(), room(), listOf(guard, dead), nightPhase = np)
            val result = handler.handle(req("guard", ActionType.GUARD_PROTECT, "u2"), ctx)
            assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        }

        @Test
        fun `guard protect - rejected when actor is a villager`() {
            val np = nightPhase(NightSubPhase.GUARD_PICK)
            val villager = player("v1", 1, PlayerRole.VILLAGER)
            val target = player("u2", 2, PlayerRole.VILLAGER)
            val ctx = GameContext(game(), room(), listOf(villager, target), nightPhase = np)
            val result = handler.handle(req("v1", ActionType.GUARD_PROTECT, "u2"), ctx)
            assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        }

        @Test
        fun `guard protect - rejected when guard protects themselves on consecutive night`() {
            // Guard protected themselves last night, cannot do it again
            val np = nightPhase(NightSubPhase.GUARD_PICK, prevGuardTarget = "guard")
            val guard = player("guard", 1, PlayerRole.GUARD)
            val ctx = GameContext(game(), room(), listOf(guard), nightPhase = np)

            val result = handler.handle(req("guard", ActionType.GUARD_PROTECT, "guard"), ctx)

            assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
            assertThat((result as GameActionResult.Rejected).reason).contains("same player two nights")
        }

        @Test
        fun `guard protect - allowed on first night with no previous target`() {
            val np = nightPhase(NightSubPhase.GUARD_PICK, prevGuardTarget = null)
            val guard = player("guard", 1, PlayerRole.GUARD)
            val target = player("u2", 2, PlayerRole.VILLAGER)
            val ctx = GameContext(game(), room(), listOf(guard, target), nightPhase = np)
            whenever(nightPhaseRepository.save(any<NightPhase>())).thenAnswer { it.arguments[0] }

            val result = handler.handle(req("guard", ActionType.GUARD_PROTECT, "u2"), ctx)

            assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        }

        @Test
        fun `guard protect - rejected when not in GUARD_PICK sub-phase`() {
            val np = nightPhase(NightSubPhase.WEREWOLF_PICK)
            val guard = player("guard", 1, PlayerRole.GUARD)
            val target = player("u2", 2, PlayerRole.VILLAGER)
            val ctx = GameContext(game(), room(), listOf(guard, target), nightPhase = np)
            val result = handler.handle(req("guard", ActionType.GUARD_PROTECT, "u2"), ctx)
            assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
            assertThat((result as GameActionResult.Rejected).reason).contains("GUARD_PICK")
        }
    }
}
