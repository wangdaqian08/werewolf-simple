package com.werewolf.unit.role

import com.werewolf.game.GameContext
import com.werewolf.game.action.GameActionRequest
import com.werewolf.game.action.GameActionResult
import com.werewolf.game.role.WerewolfHandler
import com.werewolf.model.*
import com.werewolf.repository.NightPhaseRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness

/** The mechanical wolf is wolf-side but outside the pack: it kills only once no pack wolf is alive. */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class WerewolfHandlerPackTest {

    @Mock lateinit var nightPhaseRepository: NightPhaseRepository

    private val gameId = 1

    private fun player(userId: String, seat: Int, role: PlayerRole, alive: Boolean = true) =
        GamePlayer(gameId = gameId, userId = userId, seatIndex = seat, role = role).also { it.alive = alive }

    private fun ctx(vararg players: GamePlayer, subPhase: NightSubPhase = NightSubPhase.WEREWOLF_PICK, room: Room? = null): GameContext {
        val game = Game(roomId = 1, hostUserId = "host").also {
            val f = Game::class.java.getDeclaredField("gameId"); f.isAccessible = true; f.set(it, gameId)
            it.phase = GamePhase.NIGHT
        }
        val np = NightPhase(gameId = gameId, dayNumber = 1).also { it.subPhase = subPhase }
        return GameContext(game, room ?: Room(roomCode = "ABCD", hostUserId = "host", totalPlayers = 6), players.toList(), nightPhase = np)
    }

    private fun kill(actor: String, target: String = "v", type: ActionType = ActionType.WOLF_KILL) =
        GameActionRequest(gameId = gameId, actorUserId = actor, actionType = type, targetUserId = target)

    @Test
    fun `mechanical wolf cannot WOLF_KILL while a pack wolf lives`() {
        val c = ctx(player("w", 1, PlayerRole.WEREWOLF), player("m", 2, PlayerRole.MECHANICAL_WOLF), player("v", 3, PlayerRole.VILLAGER))

        val result = WerewolfHandler(nightPhaseRepository).handle(kill("m"), c)

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat(c.nightPhase?.wolfTargetUserId).isNull()
    }

    private fun lonePlayers() = arrayOf(
        player("w", 1, PlayerRole.WEREWOLF, alive = false), player("m", 2, PlayerRole.MECHANICAL_WOLF),
        player("v", 3, PlayerRole.VILLAGER), player("v2", 4, PlayerRole.VILLAGER),
    )

    @Test
    fun `lone mechanical wolf does not kill in WEREWOLF_PICK - that turn is not its`() {
        val c = ctx(*lonePlayers())

        assertThat(WerewolfHandler(nightPhaseRepository).handle(kill("m"), c)).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat(c.nightPhase?.wolfTargetUserId).isNull()
    }

    @Test
    fun `lone mechanical wolf kills once, in its own turn MECH_WOLF_PICK`() {
        val c = ctx(*lonePlayers(), subPhase = NightSubPhase.MECH_WOLF_PICK)
        val handler = WerewolfHandler(nightPhaseRepository)

        assertThat(handler.handle(kill("m"), c)).isInstanceOf(GameActionResult.Success::class.java)
        assertThat(c.nightPhase?.wolfTargetUserId).isEqualTo("v")
        assertThat(handler.handle(kill("m", target = "v2"), c)).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat(c.nightPhase?.wolfTargetUserId).isEqualTo("v")
    }

    @Test
    fun `lone mechanical wolf may not 空刀 or share a selection in MECH_WOLF_PICK, even with 空刀 on`() {
        val room = Room(roomCode = "ABCD", hostUserId = "host", totalPlayers = 6).also { it.config = GameConfig(noKillAllowed = true) }
        val c = ctx(*lonePlayers(), subPhase = NightSubPhase.MECH_WOLF_PICK, room = room)
        val handler = WerewolfHandler(nightPhaseRepository)

        assertThat(handler.handle(kill("m", type = ActionType.WOLF_SKIP), c)).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat(handler.handle(kill("m", type = ActionType.WOLF_SELECT), c)).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat(c.nightPhase?.wolfTargetUserId).isNull()
    }

    @Test
    fun `a living 白狼王, 黑狼王 or 狼美人 still attacks in WEREWOLF_PICK, so the mechanical wolf does not kill`() {
        for (role in listOf(PlayerRole.WHITE_WOLF_KING, PlayerRole.BLACK_WOLF_KING, PlayerRole.WOLF_BEAUTY)) {
            val players = arrayOf(
                player("w", 1, PlayerRole.WEREWOLF, alive = false), player("k", 2, role),
                player("m", 3, PlayerRole.MECHANICAL_WOLF), player("v", 4, PlayerRole.VILLAGER),
            )
            val pick = ctx(*players)
            val handler = WerewolfHandler(nightPhaseRepository)

            assertThat(handler.handle(kill("m"), pick)).describedAs("$role alive: mech in WEREWOLF_PICK").isInstanceOf(GameActionResult.Rejected::class.java)
            assertThat(handler.handle(kill("k"), pick)).describedAs("$role attacks").isInstanceOf(GameActionResult.Success::class.java)
            assertThat(pick.nightPhase?.wolfTargetUserId).isEqualTo("v")

            val mechTurn = ctx(*players, subPhase = NightSubPhase.MECH_WOLF_PICK)
            assertThat(WerewolfHandler(nightPhaseRepository).handle(kill("m"), mechTurn))
                .describedAs("$role alive: mech in its own turn").isInstanceOf(GameActionResult.Rejected::class.java)
        }
    }

    @Test
    fun `nobody but the lone mechanical wolf kills in MECH_WOLF_PICK`() {
        val c = ctx(
            player("w", 1, PlayerRole.WEREWOLF), player("m", 2, PlayerRole.MECHANICAL_WOLF), player("v", 3, PlayerRole.VILLAGER),
            subPhase = NightSubPhase.MECH_WOLF_PICK,
        )
        val handler = WerewolfHandler(nightPhaseRepository)

        assertThat(handler.handle(kill("m"), c)).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat(handler.handle(kill("w"), c)).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat(c.nightPhase?.wolfTargetUserId).isNull()
    }

    @Test
    fun `G8 - the gargoyle cannot WOLF_KILL while a pack wolf lives`() {
        val c = ctx(player("w", 1, PlayerRole.WEREWOLF), player("g", 2, PlayerRole.GARGOYLE), player("v", 3, PlayerRole.VILLAGER))

        val result = WerewolfHandler(nightPhaseRepository).handle(kill("g"), c)

        assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat((result as GameActionResult.Rejected).reason).doesNotContain("mechanical")
        assertThat(c.nightPhase?.wolfTargetUserId).isNull()
    }

    @Test
    fun `G8 - the gargoyle cannot WOLF_KILL while a wolf king lives`() {
        val c = ctx(player("k", 1, PlayerRole.BLACK_WOLF_KING), player("g", 2, PlayerRole.GARGOYLE), player("v", 3, PlayerRole.VILLAGER))

        assertThat(WerewolfHandler(nightPhaseRepository).handle(kill("g"), c)).isInstanceOf(GameActionResult.Rejected::class.java)
    }

    @Test
    fun `M6 - a living MIXED_BLOOD is no pack teammate, the lone gargoyle still kills and the mixed blood cannot`() {
        val c = ctx(
            player("w", 1, PlayerRole.WEREWOLF, alive = false), player("g", 2, PlayerRole.GARGOYLE),
            player("m", 3, PlayerRole.MIXED_BLOOD), player("v", 4, PlayerRole.VILLAGER),
            subPhase = NightSubPhase.GARGOYLE_RESULT,
        )
        val handler = WerewolfHandler(nightPhaseRepository)

        assertThat(handler.handle(kill("m"), c)).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat(handler.handle(kill("g"), c)).isInstanceOf(GameActionResult.Success::class.java)
    }

    @Test
    fun `G8 - the lone gargoyle kills once every other wolf is gone, in its own turn GARGOYLE_RESULT`() {
        val players = arrayOf(
            player("w", 1, PlayerRole.WEREWOLF, alive = false), player("g", 2, PlayerRole.GARGOYLE),
            player("v", 3, PlayerRole.VILLAGER), player("v2", 4, PlayerRole.VILLAGER),
        )
        val wolfTurn = ctx(*players)
        assertThat(WerewolfHandler(nightPhaseRepository).handle(kill("g"), wolfTurn))
            .describedAs("not in WEREWOLF_PICK").isInstanceOf(GameActionResult.Rejected::class.java)

        val checkTurn = ctx(*players, subPhase = NightSubPhase.GARGOYLE_PICK)
        assertThat(WerewolfHandler(nightPhaseRepository).handle(kill("g"), checkTurn))
            .describedAs("not before its check (先验后刀)").isInstanceOf(GameActionResult.Rejected::class.java)

        val c = ctx(*players, subPhase = NightSubPhase.GARGOYLE_RESULT)
        val handler = WerewolfHandler(nightPhaseRepository)
        assertThat(handler.handle(kill("g"), c)).isInstanceOf(GameActionResult.Success::class.java)
        assertThat(c.nightPhase?.wolfTargetUserId).isEqualTo("v")
        assertThat(handler.handle(kill("g", target = "v2"), c)).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat(c.nightPhase?.wolfTargetUserId).isEqualTo("v")
    }

    @Test
    fun `G8 - the lone gargoyle may not 空刀, even with 空刀 on, and kills only in its own sub-phase`() {
        val room = Room(roomCode = "ABCD", hostUserId = "host", totalPlayers = 6).also { it.config = GameConfig(noKillAllowed = true) }
        val players = arrayOf(
            player("w", 1, PlayerRole.WEREWOLF, alive = false), player("g", 2, PlayerRole.GARGOYLE),
            player("v", 3, PlayerRole.VILLAGER),
        )
        val c = ctx(*players, subPhase = NightSubPhase.GARGOYLE_RESULT, room = room)
        assertThat(WerewolfHandler(nightPhaseRepository).handle(kill("g", type = ActionType.WOLF_SKIP), c))
            .isInstanceOf(GameActionResult.Rejected::class.java)
        // MECH_WOLF_PICK is the mechanical wolf's kill sub-phase, not the gargoyle's.
        val mechTurn = ctx(*players, subPhase = NightSubPhase.MECH_WOLF_PICK)
        assertThat(WerewolfHandler(nightPhaseRepository).handle(kill("g"), mechTurn)).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat(c.nightPhase?.wolfTargetUserId).isNull()
        assertThat(mechTurn.nightPhase?.wolfTargetUserId).isNull()
    }

    @Test
    fun `G2 - pack wolf may pick the living gargoyle as the kill target`() {
        val c = ctx(player("w", 1, PlayerRole.WEREWOLF), player("g", 2, PlayerRole.GARGOYLE), player("v", 3, PlayerRole.VILLAGER))

        val result = WerewolfHandler(nightPhaseRepository).handle(kill("w", target = "g"), c)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        assertThat(c.nightPhase?.wolfTargetUserId).isEqualTo("g")
    }

    @Test
    fun `pack wolf still kills`() {
        val c = ctx(player("w", 1, PlayerRole.WEREWOLF), player("m", 2, PlayerRole.MECHANICAL_WOLF), player("v", 3, PlayerRole.VILLAGER))

        val result = WerewolfHandler(nightPhaseRepository).handle(kill("w"), c)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        assertThat(c.nightPhase?.wolfTargetUserId).isEqualTo("v")
    }

    @Test
    fun `pack wolf may pick the living mechanical wolf as the kill target`() {
        val c = ctx(player("w", 1, PlayerRole.WEREWOLF), player("m", 2, PlayerRole.MECHANICAL_WOLF), player("v", 3, PlayerRole.VILLAGER))

        val result = WerewolfHandler(nightPhaseRepository).handle(kill("w", target = "m"), c)

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        assertThat(c.nightPhase?.wolfTargetUserId).isEqualTo("m")
    }

    @Test
    fun `W8 - the pack cannot WOLF_KILL or WOLF_SELECT the wolf beauty, and the kill stays open`() {
        val c = ctx(player("w", 1, PlayerRole.WEREWOLF), player("b", 2, PlayerRole.WOLF_BEAUTY), player("v", 3, PlayerRole.VILLAGER))
        val handler = WerewolfHandler(nightPhaseRepository)

        val killBeauty = handler.handle(kill("w", "b"), c)
        val selectBeauty = handler.handle(kill("w", "b").copy(actionType = ActionType.WOLF_SELECT), c)

        assertThat(killBeauty).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat((killBeauty as GameActionResult.Rejected).reason).isEqualTo("The Wolf Beauty cannot be knifed")
        assertThat(selectBeauty).isInstanceOf(GameActionResult.Rejected::class.java)
        assertThat(c.nightPhase?.wolfTargetUserId).isNull()
        // the rejection did not lock the kill: a valid one still goes through
        assertThat(handler.handle(kill("w", "v"), c)).isInstanceOf(GameActionResult.Success::class.java)
    }

    @Test
    fun `W8 - the pack can still WOLF_KILL another pack wolf`() {
        val c = ctx(player("w", 1, PlayerRole.WEREWOLF), player("w2", 2, PlayerRole.WEREWOLF), player("b", 3, PlayerRole.WOLF_BEAUTY))

        assertThat(WerewolfHandler(nightPhaseRepository).handle(kill("w", "w2"), c)).isInstanceOf(GameActionResult.Success::class.java)
    }
}
