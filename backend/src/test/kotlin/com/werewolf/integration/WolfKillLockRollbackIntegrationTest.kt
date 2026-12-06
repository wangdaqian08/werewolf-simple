package com.werewolf.integration

import com.werewolf.game.action.GameActionDispatcher
import com.werewolf.game.action.GameActionRequest
import com.werewolf.game.action.GameActionResult
import com.werewolf.game.night.NightTurnLedger
import com.werewolf.game.role.WerewolfHandler
import com.werewolf.model.*
import com.werewolf.repository.*
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.SoftAssertions.assertSoftly
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/**
 * Audit #7: the WerewolfHandler kill lock (killConfirmed) is set inside the WOLF_KILL /
 * WOLF_SKIP transaction and must be freed when that transaction does not commit.
 * Before the fix every retry was refused and the night loop waited forever.
 */
@SpringBootTest
@ActiveProfiles("test")
class WolfKillLockRollbackIntegrationTest {

    @Autowired lateinit var dispatcher: GameActionDispatcher
    @Autowired lateinit var transactionManager: PlatformTransactionManager
    @Autowired lateinit var werewolfHandler: WerewolfHandler
    @Autowired lateinit var nightTurnLedger: NightTurnLedger
    @Autowired lateinit var userRepository: UserRepository
    @Autowired lateinit var roomRepository: RoomRepository
    @Autowired lateinit var gameRepository: GameRepository
    @Autowired lateinit var gamePlayerRepository: GamePlayerRepository
    @Autowired lateinit var nightPhaseRepository: NightPhaseRepository

    private data class Night(val gameId: Int, val wolf1: String, val wolf2: String, val victim: String)

    /** A game at NIGHT 1, WEREWOLF_PICK: 2 wolves + 2 villagers. */
    private fun nightAtWerewolfPick(noKillAllowed: Boolean = false): Night {
        val tag = System.nanoTime()
        val ids = listOf("w1", "w2", "v1", "v2").map { "guest:kl-$it-$tag" }
        ids.forEach { userRepository.save(User(userId = it, nickname = it.takeLast(8))) }
        val room = roomRepository.save(Room(roomCode = TestConstants.nextSeededRoomCode(), hostUserId = ids[2], totalPlayers = 4, config = GameConfig(noKillAllowed = noKillAllowed)))
        val gameId = gameRepository.save(
            Game(roomId = room.roomId!!, hostUserId = ids[2]).also {
                it.phase = GamePhase.NIGHT
                it.subPhase = NightSubPhase.WEREWOLF_PICK.name
                it.dayNumber = 1
            },
        ).gameId!!
        val roles = listOf(PlayerRole.WEREWOLF, PlayerRole.WEREWOLF, PlayerRole.VILLAGER, PlayerRole.VILLAGER)
        gamePlayerRepository.saveAll(ids.mapIndexed { i, id -> GamePlayer(gameId = gameId, userId = id, seatIndex = i + 1, role = roles[i]) })
        nightPhaseRepository.save(NightPhase(gameId = gameId, dayNumber = 1).also { it.subPhase = NightSubPhase.WEREWOLF_PICK })
        // A real night starts via initNight, which clears both locks; game ids repeat across contexts.
        werewolfHandler.resetKillLock(gameId)
        nightTurnLedger.clear(gameId)
        return Night(gameId, ids[0], ids[1], ids[3])
    }

    private fun req(n: Night, actor: String, type: ActionType) =
        GameActionRequest(gameId = n.gameId, actorUserId = actor, actionType = type, targetUserId = n.victim)

    @Test
    fun `a WOLF_KILL whose transaction rolls back leaves the wolves free to kill again`() {
        val n = nightAtWerewolfPick()

        // The kill succeeds in the handler, then its transaction fails to commit.
        TransactionTemplate(transactionManager).executeWithoutResult { tx ->
            assertThat(dispatcher.dispatch(req(n, n.wolf1, ActionType.WOLF_KILL))).isInstanceOf(GameActionResult.Success::class.java)
            tx.setRollbackOnly()
        }
        // Rolled back: no target was stored.
        assertThat(nightPhaseRepository.findByGameIdAndDayNumber(n.gameId, 1).orElseThrow().wolfTargetUserId).isNull()

        // Nothing committed, so the wolves must be able to act again.
        val select = dispatcher.dispatch(req(n, n.wolf2, ActionType.WOLF_SELECT))
        val retry = dispatcher.dispatch(req(n, n.wolf1, ActionType.WOLF_KILL))

        assertSoftly { s ->
            s.assertThat(select).`as`("WOLF_SELECT after rollback").isInstanceOf(GameActionResult.Success::class.java)
            s.assertThat(retry).`as`("WOLF_KILL retry after rollback").isInstanceOf(GameActionResult.Success::class.java)
            s.assertThat(nightPhaseRepository.findByGameIdAndDayNumber(n.gameId, 1).orElseThrow().wolfTargetUserId)
                .`as`("stored wolf target").isEqualTo(n.victim)
        }
    }

    @Test
    fun `a WOLF_SKIP whose transaction rolls back leaves the wolves free to kill`() {
        val n = nightAtWerewolfPick(noKillAllowed = true)

        TransactionTemplate(transactionManager).executeWithoutResult { tx ->
            assertThat(dispatcher.dispatch(req(n, n.wolf1, ActionType.WOLF_SKIP))).isInstanceOf(GameActionResult.Success::class.java)
            tx.setRollbackOnly()
        }

        assertThat(dispatcher.dispatch(req(n, n.wolf2, ActionType.WOLF_KILL))).isInstanceOf(GameActionResult.Success::class.java)
        assertThat(nightPhaseRepository.findByGameIdAndDayNumber(n.gameId, 1).orElseThrow().wolfTargetUserId).isEqualTo(n.victim)
    }

    @Test
    fun `a committed WOLF_KILL keeps the lock, so a teammate cannot change the target (prod game 15)`() {
        val n = nightAtWerewolfPick()

        assertThat(dispatcher.dispatch(req(n, n.wolf1, ActionType.WOLF_KILL))).isInstanceOf(GameActionResult.Success::class.java)
        val select = dispatcher.dispatch(req(n, n.wolf2, ActionType.WOLF_SELECT))

        assertThat(select).isEqualTo(GameActionResult.Rejected("Kill already confirmed by teammate"))
    }
}
