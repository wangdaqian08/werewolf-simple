package com.werewolf.integration

import com.werewolf.integration.TestConstants.CREATE_ROOM_URL
import com.werewolf.integration.TestConstants.FIELD_CONFIG
import com.werewolf.integration.TestConstants.FIELD_ROOM_CODE
import com.werewolf.integration.TestConstants.FIELD_ROOM_ID
import com.werewolf.integration.TestConstants.FIELD_TOKEN
import com.werewolf.integration.TestConstants.FIELD_TOTAL_PLAYERS
import com.werewolf.integration.TestConstants.JOIN_ROOM_URL
import com.werewolf.integration.TestConstants.LOGIN_URL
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
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.resttestclient.TestRestTemplate
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean

/**
 * REPRO: with the pack dead and the mechanical wolf alive, the WEREWOLF turn is treated as
 * alive (NightOrchestrator: `isAlive = wolfKillers(...).isNotEmpty()`), so it never takes the
 * dead-role countdown and waits, with no time limit, for the mechanical wolf's kill.
 *
 * Control: every wolf dead (mechanical wolf too) → the same turn is dead and passes after
 * the dead-role delay with nobody acting.
 *
 * Same annotations and single spy bean as [MechWolfMediumNightIntegrationTest] so the two
 * share one Spring context.
 */
@AutoConfigureTestRestTemplate
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension::class)
@Timeout(180)
class MechWolfLoneKillerStallReproIntegrationTest {

    @Autowired lateinit var restTemplate: TestRestTemplate
    @Autowired lateinit var gameRepository: GameRepository
    @Autowired lateinit var gamePlayerRepository: GamePlayerRepository
    @Autowired lateinit var nightPhaseRepository: NightPhaseRepository

    @MockitoSpyBean lateinit var stompPublisher: StompPublisher

    private class Game(val hostToken: String, val gameId: Int, val tokenByUserId: Map<String, String>) {
        lateinit var players: List<GamePlayer>
        fun token(p: GamePlayer) = tokenByUserId.getValue(p.userId)
        val packWolves get() = players.filter { it.role == PlayerRole.WEREWOLF }
        val mech get() = players.first { it.role == PlayerRole.MECHANICAL_WOLF }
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

    private fun ok(token: String, gameId: Int, actionType: String, target: String? = null) {
        val body = buildMap<String, Any?> {
            put("gameId", gameId)
            put("actionType", actionType)
            if (target != null) put("targetUserId", target)
        }
        val res = restTemplate.postForEntity("/api/game/action", HttpEntity(body, headers(token)), Map::class.java)
        assertThat(res.statusCode).describedAs("$actionType accepted: ${res.body}").isEqualTo(HttpStatus.OK)
    }

    /** 10 players: mechanical wolf + 2 pack wolves, witch, guard, medium, hunter, idiot, 2 villagers. */
    private fun setupGame(prefix: String): Game {
        val (hostToken, hostId) = login("${prefix}H")
        val guests = (1..9).map { login("${prefix}G$it") }

        @Suppress("UNCHECKED_CAST")
        val roomBody = restTemplate.postForEntity(
            CREATE_ROOM_URL,
            HttpEntity(
                mapOf(FIELD_CONFIG to mapOf(
                    "perksAllowed" to false,
                    FIELD_TOTAL_PLAYERS to 10,
                    "wolfCount" to 3,
                    "roles" to listOf("MECHANICAL_WOLF", "WITCH", "GUARD", "MEDIUM", "HUNTER", "IDIOT"),
                    "hasSheriff" to false,
                    "guardSkipAllowed" to true,
                )),
                headers(hostToken),
            ),
            Map::class.java,
        ).body!! as Map<String, Any?>
        val roomId = (roomBody[FIELD_ROOM_ID] as String).toInt()
        val roomCode = roomBody[FIELD_ROOM_CODE] as String

        restTemplate.postForEntity("/api/room/seat", HttpEntity(mapOf("seatIndex" to 0, "roomId" to roomId), headers(hostToken)), Map::class.java)
        guests.forEachIndexed { idx, (t, _) ->
            restTemplate.postForEntity(JOIN_ROOM_URL, HttpEntity(mapOf("roomCode" to roomCode), headers(t)), Map::class.java)
            restTemplate.postForEntity("/api/room/seat", HttpEntity(mapOf("seatIndex" to idx + 1, "roomId" to roomId), headers(t)), Map::class.java)
            restTemplate.postForEntity("/api/room/ready", HttpEntity(mapOf("ready" to true, "roomId" to roomId), headers(t)), Map::class.java)
        }
        val tokens = buildMap { put(hostId, hostToken); guests.forEach { (t, id) -> put(id, t) } }

        restTemplate.postForEntity("/api/game/start", HttpEntity(mapOf("roomId" to roomId), headers(hostToken)), Map::class.java)
        val gameId = gameRepository.findAll().first { it.roomId == roomId }.gameId!!
        tokens.values.forEach { ok(it, gameId, "CONFIRM_ROLE") }
        return Game(hostToken, gameId, tokens).also { it.players = gamePlayerRepository.findByGameId(gameId) }
    }

    private fun subPhase(gameId: Int): NightSubPhase? =
        nightPhaseRepository.findByGameIdAndDayNumber(gameId, 1).orElse(null)?.subPhase

    /** Polls until night 1 is at [target]; returns the ms it took. */
    private fun waitForSubPhase(gameId: Int, target: NightSubPhase, timeoutMs: Long = 30_000L): Long {
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < timeoutMs) {
            if (subPhase(gameId) == target) return System.currentTimeMillis() - start
            Thread.sleep(50)
        }
        error("Night 1 did not reach $target within ${timeoutMs}ms (last: ${subPhase(gameId)})")
    }

    @Test
    fun `control - every wolf dead - WEREWOLF_PICK passes by itself after the dead-role delay`(output: CapturedOutput) {
        val g = setupGame("RPC")
        (g.packWolves + g.mech).forEach { gamePlayerRepository.save(it.also { p -> p.alive = false }) }

        ok(g.hostToken, g.gameId, "START_NIGHT")
        waitForSubPhase(g.gameId, NightSubPhase.WEREWOLF_PICK)
        // Nobody acts. The dead WEREWOLF turn (and the dead mechanical wolf's turn) run out on their own.
        val ms = waitForSubPhase(g.gameId, NightSubPhase.WITCH_ACT)
        println("[repro] control: WEREWOLF_PICK -> WITCH_ACT with no action in ${ms}ms")

        assertThat(output.out).contains("game=${g.gameId}: role=WEREWOLF alive=false")
    }

    @Test
    fun `repro - pack dead, mechanical wolf alive - WEREWOLF_PICK waits with no time limit`(output: CapturedOutput) {
        val g = setupGame("RPM")
        g.packWolves.forEach { gamePlayerRepository.save(it.also { p -> p.alive = false }) }

        ok(g.hostToken, g.gameId, "START_NIGHT")
        waitForSubPhase(g.gameId, NightSubPhase.WEREWOLF_PICK)
        assertThat(output.out).contains("game=${g.gameId}: role=WEREWOLF alive=true")

        // Nobody acts. Watch for 20× the test dead-role delay (500ms): a countdown would have passed long ago.
        val watchMs = 10_000L
        val until = System.currentTimeMillis() + watchMs
        while (System.currentTimeMillis() < until) {
            assertThat(subPhase(g.gameId)).describedAs("still waiting in WEREWOLF_PICK").isEqualTo(NightSubPhase.WEREWOLF_PICK)
            Thread.sleep(200)
        }
        println("[repro] lone mech: still WEREWOLF_PICK after ${watchMs}ms with no action")

        // Only the mechanical wolf's kill releases it.
        ok(g.token(g.mech), g.gameId, "WOLF_KILL", g.villagers[0].userId)
        val ms = waitForSubPhase(g.gameId, NightSubPhase.MECH_WOLF_PICK)
        println("[repro] lone mech: after WOLF_KILL, WEREWOLF_PICK -> MECH_WOLF_PICK in ${ms}ms")
    }
}
