package com.werewolf.integration

import com.werewolf.integration.TestConstants.CREATE_ROOM_URL
import com.werewolf.integration.TestConstants.FIELD_CONFIG
import com.werewolf.integration.TestConstants.FIELD_ROOM_CODE
import com.werewolf.integration.TestConstants.FIELD_ROOM_ID
import com.werewolf.integration.TestConstants.FIELD_TOKEN
import com.werewolf.integration.TestConstants.FIELD_TOTAL_PLAYERS
import com.werewolf.integration.TestConstants.JOIN_ROOM_URL
import com.werewolf.integration.TestConstants.LOGIN_URL
import com.werewolf.model.*
import com.werewolf.repository.GamePlayerRepository
import com.werewolf.repository.GameRepository
import com.werewolf.repository.NightPhaseRepository
import com.werewolf.repository.SheriffElectionRepository
import com.werewolf.service.SheriffService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.resttestclient.TestRestTemplate
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.context.ActiveProfiles

@AutoConfigureTestRestTemplate
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class SheriffElectionEdgeCaseIntegrationTest {

    @Autowired lateinit var restTemplate: TestRestTemplate
    @Autowired lateinit var gameRepository: GameRepository
    @Autowired lateinit var gamePlayerRepository: GamePlayerRepository
    @Autowired lateinit var sheriffElectionRepository: SheriffElectionRepository
    @Autowired lateinit var nightPhaseRepository: NightPhaseRepository

    companion object {
        const val START_URL = "/api/game/start"
        const val SEAT_URL = "/api/room/seat"
        const val READY_URL = "/api/room/ready"
        const val ACTION_URL = "/api/game/action"
    }

    private data class TestPlayer(val token: String, val userId: String)

    private fun login(nickname: String): TestPlayer {
        @Suppress("UNCHECKED_CAST")
        val body = restTemplate.postForEntity(LOGIN_URL, mapOf("nickname" to nickname), Map::class.java).body!!
        val token = body[FIELD_TOKEN] as String
        val userId = (body["user"] as Map<*, *>)["userId"] as String
        return TestPlayer(token, userId)
    }

    private fun headers(token: String) = HttpHeaders().also {
        it.setBearerAuth(token)
        it.contentType = MediaType.APPLICATION_JSON
    }

    private fun action(
        token: String, gameId: Int, actionType: String, targetUserId: String? = null, payload: Map<String, Any?>? = null,
    ) =
        restTemplate.postForEntity(
            ACTION_URL,
            HttpEntity(
                mapOf("gameId" to gameId, "actionType" to actionType, "targetUserId" to targetUserId, "payload" to payload),
                headers(token)
            ),
            Map::class.java
        )

    /**
     * Set up a 6-player room with hasSheriff=true.
     * Returns (players[0..5], roomId).
     */
    private fun setupSheriffRoom(prefix: String): Pair<List<TestPlayer>, Int> {
        val players = (0..5).map { login("${prefix}P$it") }
        val host = players[0]

        @Suppress("UNCHECKED_CAST")
        val roomBody = restTemplate.postForEntity(
            CREATE_ROOM_URL,
            HttpEntity(
                mapOf(FIELD_CONFIG to mapOf("perksAllowed" to false, 
                    FIELD_TOTAL_PLAYERS to 6,
                    "roles" to listOf("WEREWOLF", "SEER", "WITCH", "VILLAGER", "VILLAGER"),
                    "hasSheriff" to true,
                )),
                headers(host.token)
            ),
            Map::class.java
        ).body!! as Map<String, Any?>

        val roomId = (roomBody[FIELD_ROOM_ID] as String).toInt()
        val roomCode = roomBody[FIELD_ROOM_CODE] as String

        restTemplate.postForEntity(SEAT_URL, HttpEntity(mapOf("seatIndex" to 0, "roomId" to roomId), headers(host.token)), Map::class.java)

        players.drop(1).forEachIndexed { idx, player ->
            restTemplate.postForEntity(JOIN_ROOM_URL, HttpEntity(mapOf("roomCode" to roomCode), headers(player.token)), Map::class.java)
            restTemplate.postForEntity(SEAT_URL, HttpEntity(mapOf("seatIndex" to idx + 1, "roomId" to roomId), headers(player.token)), Map::class.java)
            restTemplate.postForEntity(READY_URL, HttpEntity(mapOf("ready" to true, "roomId" to roomId), headers(player.token)), Map::class.java)
        }

        return players to roomId
    }

    /**
     * Variant B: arrange production-equivalent state for sheriff election
     * (phase=SHERIFF_ELECTION/SIGNUP with a completed Day 1 NightPhase).
     * Bypasses START_NIGHT + night actions + REVEAL_NIGHT_RESULT — the
     * full night flow is not the focus of these tests.
     */
    private fun startGameAndOpenSheriffElection(players: List<TestPlayer>, roomId: Int): Int {
        val host = players[0]
        val startResp = restTemplate.postForEntity(
            START_URL, HttpEntity(mapOf("roomId" to roomId), headers(host.token)), Map::class.java
        )
        assertThat(startResp.statusCode).isEqualTo(HttpStatus.OK)

        val game = gameRepository.findAll().first { it.roomId == roomId }
        val gameId = game.gameId!!

        players.forEach { player ->
            assertThat(action(player.token, gameId, "CONFIRM_ROLE").statusCode).isEqualTo(HttpStatus.OK)
        }

        game.phase = GamePhase.SHERIFF_ELECTION
        game.subPhase = null
        game.dayNumber = 1
        gameRepository.save(game)
        nightPhaseRepository.save(NightPhase(gameId = gameId, dayNumber = 1).also {
            it.subPhase = NightSubPhase.COMPLETE
        })
        sheriffElectionRepository.save(SheriffElection(gameId = gameId))
        return gameId
    }

    /** Host sets the speech order (first in seat order, clockwise) if speeches have not started. */
    private fun setSpeechOrderIfUnset(hostToken: String, gameId: Int) {
        val election = sheriffElectionRepository.findByGameId(gameId).orElseThrow()
        if (election.subPhase != ElectionSubPhase.SPEECH || election.currentSpeakerIdx != SheriffService.NO_SPEAKER) return
        val first = election.speakingOrder!!.split(",").first()
        assertThat(
            action(hostToken, gameId, "SHERIFF_SET_SPEECH_ORDER", first, mapOf("direction" to "CLOCKWISE")).statusCode
        ).isEqualTo(HttpStatus.OK)
    }

    /** The host starts the current speaker's countdown and force-ends it. Returns the force-end response. */
    private fun endSpeech(hostToken: String, gameId: Int): org.springframework.http.ResponseEntity<Map<*, *>> {
        action(hostToken, gameId, "SPEECH_START", payload = mapOf("durationSeconds" to 75))
        return action(hostToken, gameId, "SPEECH_END")
    }

    /** Advance speech until VOTING sub-phase. */
    private fun advanceSpeechUntilVoting(hostToken: String, gameId: Int) {
        setSpeechOrderIfUnset(hostToken, gameId)
        for (i in 0..9) { // safety limit
            val election = sheriffElectionRepository.findByGameId(gameId).orElseThrow()
            if (election.subPhase == ElectionSubPhase.VOTING) return
            endSpeech(hostToken, gameId)
        }
        val election = sheriffElectionRepository.findByGameId(gameId).orElseThrow()
        assertThat(election.subPhase).isEqualTo(ElectionSubPhase.VOTING)
    }

    // ── Case 1: Speech quitter cannot vote ────────────────────────────────────

    @Test
    fun `sheriff election - speech quitter cannot vote`() {
        val (players, roomId) = setupSheriffRoom("EC1")
        val host = players[0]; val g1 = players[1]; val g2 = players[2]; val g3 = players[3]
        val g4 = players[4]; val g5 = players[5]
        val gameId = startGameAndOpenSheriffElection(players, roomId)

        // SIGNUP: g1, g2, g3 campaign; others pass. Auto-transition fires on
        // the last decision.
        assertThat(action(g1.token, gameId, "SHERIFF_CAMPAIGN").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(g2.token, gameId, "SHERIFF_CAMPAIGN").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(g3.token, gameId, "SHERIFF_CAMPAIGN").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(host.token, gameId, "SHERIFF_PASS").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(g4.token, gameId, "SHERIFF_PASS").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(g5.token, gameId, "SHERIFF_PASS").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(sheriffElectionRepository.findByGameId(gameId).orElseThrow().subPhase)
            .isEqualTo(ElectionSubPhase.SPEECH)

        // SPEECH: g3 quits during speech, then advance to VOTING (handles random order)
        assertThat(action(g3.token, gameId, "SHERIFF_QUIT_CAMPAIGN").statusCode).isEqualTo(HttpStatus.OK)
        advanceSpeechUntilVoting(host.token, gameId)

        // g3's vote should be REJECTED (quit during speech → forfeited vote)
        val g3VoteResp = action(g3.token, gameId, "SHERIFF_VOTE", g1.userId)
        assertThat(g3VoteResp.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        @Suppress("UNCHECKED_CAST")
        val g3VoteBody = g3VoteResp.body as Map<String, Any?>
        assertThat(g3VoteBody["error"] as String).contains("quit")

        // g3's abstain should also be REJECTED
        val g3AbstainResp = action(g3.token, gameId, "SHERIFF_ABSTAIN")
        assertThat(g3AbstainResp.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        @Suppress("UNCHECKED_CAST")
        val g3AbstainBody = g3AbstainResp.body as Map<String, Any?>
        assertThat(g3AbstainBody["error"] as String).contains("quit")

        // Other eligible players vote → g1 wins.
        // g1 and g2 are RUNNING candidates (cannot vote/abstain — auto-counted as ineligible).
        // g3 quit during speech (also cannot vote).
        // Eligible voters: host, g4, g5.
        assertThat(action(host.token, gameId, "SHERIFF_VOTE", g1.userId).statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(g4.token, gameId, "SHERIFF_VOTE", g1.userId).statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(g5.token, gameId, "SHERIFF_VOTE", g1.userId).statusCode).isEqualTo(HttpStatus.OK)

        // Host reveals → single winner g1
        assertThat(action(host.token, gameId, "SHERIFF_REVEAL_RESULT").statusCode).isEqualTo(HttpStatus.OK)
        val resultElection = sheriffElectionRepository.findByGameId(gameId).orElseThrow()
        assertThat(resultElection.subPhase).isEqualTo(ElectionSubPhase.RESULT)
        assertThat(resultElection.electedSheriffUserId).isEqualTo(g1.userId)

        val savedGame = gameRepository.findById(gameId).orElseThrow()
        assertThat(savedGame.sheriffUserId).isEqualTo(g1.userId)
        val g1Player = gamePlayerRepository.findByGameIdAndUserId(gameId, g1.userId).orElseThrow()
        assertThat(g1Player.sheriff).isTrue()
    }

    // ── Case 1.a: The others quit → the last candidate is elected at once ───────
    //
    // Since 2026-12-04 the last candidate left is elected with no vote, so the
    // "everybody quit" dead-end (game 18 / room 22, 2026-05-09) can no longer be
    // reached by quits; SheriffServiceTest still covers that branch.

    @Test
    fun `sheriff election - the others quitting elects the last candidate at once`() {
        val (players, roomId) = setupSheriffRoom("EC1a")
        val host = players[0]; val g1 = players[1]; val g2 = players[2]; val g3 = players[3]
        val g4 = players[4]; val g5 = players[5]
        val gameId = startGameAndOpenSheriffElection(players, roomId)

        // SIGNUP: g1, g2, g3 campaign; others pass. Auto-transition fires on
        // the last decision → game lands in SPEECH directly.
        assertThat(action(g1.token, gameId, "SHERIFF_CAMPAIGN").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(g2.token, gameId, "SHERIFF_CAMPAIGN").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(g3.token, gameId, "SHERIFF_CAMPAIGN").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(host.token, gameId, "SHERIFF_PASS").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(g4.token, gameId, "SHERIFF_PASS").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(g5.token, gameId, "SHERIFF_PASS").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(sheriffElectionRepository.findByGameId(gameId).orElseThrow().subPhase)
            .isEqualTo(ElectionSubPhase.SPEECH)

        // g1 and g2 quit during speech → g3 is the only one left
        assertThat(action(g1.token, gameId, "SHERIFF_QUIT_CAMPAIGN").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(sheriffElectionRepository.findByGameId(gameId).orElseThrow().subPhase)
            .isEqualTo(ElectionSubPhase.SPEECH)
        assertThat(action(g2.token, gameId, "SHERIFF_QUIT_CAMPAIGN").statusCode).isEqualTo(HttpStatus.OK)

        val election = sheriffElectionRepository.findByGameId(gameId).orElseThrow()
        assertThat(election.subPhase).isEqualTo(ElectionSubPhase.RESULT)
        assertThat(election.electedSheriffUserId).isEqualTo(g3.userId)
        val game = gameRepository.findById(gameId).orElseThrow()
        assertThat(game.phase).isEqualTo(GamePhase.SHERIFF_ELECTION)
        assertThat(game.sheriffUserId).isEqualTo(g3.userId)
    }

    // ── Case 1.b: All abstain → re-vote at once → all abstain again → TIED → host appoints ──

    @Test
    fun `sheriff election - all abstain twice (round 1 and the re-vote) creates TIED state, host appoints sheriff`() {
        val (players, roomId) = setupSheriffRoom("EC1b")
        val host = players[0]; val g1 = players[1]; val g2 = players[2]; val g3 = players[3]
        val g4 = players[4]; val g5 = players[5]
        val gameId = startGameAndOpenSheriffElection(players, roomId)

        // SIGNUP: g1, g2, g3 campaign; others pass. Auto-transition fires on
        // the last decision.
        assertThat(action(g1.token, gameId, "SHERIFF_CAMPAIGN").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(g2.token, gameId, "SHERIFF_CAMPAIGN").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(g3.token, gameId, "SHERIFF_CAMPAIGN").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(host.token, gameId, "SHERIFF_PASS").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(g4.token, gameId, "SHERIFF_PASS").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(g5.token, gameId, "SHERIFF_PASS").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(sheriffElectionRepository.findByGameId(gameId).orElseThrow().subPhase)
            .isEqualTo(ElectionSubPhase.SPEECH)

        // SPEECH: advance through all speeches → VOTING
        advanceSpeechUntilVoting(host.token, gameId)

        // Eligible voters abstain: host, g4, g5.
        // g1, g2, g3 are RUNNING candidates and cannot vote/abstain — they are auto-counted as ineligible.
        assertThat(action(host.token, gameId, "SHERIFF_ABSTAIN").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(g4.token, gameId, "SHERIFF_ABSTAIN").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(g5.token, gameId, "SHERIFF_ABSTAIN").statusCode).isEqualTo(HttpStatus.OK)

        // Round 1 with no votes: no speeches, the re-vote opens at once for every running candidate.
        assertThat(action(host.token, gameId, "SHERIFF_REVEAL_RESULT").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(sheriffElectionRepository.findByGameId(gameId).orElseThrow().subPhase).isEqualTo(ElectionSubPhase.VOTING)
        listOf(host, g4, g5).forEach {
            assertThat(action(it.token, gameId, "SHERIFF_ABSTAIN").statusCode).isEqualTo(HttpStatus.OK)
        }

        // The re-vote has no votes either → TIED (host appoints)
        assertThat(action(host.token, gameId, "SHERIFF_REVEAL_RESULT").statusCode).isEqualTo(HttpStatus.OK)

        val tiedElection = sheriffElectionRepository.findByGameId(gameId).orElseThrow()
        assertThat(tiedElection.subPhase).isEqualTo(ElectionSubPhase.TIED)

        // Host appoints g1 as sheriff
        assertThat(action(host.token, gameId, "SHERIFF_APPOINT", g1.userId).statusCode).isEqualTo(HttpStatus.OK)
        val resultElection = sheriffElectionRepository.findByGameId(gameId).orElseThrow()
        assertThat(resultElection.subPhase).isEqualTo(ElectionSubPhase.RESULT)
        assertThat(resultElection.electedSheriffUserId).isEqualTo(g1.userId)

        // Verify sheriff flag is set on game and player
        val savedGame = gameRepository.findById(gameId).orElseThrow()
        assertThat(savedGame.sheriffUserId).isEqualTo(g1.userId)
        val g1Player = gamePlayerRepository.findByGameIdAndUserId(gameId, g1.userId).orElseThrow()
        assertThat(g1Player.sheriff).isTrue()
    }
}
