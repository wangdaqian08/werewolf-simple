package com.werewolf.unit.service

import com.werewolf.model.*
import com.werewolf.repository.GameEventRepository
import com.werewolf.repository.GamePlayerRepository
import com.werewolf.repository.UserRepository
import com.werewolf.service.ActionLogService
import com.werewolf.service.ReviewForbiddenException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.InjectMocks
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.util.*

@ExtendWith(MockitoExtension::class)
class ActionLogServiceTest {

    @Mock lateinit var gameEventRepository: GameEventRepository
    @Mock lateinit var userRepository: UserRepository
    @Mock lateinit var gamePlayerRepository: GamePlayerRepository

    @InjectMocks lateinit var service: ActionLogService

    private val gameId = 1
    private val mapper = jacksonObjectMapper()

    private fun user(id: String, name: String) = User(userId = id, nickname = name)
    private fun player(userId: String, seat: Int) =
        GamePlayer(gameId = gameId, userId = userId, seatIndex = seat, role = PlayerRole.VILLAGER)

    // ── nightAndShotDeaths ──────────────────────────────────────────────────

    @Test
    fun `last night's dead - the dawn list, a shot and a 殉情 of that day, nothing from another day or another cause`() {
        fun event(type: String, day: Int, target: String) =
            GameEvent(gameId = gameId, eventType = type, message = """{"dayNumber":$day}""", targetUserId = target)
        whenever(gameEventRepository.findByGameIdOrderByCreatedAtAscIdAsc(gameId)).thenReturn(listOf(
            event("NIGHT_DEATH", 1, "u9"),
            event("HUNTER_SHOT", 1, "u8"),
            event("NIGHT_DEATH", 2, "u5"),
            event("HUNTER_SHOT", 2, "u2"),
            event("CHARM_DEATH", 2, "u7"),
            event("DECLARED_OUT", 2, "u4"),
            event("KNIGHT_DUEL", 2, "u6"),
        ))

        assertThat(service.nightAndShotDeaths(gameId, dayNumber = 2)).containsExactlyInAnyOrder("u5", "u2", "u7")
        assertThat(service.nightAndShotDeaths(gameId, dayNumber = 3)).isEmpty()
    }

    // ── recordNightDeaths ───────────────────────────────────────────────────

    @Test
    fun `recordNightDeaths - saves one NIGHT_DEATH row per killed player`() {
        whenever(userRepository.findAllById(any())).thenReturn(
            listOf(user("u1", "Alice"), user("u2", "Bob"))
        )
        whenever(gamePlayerRepository.findByGameId(gameId)).thenReturn(
            listOf(player("u1", 3), player("u2", 5))
        )

        service.recordNightDeaths(gameId, dayNumber = 1, killedIds = listOf("u1", "u2"))

        val captor = argumentCaptor<GameEvent>()
        verify(gameEventRepository, times(2)).save(captor.capture())
        val saved = captor.allValues
        assertThat(saved).allMatch { it.eventType == "NIGHT_DEATH" && it.gameId == gameId }
        assertThat(saved.map { it.targetUserId }).containsExactlyInAnyOrder("u1", "u2")
        // Privacy: no kill cause in message
        saved.forEach { e ->
            assertThat(e.message).doesNotContain("cause", "wolf", "poison", "witch")
        }
    }

    @Test
    fun `recordNightDeaths - skips save when list is empty`() {
        service.recordNightDeaths(gameId, dayNumber = 1, killedIds = emptyList())
        verify(gameEventRepository, never()).save(any())
    }

    @Test
    fun `recordNightDeaths - message contains dayNumber, nickname, seatIndex`() {
        whenever(userRepository.findAllById(any())).thenReturn(listOf(user("u1", "Alice")))
        whenever(gamePlayerRepository.findByGameId(gameId)).thenReturn(listOf(player("u1", 3)))

        service.recordNightDeaths(gameId, dayNumber = 2, killedIds = listOf("u1"))

        val captor = argumentCaptor<GameEvent>()
        verify(gameEventRepository).save(captor.capture())
        @Suppress("UNCHECKED_CAST")
        val payload = mapper.readValue(captor.firstValue.message, Map::class.java) as Map<String, Any>
        assertThat(payload["dayNumber"]).isEqualTo(2)
        assertThat(payload["nickname"]).isEqualTo("Alice")
        assertThat(payload["seatIndex"]).isEqualTo(3)
    }

    // ── recordSelfDestruct ──────────────────────────────────────────────────

    @Test
    fun `recordSelfDestruct - includes the player the White Wolf King took, without their role`() {
        service.recordSelfDestruct(gameId, 2, "king", "King", 3, "u5", "Eve", 5)

        val captor = argumentCaptor<GameEvent>()
        verify(gameEventRepository).save(captor.capture())
        assertThat(captor.firstValue.eventType).isEqualTo("SELF_DESTRUCT")
        @Suppress("UNCHECKED_CAST")
        val payload = mapper.readValue(captor.firstValue.message, Map::class.java) as Map<String, Any?>
        assertThat(payload).containsEntry("takenUserId", "u5")
            .containsEntry("takenNickname", "Eve")
            .containsEntry("takenSeatIndex", 5)
        assertThat(captor.firstValue.message).doesNotContain("role", "VILLAGER")
    }

    @Test
    fun `recordSelfDestruct - plain self-destruct has no taken player`() {
        service.recordSelfDestruct(gameId, 2, "w1", "Wolf", 3)

        val captor = argumentCaptor<GameEvent>()
        verify(gameEventRepository).save(captor.capture())
        @Suppress("UNCHECKED_CAST")
        val payload = mapper.readValue(captor.firstValue.message, Map::class.java) as Map<String, Any?>
        assertThat(payload).doesNotContainKey("takenUserId")
    }

    // ── recordVoteResult ────────────────────────────────────────────────────

    @Test
    fun `recordVoteResult - saves VOTE_RESULT row with tally and eliminated player`() {
        val votes = listOf(
            Vote(gameId = gameId, voteContext = VoteContext.ELIMINATION, dayNumber = 1,
                voterUserId = "u2", targetUserId = "u1"),
        )
        whenever(userRepository.findAllById(any())).thenReturn(
            listOf(user("u1", "Alice"), user("u2", "Bob"))
        )
        whenever(gamePlayerRepository.findByGameId(gameId)).thenReturn(
            listOf(player("u1", 1), player("u2", 2))
        )

        service.recordVoteResult(
            gameId = gameId, dayNumber = 1,
            votes = votes, tally = mapOf("u1" to 1.0),
            sheriffUserId = null, eliminatedUserId = "u1",
        )

        val captor = argumentCaptor<GameEvent>()
        verify(gameEventRepository).save(captor.capture())
        val event = captor.firstValue
        assertThat(event.eventType).isEqualTo("VOTE_RESULT")
        assertThat(event.targetUserId).isEqualTo("u1")
        @Suppress("UNCHECKED_CAST")
        val payload = mapper.readValue(event.message, Map::class.java) as Map<String, Any>
        assertThat(payload["eliminatedUserId"]).isEqualTo("u1")
        assertThat(payload).doesNotContainKey("eliminatedRole") // the log is readable mid-game
    }

    @Test
    fun `recordVoteResult - records abstain voters in payload`() {
        val votes = listOf(
            Vote(gameId = gameId, voteContext = VoteContext.ELIMINATION, dayNumber = 1,
                voterUserId = "u1", targetUserId = "u3"),
            Vote(gameId = gameId, voteContext = VoteContext.ELIMINATION, dayNumber = 1,
                voterUserId = "u2", targetUserId = null),
            Vote(gameId = gameId, voteContext = VoteContext.ELIMINATION, dayNumber = 1,
                voterUserId = "u4", targetUserId = null),
        )
        whenever(userRepository.findAllById(any())).thenReturn(
            listOf(user("u1", "Alice"), user("u2", "Bob"), user("u3", "Carol"), user("u4", "Dave"))
        )
        whenever(gamePlayerRepository.findByGameId(gameId)).thenReturn(
            listOf(player("u1", 1), player("u2", 2), player("u3", 3), player("u4", 4))
        )

        service.recordVoteResult(
            gameId = gameId, dayNumber = 1,
            votes = votes, tally = mapOf("u3" to 1.0),
            sheriffUserId = null, eliminatedUserId = "u3",
        )

        val captor = argumentCaptor<GameEvent>()
        verify(gameEventRepository).save(captor.capture())
        @Suppress("UNCHECKED_CAST")
        val payload = mapper.readValue(captor.firstValue.message, Map::class.java) as Map<String, Any>
        assertThat(payload["abstainCount"]).isEqualTo(2)
        @Suppress("UNCHECKED_CAST")
        val abstainers = payload["abstainVoters"] as List<Map<String, Any>>
        assertThat(abstainers.map { it["seatIndex"] }).containsExactlyInAnyOrder(2, 4)
        assertThat(abstainers.map { it["nickname"] }).containsExactlyInAnyOrder("Bob", "Dave")
    }

    @Test
    fun `recordVoteResult - saves row with null eliminatedUserId for tie`() {
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())
        whenever(gamePlayerRepository.findByGameId(gameId)).thenReturn(emptyList())

        service.recordVoteResult(
            gameId = gameId, dayNumber = 1,
            votes = emptyList(), tally = emptyMap(),
            sheriffUserId = null, eliminatedUserId = null,
        )

        val captor = argumentCaptor<GameEvent>()
        verify(gameEventRepository).save(captor.capture())
        assertThat(captor.firstValue.eventType).isEqualTo("VOTE_RESULT")
        assertThat(captor.firstValue.targetUserId).isNull()
    }

    // ── recordSheriffResult ─────────────────────────────────────────────────

    @Test
    fun `recordSheriffResult - saves SHERIFF_RESULT row with winner and tally`() {
        val votes = listOf(
            Vote(gameId = gameId, voteContext = VoteContext.SHERIFF_ELECTION, dayNumber = 1,
                voterUserId = "u2", targetUserId = "u1"),
            Vote(gameId = gameId, voteContext = VoteContext.SHERIFF_ELECTION, dayNumber = 1,
                voterUserId = "u3", targetUserId = "u1"),
        )
        whenever(userRepository.findAllById(any())).thenReturn(
            listOf(user("u1", "Alice"), user("u2", "Bob"), user("u3", "Carol"))
        )
        whenever(gamePlayerRepository.findByGameId(gameId)).thenReturn(
            listOf(player("u1", 1), player("u2", 2), player("u3", 3))
        )

        service.recordSheriffResult(
            gameId = gameId, dayNumber = 1,
            winnerUserId = "u1", votes = votes, tally = mapOf("u1" to 2),
        )

        val captor = argumentCaptor<GameEvent>()
        verify(gameEventRepository).save(captor.capture())
        val event = captor.firstValue
        assertThat(event.eventType).isEqualTo("SHERIFF_RESULT")
        assertThat(event.targetUserId).isEqualTo("u1")
        @Suppress("UNCHECKED_CAST")
        val payload = mapper.readValue(event.message, Map::class.java) as Map<String, Any>
        assertThat(payload["dayNumber"]).isEqualTo(1)
        assertThat(payload["winnerUserId"]).isEqualTo("u1")
        assertThat(payload["winnerNickname"]).isEqualTo("Alice")
        assertThat(payload["winnerSeatIndex"]).isEqualTo(1)
        @Suppress("UNCHECKED_CAST")
        val tally = payload["tally"] as List<Map<String, Any>>
        assertThat(tally).hasSize(1)
        assertThat(tally[0]["userId"]).isEqualTo("u1")
        assertThat(tally[0]["votes"]).isEqualTo(2)
        @Suppress("UNCHECKED_CAST")
        val voters = tally[0]["voters"] as List<Map<String, Any>>
        assertThat(voters.map { it["userId"] }).containsExactlyInAnyOrder("u2", "u3")
    }

    @Test
    fun `recordSheriffResult - records abstain voters in payload`() {
        val votes = listOf(
            Vote(gameId = gameId, voteContext = VoteContext.SHERIFF_ELECTION, dayNumber = 1,
                voterUserId = "u1", targetUserId = "u2"),
            Vote(gameId = gameId, voteContext = VoteContext.SHERIFF_ELECTION, dayNumber = 1,
                voterUserId = "u3", targetUserId = null),
        )
        whenever(userRepository.findAllById(any())).thenReturn(
            listOf(user("u1", "Alice"), user("u2", "Bob"), user("u3", "Carol"))
        )
        whenever(gamePlayerRepository.findByGameId(gameId)).thenReturn(
            listOf(player("u1", 1), player("u2", 2), player("u3", 3))
        )

        service.recordSheriffResult(
            gameId = gameId, dayNumber = 1,
            winnerUserId = "u2", votes = votes, tally = mapOf("u2" to 1),
        )

        val captor = argumentCaptor<GameEvent>()
        verify(gameEventRepository).save(captor.capture())
        @Suppress("UNCHECKED_CAST")
        val payload = mapper.readValue(captor.firstValue.message, Map::class.java) as Map<String, Any>
        assertThat(payload["abstainCount"]).isEqualTo(1)
        @Suppress("UNCHECKED_CAST")
        val abstainers = payload["abstainVoters"] as List<Map<String, Any>>
        assertThat(abstainers).hasSize(1)
        assertThat(abstainers[0]["seatIndex"]).isEqualTo(3)
        assertThat(abstainers[0]["nickname"]).isEqualTo("Carol")
    }

    @Test
    fun `recordSheriffResult - saves row with null winner when nobody is elected`() {
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())
        whenever(gamePlayerRepository.findByGameId(gameId)).thenReturn(emptyList())

        service.recordSheriffResult(
            gameId = gameId, dayNumber = 1,
            winnerUserId = null, votes = emptyList(), tally = emptyMap(),
        )

        val captor = argumentCaptor<GameEvent>()
        verify(gameEventRepository).save(captor.capture())
        assertThat(captor.firstValue.eventType).isEqualTo("SHERIFF_RESULT")
        assertThat(captor.firstValue.targetUserId).isNull()
    }

    @Test
    fun `a round followed by a re-vote keeps its ballots in the log entry`() {
        // u4 voted for a player declared out since: not in the tally, still one of the ballots.
        fun v(ctx: VoteContext, voter: String, target: String?) =
            Vote(gameId = gameId, voteContext = ctx, dayNumber = 1, voterUserId = voter, targetUserId = target)
        whenever(userRepository.findAllById(any())).thenReturn(emptyList())
        whenever(gamePlayerRepository.findByGameId(gameId)).thenReturn(emptyList())
        val exile = listOf(v(VoteContext.ELIMINATION, "u2", "u1"), v(VoteContext.ELIMINATION, "u3", null), v(VoteContext.ELIMINATION, "u4", "out"))
        val sheriff = listOf(v(VoteContext.SHERIFF_ELECTION, "u2", "u1"), v(VoteContext.SHERIFF_ELECTION, "u3", null))

        service.recordVoteResult(gameId, 1, exile, mapOf("u1" to 1.0), null, null, revote = true)
        service.recordSheriffResult(gameId, 1, null, sheriff, mapOf("u1" to 1), revote = true)
        service.recordVoteResult(gameId, 2, exile, mapOf("u1" to 1.0), null, "u1")

        val captor = argumentCaptor<GameEvent>()
        verify(gameEventRepository, times(3)).save(captor.capture())
        val (exileRound, sheriffRound, plain) = captor.allValues.map { mapper.readValue(it.message, Map::class.java) }
        val ballots = { p: Map<*, *> -> (p["ballots"] as List<*>).map { (it as Map<*, *>).let { b -> b["voterUserId"] to b["targetUserId"] } } }
        assertThat(exileRound["revote"]).isEqualTo(true)
        assertThat(ballots(exileRound)).containsExactly("u2" to "u1", "u3" to null, "u4" to "out")
        assertThat(sheriffRound["revote"]).isEqualTo(true)
        assertThat(ballots(sheriffRound)).containsExactly("u2" to "u1", "u3" to null)
        // A round with a result keeps its votes in the votes table: no ballots copied.
        assertThat(plain.keys).doesNotContain("revote", "ballots")
    }

    // ── recordHunterShot ────────────────────────────────────────────────────

    @Test
    fun `recordHunterShot - saves HUNTER_SHOT row with hunter and target details`() {
        whenever(userRepository.findAllById(any())).thenReturn(
            listOf(user("h1", "Hunter"), user("t1", "Target"))
        )
        whenever(gamePlayerRepository.findByGameId(gameId)).thenReturn(
            listOf(player("h1", 4), player("t1", 7))
        )

        service.recordHunterShot(gameId, dayNumber = 1, hunterUserId = "h1", targetUserId = "t1")

        val captor = argumentCaptor<GameEvent>()
        verify(gameEventRepository).save(captor.capture())
        val event = captor.firstValue
        assertThat(event.eventType).isEqualTo("HUNTER_SHOT")
        assertThat(event.targetUserId).isEqualTo("t1")
        @Suppress("UNCHECKED_CAST")
        val payload = mapper.readValue(event.message, Map::class.java) as Map<String, Any>
        assertThat(payload["hunterUserId"]).isEqualTo("h1")
        assertThat(payload["targetUserId"]).isEqualTo("t1")
        assertThat(payload["hunterSeatIndex"]).isEqualTo(4)
        assertThat(payload["targetSeatIndex"]).isEqualTo(7)
    }

    // ── recordCharmDeath ────────────────────────────────────────────────────

    @Test
    fun `recordCharmDeath - saves CHARM_DEATH with both players' seat and nickname for the 游戏记录`() {
        whenever(userRepository.findAllById(any())).thenReturn(listOf(user("b1", "Beauty"), user("v1", "Victim")))
        whenever(gamePlayerRepository.findByGameId(gameId)).thenReturn(listOf(player("b1", 3), player("v1", 8)))

        service.recordCharmDeath(gameId, dayNumber = 2, wolfBeautyUserId = "b1", victimUserId = "v1")

        val captor = argumentCaptor<GameEvent>()
        verify(gameEventRepository).save(captor.capture())
        val event = captor.firstValue
        assertThat(event.eventType).isEqualTo("CHARM_DEATH")
        assertThat(event.targetUserId).isEqualTo("v1")
        @Suppress("UNCHECKED_CAST")
        val payload = mapper.readValue(event.message, Map::class.java) as Map<String, Any>
        assertThat(payload).containsEntry("dayNumber", 2)
            .containsEntry("wolfBeautyUserId", "b1").containsEntry("beautySeatIndex", 3).containsEntry("beautyNickname", "Beauty")
            .containsEntry("victimUserId", "v1").containsEntry("victimSeatIndex", 8).containsEntry("victimNickname", "Victim")
    }

    // ── recordBadgeHandover ─────────────────────────────────────────────────

    @Test
    fun `recordBadgeHandover - saves BADGE_HANDOVER row with the old and new sheriff`() {
        whenever(gamePlayerRepository.findByGameId(gameId)).thenReturn(listOf(player("s1", 2), player("s2", 5)))

        service.recordBadgeHandover(gameId, dayNumber = 2, fromUserId = "s1", toUserId = "s2")

        val captor = argumentCaptor<GameEvent>()
        verify(gameEventRepository).save(captor.capture())
        val event = captor.firstValue
        assertThat(event.eventType).isEqualTo("BADGE_HANDOVER")
        assertThat(event.targetUserId).isEqualTo("s2")
        @Suppress("UNCHECKED_CAST")
        val payload = mapper.readValue(event.message, Map::class.java) as Map<String, Any?>
        assertThat(payload["dayNumber"]).isEqualTo(2)
        assertThat(payload["fromUserId"]).isEqualTo("s1")
        assertThat(payload["toUserId"]).isEqualTo("s2")
        assertThat(payload["fromSeatIndex"]).isEqualTo(2)
        assertThat(payload["toSeatIndex"]).isEqualTo(5)
    }

    @Test
    fun `recordBadgeHandover - a destroyed badge has no new sheriff`() {
        whenever(gamePlayerRepository.findByGameId(gameId)).thenReturn(listOf(player("s1", 2)))

        service.recordBadgeHandover(gameId, dayNumber = 2, fromUserId = "s1", toUserId = null)

        val captor = argumentCaptor<GameEvent>()
        verify(gameEventRepository).save(captor.capture())
        assertThat(captor.firstValue.targetUserId).isNull()
        @Suppress("UNCHECKED_CAST")
        val payload = mapper.readValue(captor.firstValue.message, Map::class.java) as Map<String, Any?>
        assertThat(payload["toUserId"]).isNull()
        assertThat(payload["toSeatIndex"]).isNull()
    }

    // ── recordIdiotReveal ───────────────────────────────────────────────────

    @Test
    fun `recordIdiotReveal - saves IDIOT_REVEAL row`() {
        whenever(userRepository.findById("idiot1")).thenReturn(Optional.of(user("idiot1", "Idiot")))
        whenever(gamePlayerRepository.findByGameIdAndUserId(gameId, "idiot1"))
            .thenReturn(Optional.of(player("idiot1", 6)))

        service.recordIdiotReveal(gameId, dayNumber = 1, userId = "idiot1")

        val captor = argumentCaptor<GameEvent>()
        verify(gameEventRepository).save(captor.capture())
        val event = captor.firstValue
        assertThat(event.eventType).isEqualTo("IDIOT_REVEAL")
        assertThat(event.targetUserId).isEqualTo("idiot1")
        @Suppress("UNCHECKED_CAST")
        val payload = mapper.readValue(event.message, Map::class.java) as Map<String, Any>
        assertThat(payload["nickname"]).isEqualTo("Idiot")
        assertThat(payload["seatIndex"]).isEqualTo(6)
    }

    // ── getLog ──────────────────────────────────────────────────────────────

    @Test
    fun `getLog - refuses a user who is not a player of this game`() {
        whenever(gamePlayerRepository.existsByGameIdAndUserId(gameId, "stranger")).thenReturn(false)

        assertThatThrownBy { service.getLog(gameId, "stranger") }.isInstanceOf(ReviewForbiddenException::class.java)
        verifyNoInteractions(gameEventRepository)
    }

    @Test
    fun `getLog - returns events in order mapped to dto`() {
        val events = listOf(
            GameEvent(gameId = gameId, eventType = "NIGHT_DEATH", message = "{}", targetUserId = "u1"),
            GameEvent(gameId = gameId, eventType = "VOTE_RESULT", message = "{}", targetUserId = null),
        )
        whenever(gameEventRepository.findByGameIdOrderByCreatedAtAscIdAsc(gameId)).thenReturn(events)
        whenever(gamePlayerRepository.existsByGameIdAndUserId(gameId, "u1")).thenReturn(true)

        val result = service.getLog(gameId, "u1")

        assertThat(result).hasSize(2)
        assertThat(result[0].eventType).isEqualTo("NIGHT_DEATH")
        assertThat(result[1].eventType).isEqualTo("VOTE_RESULT")
    }

    @Test
    fun `getLog - hides a night 殉情 (its victim died that dawn) but keeps a day 殉情`() {
        fun ev(type: String, msg: String, target: String?) =
            GameEvent(gameId = gameId, eventType = type, message = msg, targetUserId = target)
        val events = listOf(
            ev("NIGHT_DEATH", """{"dayNumber":2,"userId":"beauty"}""", "beauty"),
            ev("NIGHT_DEATH", """{"dayNumber":2,"userId":"seer"}""", "seer"),
            ev("CHARM_DEATH", """{"dayNumber":2,"wolfBeautyUserId":"beauty","victimUserId":"seer"}""", "seer"),
            ev("VOTE_RESULT", """{"dayNumber":3}""", "beauty2"),
            ev("CHARM_DEATH", """{"dayNumber":3,"wolfBeautyUserId":"beauty2","victimUserId":"vil"}""", "vil"),
        )
        whenever(gameEventRepository.findByGameIdOrderByCreatedAtAscIdAsc(gameId)).thenReturn(events)
        whenever(gamePlayerRepository.existsByGameIdAndUserId(gameId, "u1")).thenReturn(true)

        val result = service.getLog(gameId, "u1")

        assertThat(result.map { it.eventType to it.targetUserId }).containsExactly(
            "NIGHT_DEATH" to "beauty", "NIGHT_DEATH" to "seer", "VOTE_RESULT" to "beauty2", "CHARM_DEATH" to "vil",
        )
    }
}
