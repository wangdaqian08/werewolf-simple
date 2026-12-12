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
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean

/**
 * The lone mechanical wolf kills in its own turn, not in the WEREWOLF turn.
 *
 * Regression: with the pack dead and the mechanical wolf alive, the WEREWOLF turn counted as
 * alive and waited with no time limit for the mechanical wolf, who was never called by name
 * ("狼人请睁眼"), so the night hung. Now the WEREWOLF turn runs out like a dead role's, and at
 * MECH_WOLF_PICK the mechanical wolf must kill someone (no 空刀) before it may use its skill.
 *
 * Same annotations and single spy bean as [MechWolfMediumNightIntegrationTest] so the two
 * share one Spring context.
 */
@AutoConfigureTestRestTemplate
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension::class)
@Timeout(180)
class MechWolfLoneKillerTurnIntegrationTest {

    @Autowired lateinit var restTemplate: TestRestTemplate
    @Autowired lateinit var gameRepository: GameRepository
    @Autowired lateinit var gamePlayerRepository: GamePlayerRepository
    @Autowired lateinit var nightPhaseRepository: NightPhaseRepository

    @MockitoSpyBean lateinit var stompPublisher: StompPublisher

    private class Game(val hostToken: String, val gameId: Int, val tokenByUserId: Map<String, String>) {
        lateinit var players: List<GamePlayer>
        fun first(role: PlayerRole) = players.first { it.role == role }
        fun token(p: GamePlayer) = tokenByUserId.getValue(p.userId)
        val packWolves get() = players.filter { it.role == PlayerRole.WEREWOLF }
        val mech get() = first(PlayerRole.MECHANICAL_WOLF)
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

    private fun act(token: String, gameId: Int, actionType: String, target: String? = null, payload: Map<String, Any?>? = null): ResponseEntity<Map<*, *>> {
        val body = buildMap<String, Any?> {
            put("gameId", gameId)
            put("actionType", actionType)
            if (target != null) put("targetUserId", target)
            if (payload != null) put("payload", payload)
        }
        @Suppress("UNCHECKED_CAST")
        return restTemplate.postForEntity("/api/game/action", HttpEntity(body, headers(token)), Map::class.java) as ResponseEntity<Map<*, *>>
    }

    private fun ok(token: String, gameId: Int, actionType: String, target: String? = null, payload: Map<String, Any?>? = null) {
        val res = act(token, gameId, actionType, target, payload)
        assertThat(res.statusCode).describedAs("$actionType accepted: ${res.body}").isEqualTo(HttpStatus.OK)
    }

    private fun rejected(token: String, gameId: Int, actionType: String, target: String? = null) {
        val res = act(token, gameId, actionType, target)
        assertThat(res.statusCode).describedAs("$actionType rejected: ${res.body}").isNotEqualTo(HttpStatus.OK)
    }

    private fun nightState(gameId: Int, token: String): Map<*, *> =
        restTemplate.exchange("/api/game/$gameId/state", HttpMethod.GET, HttpEntity<Nothing>(headers(token)), Map::class.java)
            .body!!["nightPhase"] as Map<*, *>

    /** 10 players: mechanical wolf + 2 pack wolves, witch, guard, medium, hunter, idiot, 2 villagers. 空刀 allowed. */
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
                    // On, to prove the lone mechanical wolf still may not skip its kill.
                    "noKillAllowed" to true,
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
    fun `every wolf dead - WEREWOLF_PICK passes by itself after the dead-role delay`(output: CapturedOutput) {
        val g = setupGame("LKC")
        (g.packWolves + g.mech).forEach { gamePlayerRepository.save(it.also { p -> p.alive = false }) }

        ok(g.hostToken, g.gameId, "START_NIGHT")
        waitForSubPhase(g.gameId, NightSubPhase.WEREWOLF_PICK)
        waitForSubPhase(g.gameId, NightSubPhase.WITCH_ACT)

        assertThat(output.out).contains("game=${g.gameId}: role=WEREWOLF alive=false")
    }

    @Test
    fun `pack dead - WEREWOLF_PICK passes by itself and the mechanical wolf must kill in its own turn`(output: CapturedOutput) {
        val g = setupGame("LKM")
        g.packWolves.forEach { gamePlayerRepository.save(it.also { p -> p.alive = false }) }
        val mech = g.token(g.mech)
        val victim = g.villagers[0]

        ok(g.hostToken, g.gameId, "START_NIGHT")
        waitForSubPhase(g.gameId, NightSubPhase.WEREWOLF_PICK)
        // The WEREWOLF turn is not the mechanical wolf's: no kill grid there, and no kill accepted.
        assertThat(nightState(g.gameId, mech)["wolfKiller"]).isEqualTo(false)
        rejected(mech, g.gameId, "WOLF_KILL", victim.userId)

        // Nobody acts: the WEREWOLF turn runs out like a dead role's.
        waitForSubPhase(g.gameId, NightSubPhase.MECH_WOLF_PICK)
        assertThat(output.out).contains("game=${g.gameId}: role=WEREWOLF alive=false")

        // 机械狼请睁眼: it must kill first. No 空刀 (even with noKillAllowed on), no skill before the kill.
        assertThat(nightState(g.gameId, mech)["mechKillPending"]).isEqualTo(true)
        rejected(mech, g.gameId, "WOLF_SKIP")
        rejected(mech, g.gameId, "MECH_SKIP")
        rejected(mech, g.gameId, "MECH_LEARN", g.first(PlayerRole.HUNTER).userId)

        ok(mech, g.gameId, "WOLF_KILL", victim.userId)
        assertThat(nightState(g.gameId, mech)["mechKillPending"]).isEqualTo(false)
        rejected(mech, g.gameId, "WOLF_KILL", g.villagers[1].userId) // one kill a night

        // The kill did not end the turn: the skill action still does (it would be rejected in MECH_WOLF_RESULT).
        ok(mech, g.gameId, "MECH_SKIP")
        waitForSubPhase(g.gameId, NightSubPhase.MECH_WOLF_RESULT)
        ok(mech, g.gameId, "MECH_CONFIRM")

        // The witch sees the attack: the kill landed before her turn.
        waitForSubPhase(g.gameId, NightSubPhase.WITCH_ACT)
        assertThat(nightPhaseRepository.findByGameIdAndDayNumber(g.gameId, 1).orElseThrow().wolfTargetUserId)
            .isEqualTo(victim.userId)
        ok(g.token(g.first(PlayerRole.WITCH)), g.gameId, "WITCH_ACT", payload = mapOf("useAntidote" to false))
        val medium = g.first(PlayerRole.MEDIUM)
        waitForSubPhase(g.gameId, NightSubPhase.MEDIUM_PICK)
        ok(g.token(medium), g.gameId, "MEDIUM_CHECK", g.villagers[1].userId)
        waitForSubPhase(g.gameId, NightSubPhase.MEDIUM_RESULT)
        ok(g.token(medium), g.gameId, "MEDIUM_CONFIRM")
        waitForSubPhase(g.gameId, NightSubPhase.GUARD_PICK)
        ok(g.token(g.first(PlayerRole.GUARD)), g.gameId, "GUARD_SKIP")
        waitForSubPhase(g.gameId, NightSubPhase.COMPLETE)

        ok(g.hostToken, g.gameId, "REVEAL_NIGHT_RESULT")
        assertThat(gamePlayerRepository.findByGameIdAndUserId(g.gameId, victim.userId).orElseThrow().alive)
            .describedAs("the lone mechanical wolf's target dies at dawn").isFalse()
    }

    @Test
    fun `pack alive - the mechanical wolf has no kill in its turn`() {
        val g = setupGame("LKP")
        val mech = g.token(g.mech)

        ok(g.hostToken, g.gameId, "START_NIGHT")
        waitForSubPhase(g.gameId, NightSubPhase.WEREWOLF_PICK)
        ok(g.token(g.packWolves.first()), g.gameId, "WOLF_KILL", g.villagers[0].userId)

        waitForSubPhase(g.gameId, NightSubPhase.MECH_WOLF_PICK)
        assertThat(nightState(g.gameId, mech)["mechKillPending"]).isEqualTo(false)
        rejected(mech, g.gameId, "WOLF_KILL", g.villagers[1].userId)
        ok(mech, g.gameId, "MECH_SKIP")
        waitForSubPhase(g.gameId, NightSubPhase.MECH_WOLF_RESULT)
    }
}
