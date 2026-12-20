package com.werewolf.integration.controller

import com.werewolf.integration.TestConstants.FIELD_NICKNAME
import com.werewolf.integration.TestConstants.FIELD_TOKEN
import com.werewolf.integration.TestConstants.FIELD_USER
import com.werewolf.integration.TestConstants.FIELD_USER_ID
import com.werewolf.integration.TestConstants.LOGIN_URL
import com.werewolf.model.*
import com.werewolf.repository.GamePlayerRepository
import com.werewolf.repository.GameRepository
import com.werewolf.repository.PerkRepository
import com.werewolf.repository.RoomRepository
import com.werewolf.service.PERK_VOTE_INSIGHT
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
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
import org.springframework.http.ResponseEntity
import org.springframework.test.context.ActiveProfiles

/**
 * HTTP contract of the notes and 本局VIP endpoints: who may call them, and the
 * error `code` the client translates.
 */
@AutoConfigureTestRestTemplate
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class GameNotesControllerTest {

    @Autowired lateinit var restTemplate: TestRestTemplate
    @Autowired lateinit var perkRepository: PerkRepository
    @Autowired lateinit var roomRepository: RoomRepository
    @Autowired lateinit var gameRepository: GameRepository
    @Autowired lateinit var gamePlayerRepository: GamePlayerRepository

    private lateinit var meToken: String
    private lateinit var me: String
    private lateinit var other: String
    private var gameId = 0

    @BeforeEach
    fun setUp() {
        if (perkRepository.findById(PERK_VOTE_INSIGHT).isEmpty)
            perkRepository.save(Perk(PERK_VOTE_INSIGHT, "本局VIP", "test", 150))
        login("notes-me").let { meToken = it.first; me = it.second }
        other = login("notes-other").second
        val roomId = roomRepository.save(
            Room(roomCode = (100..999).random().toString(), hostUserId = me, totalPlayers = 6, config = GameConfig()),
        ).roomId ?: error("room not persisted")
        gameId = gameRepository.save(Game(roomId = roomId, hostUserId = me, phase = GamePhase.DAY_DISCUSSION))
            .gameId ?: error("game not persisted")
        listOf(me, other).forEachIndexed { i, u ->
            gamePlayerRepository.save(GamePlayer(gameId = gameId, userId = u, seatIndex = i, role = PlayerRole.VILLAGER))
        }
    }

    private fun login(prefix: String): Pair<String, String> {
        val body = restTemplate.postForEntity(
            LOGIN_URL, mapOf(FIELD_NICKNAME to "$prefix-${System.nanoTime() % 100000}"), Map::class.java,
        ).body ?: error("no login body")
        return (body[FIELD_TOKEN] as String) to ((body[FIELD_USER] as Map<*, *>)[FIELD_USER_ID] as String)
    }

    private fun call(method: HttpMethod, path: String, token: String, body: Any? = null): ResponseEntity<Any> {
        val headers = HttpHeaders().also { it.setBearerAuth(token); it.contentType = MediaType.APPLICATION_JSON }
        return restTemplate.exchange("/api/game/$gameId/$path", method, HttpEntity(body, headers), Any::class.java)
    }

    @Test
    fun `a user outside the game gets 403 on every endpoint`() {
        val stranger = login("notes-x").first
        assertThat(call(HttpMethod.GET, "notes", stranger).statusCode).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(call(HttpMethod.PUT, "notes", stranger, mapOf("targetUserId" to other, "text" to "x", "dayNumber" to 1)).statusCode)
            .isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(call(HttpMethod.GET, "vote-insight", stranger).statusCode).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(call(HttpMethod.POST, "vote-insight/unlock", stranger).statusCode).isEqualTo(HttpStatus.FORBIDDEN)
    }

    @Test
    fun `unlock with too few credits is 400 INSUFFICIENT_CREDITS and stays locked`() {
        val resp = call(HttpMethod.POST, "vote-insight/unlock", meToken)

        assertThat(resp.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat((resp.body as Map<*, *>)["code"]).isEqualTo("INSUFFICIENT_CREDITS")
        val view = call(HttpMethod.GET, "vote-insight", meToken).body as Map<*, *>
        assertThat(view["unlocked"]).isEqualTo(false)
        assertThat(view["votes"]).isNull()
    }

    @Test
    fun `a note is saved and read back, and a note on myself is 400 NOTE_REJECTED`() {
        val saved = call(HttpMethod.PUT, "notes", meToken, mapOf("targetUserId" to other, "text" to "claims seer", "dayNumber" to 1))
        assertThat(saved.statusCode).isEqualTo(HttpStatus.OK)

        val list = call(HttpMethod.GET, "notes", meToken).body as List<*>
        assertThat(list).containsExactly(mapOf("targetUserId" to other, "dayNumber" to 1, "text" to "claims seer", "dayNumber" to 1))

        val self = call(HttpMethod.PUT, "notes", meToken, mapOf("targetUserId" to me, "text" to "x", "dayNumber" to 1))
        assertThat(self.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat((self.body as Map<*, *>)["code"]).isEqualTo("NOTE_REJECTED")
    }
}
