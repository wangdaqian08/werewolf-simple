package com.werewolf.integration

import com.werewolf.service.Night1Immunity
import com.werewolf.game.DomainEvent
import com.werewolf.game.night.NightOrchestrator
import com.werewolf.integration.TestConstants.CREATE_ROOM_URL
import com.werewolf.integration.TestConstants.FIELD_CONFIG
import com.werewolf.integration.TestConstants.FIELD_ROOM_CODE
import com.werewolf.integration.TestConstants.FIELD_ROOM_ID
import com.werewolf.integration.TestConstants.FIELD_TOKEN
import com.werewolf.integration.TestConstants.FIELD_TOTAL_PLAYERS
import com.werewolf.integration.TestConstants.JOIN_ROOM_URL
import com.werewolf.integration.TestConstants.LOGIN_URL
import com.werewolf.model.DaySubPhase
import com.werewolf.model.GamePhase
import com.werewolf.model.GamePlayer
import com.werewolf.model.NightSubPhase
import com.werewolf.model.PlayerRole
import com.werewolf.repository.GamePlayerRepository
import com.werewolf.repository.GameRepository
import com.werewolf.repository.NightPhaseRepository
import com.werewolf.service.StompPublisher
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.mockito.Mockito.mockingDetails
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.resttestclient.TestRestTemplate
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean

/**
 * Night-flow guarantees for the 混血兒 (MIXED_BLOOD) end to end, through POST /api/game/action:
 * its pick is the first turn of night 1 (before the gargoyle), night 2 has no 混血兒 step, the
 * pick is never published, and a 混血兒 declared out before night 1 does not stall the night.
 *
 * Context config deliberately mirrors [MechWolfMediumNightIntegrationTest] (same annotations,
 * same single `@MockitoSpyBean StompPublisher`) so they share one cached Spring context and one
 * DB pool (CI Postgres connection budget).
 */
@AutoConfigureTestRestTemplate
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Timeout(180)
class MixedBloodNightIntegrationTest {

    @Autowired lateinit var restTemplate: TestRestTemplate
    @Autowired lateinit var gameRepository: GameRepository
    @Autowired lateinit var gamePlayerRepository: GamePlayerRepository
    @Autowired lateinit var nightPhaseRepository: NightPhaseRepository
    @Autowired lateinit var nightOrchestrator: NightOrchestrator

    @MockitoSpyBean lateinit var stompPublisher: StompPublisher

    companion object {
        private const val START_URL = "/api/game/start"
        private const val SEAT_URL = "/api/room/seat"
        private const val READY_URL = "/api/room/ready"
        private const val ACTION_URL = "/api/game/action"

        /** 3 pack wolves + gargoyle, 混血兒, seer, witch, hunter, guard, 3 villagers. */
        private val BOARD = listOf("MIXED_BLOOD", "GARGOYLE", "SEER", "WITCH", "HUNTER", "GUARD")
    }

    // ── Setup helpers ─────────────────────────────────────────────────────────

    private class Game(val hostId: String, val hostToken: String, val gameId: Int, val tokenByUserId: Map<String, String>) {
        lateinit var players: List<GamePlayer>
        fun first(role: PlayerRole) = players.first { it.role == role }
        fun token(p: GamePlayer) = tokenByUserId.getValue(p.userId)
        val pack get() = players.filter { it.role.isPackWolf }
        val gargoyle get() = first(PlayerRole.GARGOYLE)
        val mixed get() = first(PlayerRole.MIXED_BLOOD)
        val villagers get() = players.filter { it.role == PlayerRole.VILLAGER }
    }

    private fun login(nickname: String): Pair<String, String> {
        val body = restTemplate.postForEntity(LOGIN_URL, mapOf("nickname" to nickname), Map::class.java).body!!
        return (body[FIELD_TOKEN] as String) to ((body["user"] as Map<*, *>)["userId"] as String)
    }

    private fun headers(token: String) = HttpHeaders().also {
        it.setBearerAuth(token)
        it.contentType = MediaType.APPLICATION_JSON
    }

    private fun act(token: String, gameId: Int, actionType: String, target: String? = null, payload: Map<String, Any?>? = null) =
        restTemplate.postForEntity(
            ACTION_URL,
            HttpEntity(
                buildMap<String, Any?> {
                    put("gameId", gameId)
                    put("actionType", actionType)
                    if (target != null) put("targetUserId", target)
                    if (payload != null) put("payload", payload)
                },
                headers(token),
            ),
            Map::class.java,
        )

    private fun ok(token: String, gameId: Int, actionType: String, target: String? = null, payload: Map<String, Any?>? = null) {
        val resp = act(token, gameId, actionType, target, payload)
        assertThat(resp.statusCode).describedAs("$actionType accepted, body=${resp.body}").isEqualTo(HttpStatus.OK)
    }

    private fun getList(path: String, token: String): List<*> =
        restTemplate.exchange(path, HttpMethod.GET, HttpEntity<Nothing>(headers(token)), List::class.java).body!!

    /** 12 players, 4 wolves (the gargoyle + 3 pack), no sheriff; roles confirmed. */
    private fun setupGame(prefix: String, roles: List<String> = BOARD): Game {
        val (hostToken, hostId) = login("${prefix}H")
        val guests = (1..11).map { login("${prefix}G$it") }

        @Suppress("UNCHECKED_CAST")
        val roomBody = restTemplate.postForEntity(
            CREATE_ROOM_URL,
            HttpEntity(
                mapOf(
                    FIELD_CONFIG to mapOf(
                        "perksAllowed" to false,
                        FIELD_TOTAL_PLAYERS to 12,
                        "wolfCount" to 4,
                        "roles" to roles,
                        "hasSheriff" to false,
                        "guardSkipAllowed" to true,
                    ),
                ),
                headers(hostToken),
            ),
            Map::class.java,
        ).body!! as Map<String, Any?>
        val roomId = (roomBody[FIELD_ROOM_ID] as String).toInt()
        val roomCode = roomBody[FIELD_ROOM_CODE] as String

        restTemplate.postForEntity(SEAT_URL, HttpEntity(mapOf("seatIndex" to 0, "roomId" to roomId), headers(hostToken)), Map::class.java)
        guests.forEachIndexed { idx, (t, _) ->
            restTemplate.postForEntity(JOIN_ROOM_URL, HttpEntity(mapOf("roomCode" to roomCode), headers(t)), Map::class.java)
            restTemplate.postForEntity(SEAT_URL, HttpEntity(mapOf("seatIndex" to idx + 1, "roomId" to roomId), headers(t)), Map::class.java)
            restTemplate.postForEntity(READY_URL, HttpEntity(mapOf("ready" to true, "roomId" to roomId), headers(t)), Map::class.java)
        }
        val tokens = buildMap { put(hostId, hostToken); guests.forEach { (t, id) -> put(id, t) } }

        assertThat(restTemplate.postForEntity(START_URL, HttpEntity(mapOf("roomId" to roomId), headers(hostToken)), Map::class.java).statusCode)
            .isEqualTo(HttpStatus.OK)
        val gameId = gameRepository.findAll().first { it.roomId == roomId }.gameId!!
        tokens.values.forEach { ok(it, gameId, "CONFIRM_ROLE") }
        return Game(hostId, hostToken, gameId, tokens).also { it.players = gamePlayerRepository.findByGameId(gameId) }
    }

    private fun waitFor(what: String, timeoutMs: Long = 30_000L, done: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (done()) return
            Thread.sleep(100)
        }
        error("$what did not happen within ${timeoutMs}ms")
    }

    private fun waitForSubPhase(g: Game, day: Int, target: NightSubPhase) =
        waitFor("night $day reaching $target") {
            nightPhaseRepository.findByGameIdAndDayNumber(g.gameId, day).orElse(null)?.subPhase == target
        }

    /** Every public `/topic/game/{id}` payload broadcast so far, in order. */
    private fun broadcasts(gameId: Int): List<Any> =
        mockingDetails(stompPublisher).invocations
            .filter { it.method.name == "broadcastGame" && it.arguments[0] == gameId }
            .map { it.arguments[1] }

    private fun privatePushes(): List<Pair<Any?, Any?>> =
        mockingDetails(stompPublisher).invocations
            .filter { it.method.name == "sendPrivateAfterCommit" }
            .map { it.arguments[0] to it.arguments[1] }

    private fun isDawnAudio(e: Any) = e is DomainEvent.AudioSequence &&
        e.audioSequence.phase == GamePhase.DAY_DISCUSSION && e.audioSequence.subPhase == DaySubPhase.RESULT_HIDDEN.name

    private fun waitForNightOver(g: Game, day: Int) =
        waitFor("dawn of night $day") { broadcasts(g.gameId).count(::isDawnAudio) >= day }

    /** One night through every role's turn. [mentor] = the 混血兒's pick on night 1, or null when it has no turn to act in. */
    private fun driveNight(g: Game, day: Int, mentor: GamePlayer?, killTarget: GamePlayer) {
        if (mentor != null) {
            waitForSubPhase(g, day, NightSubPhase.MIXED_BLOOD_PICK)
            ok(g.token(g.mixed), g.gameId, "MIXED_BLOOD_PICK", mentor.userId)
        }

        waitForSubPhase(g, day, NightSubPhase.GARGOYLE_PICK)
        ok(g.token(g.gargoyle), g.gameId, "GARGOYLE_SKIP")
        waitForSubPhase(g, day, NightSubPhase.GARGOYLE_RESULT)
        ok(g.token(g.gargoyle), g.gameId, "GARGOYLE_CONFIRM")

        waitForSubPhase(g, day, NightSubPhase.WEREWOLF_PICK)
        ok(g.token(g.pack.first()), g.gameId, "WOLF_KILL", killTarget.userId)

        waitForSubPhase(g, day, NightSubPhase.WITCH_ACT)
        ok(g.token(g.first(PlayerRole.WITCH)), g.gameId, "WITCH_ACT", payload = mapOf("useAntidote" to false))

        val seer = g.first(PlayerRole.SEER)
        waitForSubPhase(g, day, NightSubPhase.SEER_PICK)
        ok(g.token(seer), g.gameId, "SEER_CHECK", g.first(PlayerRole.HUNTER).userId)
        waitForSubPhase(g, day, NightSubPhase.SEER_RESULT)
        ok(g.token(seer), g.gameId, "SEER_CONFIRM")

        waitForSubPhase(g, day, NightSubPhase.GUARD_PICK)
        ok(g.token(g.first(PlayerRole.GUARD)), g.gameId, "GUARD_SKIP")

        waitForNightOver(g, day)
    }

    /** Public broadcasts from the night's entry on, as comparable strings (no ids, timestamps or timer ticks). */
    private fun broadcastFingerprint(gameId: Int): List<String> =
        broadcasts(gameId)
            .dropWhile { !(it is DomainEvent.PhaseChanged && it.phase == GamePhase.NIGHT) }
            .filter { it !is DomainEvent.TimerUpdated }
            .map {
                when (it) {
                    is DomainEvent.PhaseChanged -> "PhaseChanged:${it.phase}/${it.subPhase}"
                    is DomainEvent.NightSubPhaseChanged -> "NightSubPhaseChanged:${it.subPhase}"
                    is DomainEvent.AudioSequence -> it.audioSequence.let { a ->
                        "AudioSequence:${a.phase}/${a.subPhase}/${a.audioFiles}/priority=${a.priority}"
                    }
                    else -> it.javaClass.simpleName
                }
            }

    private fun setRole(p: GamePlayer, role: PlayerRole) {
        val row = gamePlayerRepository.findByGameIdAndUserId(p.gameId, p.userId).orElseThrow()
        GamePlayer::class.java.getDeclaredField("role").also { it.isAccessible = true }.set(row, role)
        gamePlayerRepository.save(row)
    }

    private fun subPhases(gameId: Int) = broadcasts(gameId).mapNotNull { (it as? DomainEvent.NightSubPhaseChanged)?.subPhase }

    private fun mentorOf(g: Game) = gamePlayerRepository.findByGameIdAndUserId(g.gameId, g.mixed.userId).orElseThrow().mentorUserId

    // ── Tests ─────────────────────────────────────────────────────────────────

    @Test
    fun `M2 - full night 1 order with the mixed blood first, and the pick is stored but never published`() {
        val g = setupGame("MBO")
        val mentor = g.villagers[2]
        ok(g.hostToken, g.gameId, "START_NIGHT")

        waitForSubPhase(g, 1, NightSubPhase.MIXED_BLOOD_PICK)
        assertThat(act(g.token(g.mixed), g.gameId, "MIXED_BLOOD_PICK", g.mixed.userId).statusCode)
            .describedAs("self pick refused").isEqualTo(HttpStatus.BAD_REQUEST)
        driveNight(g, 1, mentor, g.villagers[0])

        assertThat(subPhases(g.gameId)).containsExactly(
            NightSubPhase.MIXED_BLOOD_PICK,
            NightSubPhase.GARGOYLE_PICK, NightSubPhase.GARGOYLE_RESULT,
            NightSubPhase.WEREWOLF_PICK,
            NightSubPhase.WITCH_ACT,
            NightSubPhase.SEER_PICK, NightSubPhase.SEER_RESULT,
            NightSubPhase.GUARD_PICK,
        )
        val fingerprint = broadcastFingerprint(g.gameId).joinToString("\n")
        assertThat(fingerprint).contains("[mixed_blood_open_eyes.mp3]", "[mixed_blood_close_eyes.mp3]")
        assertThat(mentorOf(g)).isEqualTo(mentor.userId)

        // M4: nobody is pushed anything about the pick, and no broadcast is new for it.
        assertThat(privatePushes()).noneMatch { it.first == g.mixed.userId || it.first == mentor.userId }
        val nightBroadcasts = broadcasts(g.gameId).dropWhile { !(it is DomainEvent.PhaseChanged && it.phase == GamePhase.NIGHT) }
        assertThat(nightBroadcasts.joinToString()).doesNotContain(mentor.userId)
        val log = getList("/api/game/${g.gameId}/events", g.hostToken).toString()
        assertThat(log).doesNotContain("MIXED_BLOOD_PICK").doesNotContainIgnoringCase("mentor").doesNotContain(mentor.userId)
    }

    @Test
    fun `M2 - night 2 has no mixed blood step, even with the game row still on day 1 at init`() {
        val g = setupGame("MBN")
        val mentor = g.villagers[2]
        ok(g.hostToken, g.gameId, "START_NIGHT")
        driveNight(g, 1, mentor, g.villagers[0])

        // Move to night 2 the way GargoyleNightIntegrationTest does; the game row still says day 1 here.
        assertThat(gameRepository.findById(g.gameId).orElseThrow().dayNumber).isEqualTo(1)
        val n1 = nightPhaseRepository.findByGameIdAndDayNumber(g.gameId, 1).orElseThrow()
        nightOrchestrator.applyNightKills(g.gameId, nightOrchestrator.computePendingKills(n1, Night1Immunity(), emptyList()))
        nightOrchestrator.initNight(g.gameId, 2)

        // Every night opens in WAITING; the loop opens GARGOYLE_PICK after its cue (the sub-phase count below covers the loop).
        assertThat(nightPhaseRepository.findByGameIdAndDayNumber(g.gameId, 2).orElseThrow().subPhase)
            .isEqualTo(NightSubPhase.WAITING)
        driveNight(g, 2, null, g.villagers[1])

        assertThat(subPhases(g.gameId).count { it == NightSubPhase.MIXED_BLOOD_PICK }).describedAs("only night 1").isEqualTo(1)
        assertThat(act(g.token(g.mixed), g.gameId, "MIXED_BLOOD_PICK", g.first(PlayerRole.WITCH).userId).statusCode)
            .isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(mentorOf(g)).isEqualTo(mentor.userId)
    }

    @Test
    fun `D7 - a mixed blood declared out during ROLE_REVEAL walks its turn dead and night 1 completes`() {
        val g = setupGame("MBD")
        // The host cannot declare themselves out: a dealt seat-0 混血兒 swaps roles with a villager.
        if (g.mixed.userId == g.hostId) {
            val villager = g.villagers.first()
            setRole(g.mixed, PlayerRole.VILLAGER)
            setRole(villager, PlayerRole.MIXED_BLOOD)
            g.players = gamePlayerRepository.findByGameId(g.gameId)
        }
        ok(g.hostToken, g.gameId, "HOST_DECLARE_OUT", g.mixed.userId)
        ok(g.hostToken, g.gameId, "START_NIGHT")

        driveNight(g, 1, null, g.villagers.first { it.userId != g.hostId })

        assertThat(subPhases(g.gameId).first()).isEqualTo(NightSubPhase.MIXED_BLOOD_PICK)
        assertThat(mentorOf(g)).isNull()
    }
}
