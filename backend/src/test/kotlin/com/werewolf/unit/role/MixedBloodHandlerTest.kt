package com.werewolf.unit.role

import com.werewolf.game.GameContext
import com.werewolf.game.action.GameActionRequest
import com.werewolf.game.action.GameActionResult
import com.werewolf.game.role.MixedBloodHandler
import com.werewolf.model.*
import com.werewolf.repository.GamePlayerRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import org.springframework.core.annotation.Order

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class MixedBloodHandlerTest {

    @Mock lateinit var gamePlayerRepository: GamePlayerRepository

    private lateinit var handler: MixedBloodHandler

    private val gameId = 1
    private val mixedId = "mixed:001"
    private val targetId = "target:001"

    @BeforeEach
    fun setUp() {
        handler = MixedBloodHandler(gamePlayerRepository)
        whenever(gamePlayerRepository.save(any<GamePlayer>())).thenAnswer { it.arguments[0] }
    }

    private fun game() = Game(roomId = 1, hostUserId = "host:001").also {
        val f = Game::class.java.getDeclaredField("gameId"); f.isAccessible = true; f.set(it, gameId)
        it.phase = GamePhase.NIGHT
    }

    private fun room() = Room(roomCode = "ABCD", hostUserId = "host:001", totalPlayers = 12, hasMixedBlood = true)

    private fun player(userId: String, seat: Int, role: PlayerRole, alive: Boolean = true) =
        GamePlayer(gameId = gameId, userId = userId, seatIndex = seat, role = role).also { it.alive = alive }

    private fun nightPhase(sub: NightSubPhase = NightSubPhase.MIXED_BLOOD_PICK, day: Int = 1) =
        NightPhase(gameId = gameId, dayNumber = day).also { it.subPhase = sub }

    private fun ctx(np: NightPhase, vararg players: GamePlayer) =
        GameContext(game(), room(), players.toList(), nightPhase = np, allNightPhases = listOf(np))

    private fun req(target: String? = targetId, actor: String = mixedId) =
        GameActionRequest(gameId = gameId, actorUserId = actor, actionType = ActionType.MIXED_BLOOD_PICK, targetUserId = target)

    private fun rejected(result: GameActionResult) = assertThat(result).isInstanceOf(GameActionResult.Rejected::class.java)

    @Test
    fun `M2 - the handler is ordered before the gargoyle and owns only MIXED_BLOOD_PICK`() {
        assertThat(MixedBloodHandler::class.java.getAnnotation(Order::class.java).value).isEqualTo(-1)
        assertThat(handler.nightSubPhases()).containsExactly(NightSubPhase.MIXED_BLOOD_PICK)
    }

    @Test
    fun `pick stores mentor on the actor row`() {
        val actor = player(mixedId, 1, PlayerRole.MIXED_BLOOD)
        val result = handler.handle(req(), ctx(nightPhase(), actor, player(targetId, 2, PlayerRole.SEER)))

        assertThat(result).isInstanceOf(GameActionResult.Success::class.java)
        // M4: no event at all, so nothing can be pushed or broadcast about the pick.
        assertThat((result as GameActionResult.Success).events).isEmpty()
        assertThat(actor.mentorUserId).isEqualTo(targetId)
        verify(gamePlayerRepository).save(actor)
    }

    @Test
    fun `rejects self`() {
        val actor = player(mixedId, 1, PlayerRole.MIXED_BLOOD)
        rejected(handler.handle(req(target = mixedId), ctx(nightPhase(), actor)))
        assertThat(actor.mentorUserId).isNull()
        verify(gamePlayerRepository, never()).save(any<GamePlayer>())
    }

    @Test
    fun `rejects dead target`() {
        val actor = player(mixedId, 1, PlayerRole.MIXED_BLOOD)
        rejected(handler.handle(req(), ctx(nightPhase(), actor, player(targetId, 2, PlayerRole.SEER, alive = false))))
        assertThat(actor.mentorUserId).isNull()
    }

    @Test
    fun `rejects unknown target`() {
        val actor = player(mixedId, 1, PlayerRole.MIXED_BLOOD)
        rejected(handler.handle(req(target = "nobody"), ctx(nightPhase(), actor)))
        assertThat(actor.mentorUserId).isNull()
    }

    @Test
    fun `rejects actor not MIXED_BLOOD`() {
        val actor = player(mixedId, 1, PlayerRole.VILLAGER)
        rejected(handler.handle(req(), ctx(nightPhase(), actor, player(targetId, 2, PlayerRole.SEER))))
        assertThat(actor.mentorUserId).isNull()
    }

    @Test
    fun `rejects actor dead`() {
        val actor = player(mixedId, 1, PlayerRole.MIXED_BLOOD, alive = false)
        rejected(handler.handle(req(), ctx(nightPhase(), actor, player(targetId, 2, PlayerRole.SEER))))
        assertThat(actor.mentorUserId).isNull()
    }

    @Test
    fun `rejects second pick`() {
        val actor = player(mixedId, 1, PlayerRole.MIXED_BLOOD).also { it.mentorUserId = "first:001" }
        val result = handler.handle(req(), ctx(nightPhase(), actor, player(targetId, 2, PlayerRole.SEER)))

        assertThat((result as GameActionResult.Rejected).reason).isEqualTo("Role model already chosen")
        assertThat(actor.mentorUserId).isEqualTo("first:001")
    }

    @Test
    fun `rejects not in MIXED_BLOOD_PICK`() {
        val actor = player(mixedId, 1, PlayerRole.MIXED_BLOOD)
        rejected(handler.handle(req(), ctx(nightPhase(NightSubPhase.WEREWOLF_PICK), actor, player(targetId, 2, PlayerRole.SEER))))
        assertThat(actor.mentorUserId).isNull()
    }

    @Test
    fun `rejects a pick on any night but night 1`() {
        val actor = player(mixedId, 1, PlayerRole.MIXED_BLOOD)
        rejected(handler.handle(req(), ctx(nightPhase(day = 2), actor, player(targetId, 2, PlayerRole.SEER))))
        assertThat(actor.mentorUserId).isNull()
    }

    @Test
    fun `rejects target required`() {
        val actor = player(mixedId, 1, PlayerRole.MIXED_BLOOD)
        rejected(handler.handle(req(target = null), ctx(nightPhase(), actor)))
        assertThat(actor.mentorUserId).isNull()
    }

    @Test
    fun `M2 - accepts MIXED_BLOOD_PICK only in its sub-phase and has no skip action`() {
        assertThat(handler.acceptedActions(GamePhase.NIGHT, NightSubPhase.MIXED_BLOOD_PICK.name))
            .containsExactly(ActionType.MIXED_BLOOD_PICK)
        assertThat(handler.acceptedActions(GamePhase.NIGHT, NightSubPhase.WEREWOLF_PICK.name)).isEmpty()
        assertThat(handler.acceptedActions(GamePhase.DAY_DISCUSSION, NightSubPhase.MIXED_BLOOD_PICK.name)).isEmpty()
        assertThat(ActionType.entries.map { it.name }.filter { it.startsWith("MIXED_BLOOD") }).containsExactly("MIXED_BLOOD_PICK")
    }
}
