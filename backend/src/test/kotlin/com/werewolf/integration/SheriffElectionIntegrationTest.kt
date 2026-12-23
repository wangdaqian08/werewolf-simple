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
class SheriffElectionIntegrationTest {

    @Autowired lateinit var restTemplate: TestRestTemplate
    @Autowired lateinit var gameRepository: GameRepository
    @Autowired lateinit var gamePlayerRepository: GamePlayerRepository
    @Autowired lateinit var sheriffElectionRepository: SheriffElectionRepository
    @Autowired lateinit var nightPhaseRepository: NightPhaseRepository
    @Autowired lateinit var events: org.springframework.context.ApplicationEventPublisher

    companion object {
        const val START_URL = "/api/game/start"
        const val SEAT_URL = "/api/room/seat"
        const val READY_URL = "/api/room/ready"
        const val ACTION_URL = "/api/game/action"
    }

    private data class TestPlayer(val token: String, val userId: String)
    private data class Sextuple(val host: TestPlayer, val g1: TestPlayer, val g2: TestPlayer, val g3: TestPlayer, val g4: TestPlayer, val g5: TestPlayer, val roomId: Int)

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
        token: String,
        gameId: Int,
        actionType: String,
        targetUserId: String? = null,
        payload: Map<String, Any?>? = null,
    ) =
        restTemplate.postForEntity(
            ACTION_URL,
            HttpEntity(
                mapOf(
                    "gameId" to gameId,
                    "actionType" to actionType,
                    "targetUserId" to targetUserId,
                    "payload" to payload,
                ),
                headers(token)
            ),
            Map::class.java
        )

    /**
     * Set up a 4-player room with hasSheriff=true.
     * Returns (host, g1, g2, g3, roomId).
     */
    private fun setupSheriffRoom(prefix: String, speechOrder: String = "HOST_DRAW"): Sextuple {
        val host = login("${prefix}H")
        val g1   = login("${prefix}G1")
        val g2   = login("${prefix}G2")
        val g3   = login("${prefix}G3")
        val g4   = login("${prefix}G4")
        val g5   = login("${prefix}G5")

        @Suppress("UNCHECKED_CAST")
        val roomBody = restTemplate.postForEntity(
            CREATE_ROOM_URL,
            HttpEntity(
                mapOf(FIELD_CONFIG to mapOf("perksAllowed" to false, FIELD_TOTAL_PLAYERS to 6, "roles" to listOf("WEREWOLF", "SEER", "WITCH", "VILLAGER", "VILLAGER"), "hasSheriff" to true, "sheriffSpeechOrder" to speechOrder)),
                headers(host.token)
            ),
            Map::class.java
        ).body!! as Map<String, Any?>

        val roomId   = (roomBody[FIELD_ROOM_ID] as String).toInt()
        val roomCode = roomBody[FIELD_ROOM_CODE] as String

        // Host claims seat 0
        restTemplate.postForEntity(SEAT_URL, HttpEntity(mapOf("seatIndex" to 0, "roomId" to roomId), headers(host.token)), Map::class.java)

        // Guests join, claim seats, go ready
        listOf(g1, g2, g3, g4, g5).forEachIndexed { idx, player ->
            restTemplate.postForEntity(JOIN_ROOM_URL, HttpEntity(mapOf("roomCode" to roomCode), headers(player.token)), Map::class.java)
            restTemplate.postForEntity(SEAT_URL, HttpEntity(mapOf("seatIndex" to idx + 1, "roomId" to roomId), headers(player.token)), Map::class.java)
            restTemplate.postForEntity(READY_URL, HttpEntity(mapOf("ready" to true, "roomId" to roomId), headers(player.token)), Map::class.java)
        }

        return Sextuple(host, g1, g2, g3, g4, g5, roomId)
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
        for (i in 0..9) {
            val election = sheriffElectionRepository.findByGameId(gameId).orElseThrow()
            if (election.subPhase == ElectionSubPhase.VOTING) return
            endSpeech(hostToken, gameId)
        }
        val election = sheriffElectionRepository.findByGameId(gameId).orElseThrow()
        assertThat(election.subPhase).isEqualTo(ElectionSubPhase.VOTING)
    }

    /**
     * Start game, confirm all roles, and arrange production-equivalent state
     * for sheriff election: phase=SHERIFF_ELECTION/SIGNUP with a completed
     * Day 1 NightPhase. Production reaches this via START_NIGHT → night
     * actions → REVEAL_NIGHT_RESULT, but we bypass the full night here since
     * the night flow is not under test.
     */
    private fun startGameAndOpenSheriffElection(host: TestPlayer, players: List<TestPlayer>, roomId: Int): Int {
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

    // ── Test 1: Single winner path ────────────────────────────────────────────

    @Test
    fun `sheriff election - single candidate wins, sheriffUserId and sheriff flag are set, game advances to NIGHT`() {
        val (host, g1, g2, g3, g4, g5, roomId) = setupSheriffRoom("SE1")
        val allPlayers = listOf(host, g1, g2, g3, g4, g5)
        val gameId = startGameAndOpenSheriffElection(host, allPlayers, roomId)

        // SIGNUP: g1 and g2 campaign; others pass. After the 6th decision lands,
        // the backend auto-transitions to SPEECH (no host SHERIFF_START_SPEECH
        // needed — players must not see who joined, so the host has no basis
        // for an early-start button).
        assertThat(action(g1.token, gameId, "SHERIFF_CAMPAIGN").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(g2.token, gameId, "SHERIFF_CAMPAIGN").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(g3.token, gameId, "SHERIFF_PASS").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(g4.token, gameId, "SHERIFF_PASS").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(g5.token, gameId, "SHERIFF_PASS").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(host.token, gameId, "SHERIFF_PASS").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(sheriffElectionRepository.findByGameId(gameId).orElseThrow().subPhase)
            .isEqualTo(ElectionSubPhase.SPEECH)

        // SPEECH: advance until VOTING (handles random speaking order)
        advanceSpeechUntilVoting(host.token, gameId)

        // VOTING: host, g3, g4, g5 vote for g1.
        // g1 and g2 (RUNNING candidates) cannot vote — auto-counted as ineligible.
        assertThat(action(host.token, gameId, "SHERIFF_VOTE", g1.userId).statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(g3.token, gameId, "SHERIFF_VOTE", g1.userId).statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(g4.token, gameId, "SHERIFF_VOTE", g1.userId).statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(g5.token, gameId, "SHERIFF_VOTE", g1.userId).statusCode).isEqualTo(HttpStatus.OK)

        // RESULT: host reveals → single winner → g1 elected
        assertThat(action(host.token, gameId, "SHERIFF_REVEAL_RESULT").statusCode).isEqualTo(HttpStatus.OK)

        // Assert election is in RESULT sub-phase
        val election = sheriffElectionRepository.findByGameId(gameId).orElseThrow()
        assertThat(election.subPhase).isEqualTo(ElectionSubPhase.RESULT)
        assertThat(election.electedSheriffUserId).isEqualTo(g1.userId)

        // Assert game.sheriffUserId is set and sheriff flag on the player
        val savedGame = gameRepository.findById(gameId).orElseThrow()
        assertThat(savedGame.sheriffUserId).isEqualTo(g1.userId)
        val g1Player = gamePlayerRepository.findByGameIdAndUserId(gameId, g1.userId).orElseThrow()
        assertThat(g1Player.sheriff).isTrue()
    }

    // ── Test 1b: Only one candidate → elected at once ─────────────────────────

    @Test
    fun `sheriff election - the only candidate is elected when sign-up ends, with no speech and no vote`() {
        val (host, g1, g2, g3, g4, g5, roomId) = setupSheriffRoom("SE1b")
        val gameId = startGameAndOpenSheriffElection(host, listOf(host, g1, g2, g3, g4, g5), roomId)

        assertThat(action(g1.token, gameId, "SHERIFF_CAMPAIGN").statusCode).isEqualTo(HttpStatus.OK)
        listOf(host, g2, g3, g4, g5).forEach {
            assertThat(action(it.token, gameId, "SHERIFF_PASS").statusCode).isEqualTo(HttpStatus.OK)
        }

        val election = sheriffElectionRepository.findByGameId(gameId).orElseThrow()
        assertThat(election.subPhase).isEqualTo(ElectionSubPhase.RESULT)
        assertThat(election.electedSheriffUserId).isEqualTo(g1.userId)
        assertThat(gameRepository.findById(gameId).orElseThrow().sheriffUserId).isEqualTo(g1.userId)
        assertThat(gamePlayerRepository.findByGameIdAndUserId(gameId, g1.userId).orElseThrow().sheriff).isTrue()

        // The host dismisses RESULT as after a voted win.
        assertThat(action(host.token, gameId, "SHERIFF_END_RESULT").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(gameRepository.findById(gameId).orElseThrow().phase).isEqualTo(GamePhase.DAY_DISCUSSION)
    }

    // ── Test 2: Tie then appoint ──────────────────────────────────────────────

    @Test
    fun `sheriff election - tied vote, tied again in the re-vote, host appoints, sheriffUserId is set`() {
        val (host, g1, g2, g3, g4, g5, roomId) = setupSheriffRoom("SE2")
        val allPlayers = listOf(host, g1, g2, g3, g4, g5)
        val gameId = startGameAndOpenSheriffElection(host, allPlayers, roomId)

        // SIGNUP: g1 and g2 both campaign. Auto-transition fires once all 6
        // decide — no SHERIFF_START_SPEECH needed.
        assertThat(action(g1.token, gameId, "SHERIFF_CAMPAIGN").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(g2.token, gameId, "SHERIFF_CAMPAIGN").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(host.token, gameId, "SHERIFF_PASS").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(g3.token, gameId, "SHERIFF_PASS").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(g4.token, gameId, "SHERIFF_PASS").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(g5.token, gameId, "SHERIFF_PASS").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(sheriffElectionRepository.findByGameId(gameId).orElseThrow().subPhase)
            .isEqualTo(ElectionSubPhase.SPEECH)

        // SPEECH: host sets the order, then 2 candidates → 2 advances to reach VOTING
        setSpeechOrderIfUnset(host.token, gameId)
        assertThat(endSpeech(host.token, gameId).statusCode).isEqualTo(HttpStatus.OK)
        // The second speech runs out instead of being force-ended: time-up opens the vote too.
        assertThat(action(host.token, gameId, "SPEECH_START", payload = mapOf("durationSeconds" to 75)).statusCode)
            .isEqualTo(HttpStatus.OK)
        val run = gameRepository.findById(gameId).orElseThrow().timerStartedAt ?: error("the clock is not running")
        events.publishEvent(com.werewolf.game.timer.SpeechTimerExpired(gameId, run - 1)) // another run: dropped
        assertThat(sheriffElectionRepository.findByGameId(gameId).orElseThrow().subPhase).isEqualTo(ElectionSubPhase.SPEECH)
        events.publishEvent(com.werewolf.game.timer.SpeechTimerExpired(gameId, run))
        assertThat(sheriffElectionRepository.findByGameId(gameId).orElseThrow().subPhase).isEqualTo(ElectionSubPhase.VOTING)
        assertThat(gameRepository.findById(gameId).orElseThrow().timerRunning).isFalse()

        // VOTING: split votes → g1 gets 2, g2 gets 2 → TIE
        // g1 and g2 are RUNNING candidates and cannot vote — they are auto-counted as ineligible.
        // Eligible voters: host, g3, g4, g5. host→g1, g3→g2, g4→g1, g5→g2.
        assertThat(action(host.token, gameId, "SHERIFF_VOTE", g1.userId).statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(g3.token, gameId, "SHERIFF_VOTE", g2.userId).statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(g4.token, gameId, "SHERIFF_VOTE", g1.userId).statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(g5.token, gameId, "SHERIFF_VOTE", g2.userId).statusCode).isEqualTo(HttpStatus.OK)

        // First tie: the tied candidates speak again, then the same voters vote again.
        assertThat(action(host.token, gameId, "SHERIFF_REVEAL_RESULT").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(sheriffElectionRepository.findByGameId(gameId).orElseThrow().subPhase).isEqualTo(ElectionSubPhase.SPEECH)
        advanceSpeechUntilVoting(host.token, gameId)
        assertThat(action(host.token, gameId, "SHERIFF_VOTE", g1.userId).statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(g3.token, gameId, "SHERIFF_VOTE", g2.userId).statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(g4.token, gameId, "SHERIFF_VOTE", g1.userId).statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(g5.token, gameId, "SHERIFF_VOTE", g2.userId).statusCode).isEqualTo(HttpStatus.OK)

        // TIED again: host reveals result
        assertThat(action(host.token, gameId, "SHERIFF_REVEAL_RESULT").statusCode).isEqualTo(HttpStatus.OK)
        val tiedElection = sheriffElectionRepository.findByGameId(gameId).orElseThrow()
        assertThat(tiedElection.subPhase).isEqualTo(ElectionSubPhase.TIED)

        // APPOINT: host appoints g1
        assertThat(action(host.token, gameId, "SHERIFF_APPOINT", g1.userId).statusCode).isEqualTo(HttpStatus.OK)

        // Assert election moves to RESULT with g1 elected
        val resultElection = sheriffElectionRepository.findByGameId(gameId).orElseThrow()
        assertThat(resultElection.subPhase).isEqualTo(ElectionSubPhase.RESULT)
        assertThat(resultElection.electedSheriffUserId).isEqualTo(g1.userId)

        // Assert game.sheriffUserId is set and sheriff flag on the player
        val savedGame = gameRepository.findById(gameId).orElseThrow()
        assertThat(savedGame.sheriffUserId).isEqualTo(g1.userId)
        val g1Player = gamePlayerRepository.findByGameIdAndUserId(gameId, g1.userId).orElseThrow()
        assertThat(g1Player.sheriff).isTrue()
    }

    // ── Test 3: No-candidate shortcut ─────────────────────────────────────────

    @Test
    fun `sheriff election - no candidates auto-advances to day discussion`() {
        // Variant B: when no one runs, sheriff election ends immediately and
        // the game returns to DAY_DISCUSSION/RESULT_HIDDEN. With the SIGNUP
        // auto-transition (2026-05-11), this fires the moment the last player
        // passes — no host SHERIFF_START_SPEECH is required (or accepted).
        val (host, g1, g2, g3, g4, g5, roomId) = setupSheriffRoom("SE3")
        val allPlayers = listOf(host, g1, g2, g3, g4, g5)
        val gameId = startGameAndOpenSheriffElection(host, allPlayers, roomId)

        // SIGNUP: all players pass — no candidates. The 6th pass triggers the
        // auto-advance.
        assertThat(action(host.token, gameId, "SHERIFF_PASS").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(g1.token, gameId, "SHERIFF_PASS").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(g2.token, gameId, "SHERIFF_PASS").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(g3.token, gameId, "SHERIFF_PASS").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(g4.token, gameId, "SHERIFF_PASS").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(g5.token, gameId, "SHERIFF_PASS").statusCode).isEqualTo(HttpStatus.OK)

        val savedGame = gameRepository.findById(gameId).orElseThrow()
        assertThat(savedGame.phase).isEqualTo(GamePhase.DAY_DISCUSSION)
        // Variant B: post-sheriff auto-advance lands on RESULT_HIDDEN — host
        // still needs to click REVEAL_NIGHT_RESULT to apply pending kills and
        // flip to RESULT_REVEALED.
        assertThat(savedGame.subPhase).isEqualTo(DaySubPhase.RESULT_HIDDEN.name)
        assertThat(savedGame.dayNumber).isEqualTo(1)
        // No sheriff was elected
        assertThat(savedGame.sheriffUserId).isNull()
    }

    // ── Speech order: random (shuffled) ───────────────────────────────────────

    @Test
    fun `sheriff speeches - speaking order contains exactly the running candidates`() {
        val r = setupSheriffRoom("SOA")
        val gameId = startGameAndOpenSheriffElection(
            r.host, listOf(r.host, r.g1, r.g2, r.g3, r.g4, r.g5), r.roomId
        )
        val candidates = listOf(r.g5, r.g2, r.g4, r.g1, r.g3)
        candidates.forEach { p ->
            assertThat(action(p.token, gameId, "SHERIFF_CAMPAIGN").statusCode).isEqualTo(HttpStatus.OK)
        }
        // Host passes → every alive player has decided → auto-advance to SPEECH
        assertThat(action(r.host.token, gameId, "SHERIFF_PASS").statusCode).isEqualTo(HttpStatus.OK)

        val election = sheriffElectionRepository.findByGameId(gameId).orElseThrow()
        assertThat(election.subPhase).isEqualTo(ElectionSubPhase.SPEECH)
        // Seat order, nobody speaking until the host sets the order.
        assertThat(election.speakingOrder!!.split(","))
            .containsExactlyElementsOf(listOf(r.g1, r.g2, r.g3, r.g4, r.g5).map { it.userId })
        assertThat(election.currentSpeakerIdx).isEqualTo(SheriffService.NO_SPEAKER)
    }

    @Test
    fun `sheriff speech order - host draws seat 3 counter-clockwise, speeches follow that order`() {
        val r = setupSheriffRoom("SOD")
        val gameId = startGameAndOpenSheriffElection(
            r.host, listOf(r.host, r.g1, r.g2, r.g3, r.g4, r.g5), r.roomId
        )
        listOf(r.g1, r.g3, r.g5).forEach { assertThat(action(it.token, gameId, "SHERIFF_CAMPAIGN").statusCode).isEqualTo(HttpStatus.OK) }
        listOf(r.host, r.g2, r.g4).forEach { assertThat(action(it.token, gameId, "SHERIFF_PASS").statusCode).isEqualTo(HttpStatus.OK) }

        // Speeches cannot start before the order is set
        assertThat(endSpeech(r.host.token, gameId).statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        // Only the host sets it
        assertThat(
            action(r.g1.token, gameId, "SHERIFF_SET_SPEECH_ORDER", r.g3.userId, mapOf("direction" to "CLOCKWISE")).statusCode
        ).isEqualTo(HttpStatus.BAD_REQUEST)

        assertThat(
            action(r.host.token, gameId, "SHERIFF_SET_SPEECH_ORDER", r.g3.userId, mapOf("direction" to "COUNTER_CLOCKWISE")).statusCode
        ).isEqualTo(HttpStatus.OK)

        val election = sheriffElectionRepository.findByGameId(gameId).orElseThrow()
        // seats 1, 3, 5 running; start at 3 going down: 3 → 1 → 5
        assertThat(election.speakingOrder).isEqualTo(listOf(r.g3, r.g1, r.g5).joinToString(",") { it.userId })
        assertThat(election.currentSpeakerIdx).isEqualTo(0)
        // Set once: a second attempt is refused
        assertThat(
            action(r.host.token, gameId, "SHERIFF_SET_SPEECH_ORDER", r.g1.userId, mapOf("direction" to "CLOCKWISE")).statusCode
        ).isEqualTo(HttpStatus.BAD_REQUEST)
    }

    @Test
    fun `sheriff speech order - a RANDOM room starts the first speech at once and refuses a host draw`() {
        val r = setupSheriffRoom("SOR", speechOrder = "RANDOM")
        val gameId = startGameAndOpenSheriffElection(
            r.host, listOf(r.host, r.g1, r.g2, r.g3, r.g4, r.g5), r.roomId
        )
        listOf(r.g1, r.g3, r.g5).forEach { assertThat(action(it.token, gameId, "SHERIFF_CAMPAIGN").statusCode).isEqualTo(HttpStatus.OK) }
        listOf(r.host, r.g2, r.g4).forEach { assertThat(action(it.token, gameId, "SHERIFF_PASS").statusCode).isEqualTo(HttpStatus.OK) }

        val election = sheriffElectionRepository.findByGameId(gameId).orElseThrow()
        assertThat(election.subPhase).isEqualTo(ElectionSubPhase.SPEECH)
        assertThat(election.speakingOrder!!.split(",")).containsExactlyInAnyOrder(r.g1.userId, r.g3.userId, r.g5.userId)
        assertThat(election.currentSpeakerIdx).isEqualTo(0)
        assertThat(
            action(r.host.token, gameId, "SHERIFF_SET_SPEECH_ORDER", r.g3.userId, mapOf("direction" to "CLOCKWISE")).statusCode
        ).isEqualTo(HttpStatus.BAD_REQUEST)
        // Speeches run straight away.
        assertThat(endSpeech(r.host.token, gameId).statusCode).isEqualTo(HttpStatus.OK)
    }

    private fun sheriffState(token: String, gameId: Int): Map<*, *> =
        restTemplate.exchange("/api/game/$gameId/state", org.springframework.http.HttpMethod.GET, HttpEntity<Unit>(headers(token)), Map::class.java)
            .body!!["sheriffElection"] as Map<*, *>

    @Test
    fun `sheriff vote status - every player sees who has voted and who may vote, never a target`() {
        val r = setupSheriffRoom("SVS")
        val gameId = startGameAndOpenSheriffElection(r.host, listOf(r.host, r.g1, r.g2, r.g3, r.g4, r.g5), r.roomId)
        listOf(r.g1, r.g2).forEach { assertThat(action(it.token, gameId, "SHERIFF_CAMPAIGN").statusCode).isEqualTo(HttpStatus.OK) }
        listOf(r.host, r.g3, r.g4, r.g5).forEach { assertThat(action(it.token, gameId, "SHERIFF_PASS").statusCode).isEqualTo(HttpStatus.OK) }
        advanceSpeechUntilVoting(r.host.token, gameId)

        assertThat(action(r.host.token, gameId, "SHERIFF_VOTE", r.g1.userId).statusCode).isEqualTo(HttpStatus.OK)
        assertThat(action(r.g3.token, gameId, "SHERIFF_ABSTAIN").statusCode).isEqualTo(HttpStatus.OK)

        // A voter who has not voted, a candidate and the host all see the same status.
        for (viewer in listOf(r.g4, r.g1, r.host)) {
            val st = sheriffState(viewer.token, gameId)
            assertThat(st["votedPlayerIds"] as List<*>).containsExactlyInAnyOrder(r.host.userId, r.g3.userId)
            assertThat(st["voterIds"] as List<*>).containsExactlyInAnyOrder(r.host.userId, r.g3.userId, r.g4.userId, r.g5.userId)
        }
        // The host changes the vote to the other candidate: another player's page cannot tell.
        val before = sheriffState(r.g4.token, gameId)
        assertThat(action(r.host.token, gameId, "SHERIFF_VOTE", r.g2.userId).statusCode).isEqualTo(HttpStatus.OK)
        assertThat(sheriffState(r.g4.token, gameId)).isEqualTo(before)
    }
}
