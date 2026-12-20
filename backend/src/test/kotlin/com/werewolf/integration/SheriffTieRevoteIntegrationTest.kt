package com.werewolf.integration

import tools.jackson.module.kotlin.jacksonObjectMapper
import com.werewolf.game.timer.SpeechTimerExpired
import com.werewolf.integration.TestConstants.CREATE_ROOM_URL
import com.werewolf.integration.TestConstants.FIELD_CONFIG
import com.werewolf.integration.TestConstants.FIELD_ROOM_CODE
import com.werewolf.integration.TestConstants.FIELD_ROOM_ID
import com.werewolf.integration.TestConstants.FIELD_TOKEN
import com.werewolf.integration.TestConstants.FIELD_TOTAL_PLAYERS
import com.werewolf.integration.TestConstants.JOIN_ROOM_URL
import com.werewolf.integration.TestConstants.LOGIN_URL
import com.werewolf.model.*
import com.werewolf.repository.*
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.resttestclient.TestRestTemplate
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.context.ActiveProfiles

/**
 * A tied sheriff election gets a second round, as the exile vote does: the tied candidates
 * speak again in seat order, the same voters vote again for them only, and only a second
 * tie goes to the host. Every other event in round 2 does what it does in round 1.
 */
@AutoConfigureTestRestTemplate
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class SheriffTieRevoteIntegrationTest {

    @Autowired lateinit var restTemplate: TestRestTemplate
    @Autowired lateinit var gameRepository: GameRepository
    @Autowired lateinit var gamePlayerRepository: GamePlayerRepository
    @Autowired lateinit var sheriffElectionRepository: SheriffElectionRepository
    @Autowired lateinit var sheriffCandidateRepository: SheriffCandidateRepository
    @Autowired lateinit var nightPhaseRepository: NightPhaseRepository
    @Autowired lateinit var voteRepository: VoteRepository
    @Autowired lateinit var gameEventRepository: GameEventRepository
    @Autowired lateinit var events: ApplicationEventPublisher
    private val mapper = jacksonObjectMapper()

    private data class P(val token: String, val userId: String, val seat: Int)

    /** host (seat 0) + 5 guests; [cands] are three good guests in seat order, [voters] the other three (host first). */
    private inner class Table(val gameId: Int, val host: P, val cands: List<P>, val voters: List<P>, val wolf: P)

    private fun login(nickname: String): Pair<String, String> {
        val body = restTemplate.postForEntity(LOGIN_URL, mapOf("nickname" to nickname), Map::class.java).body!!
        return body[FIELD_TOKEN] as String to (body["user"] as Map<*, *>)["userId"] as String
    }

    private fun headers(token: String) = HttpHeaders().also {
        it.setBearerAuth(token)
        it.contentType = MediaType.APPLICATION_JSON
    }

    private fun act(p: P, gameId: Int, type: String, target: String? = null, payload: Map<String, Any?>? = null) =
        restTemplate.postForEntity(
            "/api/game/action",
            HttpEntity(mapOf("gameId" to gameId, "actionType" to type, "targetUserId" to target, "payload" to payload), headers(p.token)),
            Map::class.java,
        )

    private fun ok(p: P, gameId: Int, type: String, target: String? = null, payload: Map<String, Any?>? = null) =
        assertThat(act(p, gameId, type, target, payload).statusCode).describedAs("$type by ${p.seat}").isEqualTo(HttpStatus.OK)

    private fun refused(p: P, gameId: Int, type: String, target: String? = null) =
        assertThat(act(p, gameId, type, target).statusCode).describedAs("$type by ${p.seat}").isNotEqualTo(HttpStatus.OK)

    @Suppress("UNCHECKED_CAST")
    private fun state(p: P, gameId: Int): Map<String, Any?> = restTemplate.exchange(
        "/api/game/$gameId/state", HttpMethod.GET, HttpEntity<Any>(headers(p.token)), Map::class.java,
    ).body!! as Map<String, Any?>

    private fun election(gameId: Int) = sheriffElectionRepository.findByGameId(gameId).orElseThrow()
    private fun sheriffVotes(gameId: Int) = voteRepository.findByGameIdAndVoteContextAndDayNumber(gameId, VoteContext.SHERIFF_ELECTION, 1)
    private fun game(gameId: Int) = gameRepository.findById(gameId).orElseThrow()

    /** Six players in a HOST_DRAW room, the sheriff election open in SIGNUP; three good guests run, the rest pass. */
    private fun setup(prefix: String): Table {
        val people = (0..5).map { login("$prefix$it") }
        val roomBody = restTemplate.postForEntity(
            CREATE_ROOM_URL,
            HttpEntity(
                mapOf(FIELD_CONFIG to mapOf("perksAllowed" to false, FIELD_TOTAL_PLAYERS to 6,
                    "roles" to listOf("WEREWOLF", "SEER", "WITCH", "VILLAGER", "VILLAGER"),
                    "hasSheriff" to true, "sheriffSpeechOrder" to "HOST_DRAW")),
                headers(people[0].first),
            ),
            Map::class.java,
        ).body!!
        val roomId = (roomBody[FIELD_ROOM_ID] as String).toInt()
        val roomCode = roomBody[FIELD_ROOM_CODE] as String
        restTemplate.postForEntity("/api/room/seat", HttpEntity(mapOf("seatIndex" to 0, "roomId" to roomId), headers(people[0].first)), Map::class.java)
        people.drop(1).forEachIndexed { i, (token, _) ->
            restTemplate.postForEntity(JOIN_ROOM_URL, HttpEntity(mapOf("roomCode" to roomCode), headers(token)), Map::class.java)
            restTemplate.postForEntity("/api/room/seat", HttpEntity(mapOf("seatIndex" to i + 1, "roomId" to roomId), headers(token)), Map::class.java)
            restTemplate.postForEntity("/api/room/ready", HttpEntity(mapOf("ready" to true, "roomId" to roomId), headers(token)), Map::class.java)
        }
        assertThat(restTemplate.postForEntity("/api/game/start", HttpEntity(mapOf("roomId" to roomId), headers(people[0].first)), Map::class.java).statusCode)
            .isEqualTo(HttpStatus.OK)
        val g = gameRepository.findAll().first { it.roomId == roomId }
        val gameId = g.gameId!!
        val players = gamePlayerRepository.findByGameId(gameId)
        val ps = people.map { (token, userId) -> P(token, userId, players.first { it.userId == userId }.seatIndex) }
        ps.forEach { ok(it, gameId, "CONFIRM_ROLE") }

        g.phase = GamePhase.SHERIFF_ELECTION
        g.subPhase = null
        g.dayNumber = 1
        gameRepository.save(g)
        nightPhaseRepository.save(NightPhase(gameId = gameId, dayNumber = 1).also { it.subPhase = NightSubPhase.COMPLETE })
        sheriffElectionRepository.save(SheriffElection(gameId = gameId))

        val wolfId = players.first { it.role == PlayerRole.WEREWOLF }.userId
        val host = ps[0]
        val cands = ps.drop(1).filter { it.userId != wolfId }.take(3).sortedBy { it.seat }
        val voters = listOf(host) + ps.drop(1).filter { it !in cands }
        cands.forEach { ok(it, gameId, "SHERIFF_CAMPAIGN") }
        voters.forEach { ok(it, gameId, "SHERIFF_PASS") }
        return Table(gameId, host, cands, voters, ps.first { it.userId == wolfId })
    }

    /** Round-1 speeches: the host draws the first candidate clockwise and force-ends each speech. */
    private fun Table.finishRound1Speeches() {
        ok(host, gameId, "SHERIFF_SET_SPEECH_ORDER", cands[0].userId, mapOf("direction" to "CLOCKWISE"))
        repeat(3) { endSpeech() }
        assertThat(election(gameId).subPhase).isEqualTo(ElectionSubPhase.VOTING)
    }

    private fun Table.endSpeech() {
        ok(host, gameId, "SPEECH_START", payload = mapOf("durationSeconds" to 75))
        ok(host, gameId, "SPEECH_END")
    }

    /** Round 1: voters[0] → cands[0], voters[1] → cands[1], voters[2] abstains → cands[0] and cands[1] tie. */
    private fun Table.tieTwo() {
        finishRound1Speeches()
        ok(voters[0], gameId, "SHERIFF_VOTE", cands[0].userId)
        ok(voters[1], gameId, "SHERIFF_VOTE", cands[1].userId)
        ok(voters[2], gameId, "SHERIFF_ABSTAIN")
        ok(host, gameId, "SHERIFF_REVEAL_RESULT")
    }

    /** Round 1: one vote each → all three candidates tie. */
    private fun Table.tieThree() {
        finishRound1Speeches()
        cands.forEachIndexed { i, c -> ok(voters[i], gameId, "SHERIFF_VOTE", c.userId) }
        ok(host, gameId, "SHERIFF_REVEAL_RESULT")
    }

    private fun Table.speaker(): String? = state(host, gameId).let { (it["sheriffElection"] as Map<*, *>)["currentSpeakerId"] as String? }

    // ── Rules 1, 2, 3 ─────────────────────────────────────────────────────────

    @Test
    fun `a first tie clears the votes and the tied candidates speak again in seat order`() {
        val t = setup("TR1")
        t.tieTwo()

        val e = election(t.gameId)
        assertThat(e.subPhase).isEqualTo(ElectionSubPhase.SPEECH)
        assertThat(e.electedSheriffUserId).isNull()
        assertThat(game(t.gameId).sheriffUserId).isNull()
        assertThat(sheriffVotes(t.gameId)).isEmpty()
        assertThat(t.speaker()).isEqualTo(t.cands[0].userId)
        val speech = state(t.host, t.gameId)["speech"] as Map<*, *>
        assertThat((speech["order"] as List<*>).map { (it as Map<*, *>)["userId"] })
            .containsExactly(t.cands[0].userId, t.cands[1].userId)
    }

    @Test
    fun `the last tie speech ending opens the re-vote by itself`() {
        val t = setup("TR2")
        t.tieTwo()
        t.endSpeech()
        assertThat(t.speaker()).isEqualTo(t.cands[1].userId)

        // The last speech runs out instead of being force-ended; a stale run of the clock is dropped.
        ok(t.host, t.gameId, "SPEECH_START", payload = mapOf("durationSeconds" to 75))
        val run = game(t.gameId).timerStartedAt ?: error("the clock is not running")
        events.publishEvent(SpeechTimerExpired(t.gameId, run - 1))
        assertThat(election(t.gameId).subPhase).isEqualTo(ElectionSubPhase.SPEECH)
        events.publishEvent(SpeechTimerExpired(t.gameId, run))
        assertThat(election(t.gameId).subPhase).isEqualTo(ElectionSubPhase.VOTING)
        events.publishEvent(SpeechTimerExpired(t.gameId, run)) // a second expiry changes nothing
        assertThat(election(t.gameId).subPhase).isEqualTo(ElectionSubPhase.VOTING)
        assertThat(game(t.gameId).timerRunning).isFalse()
    }

    @Test
    fun `in the re-vote the same voters vote, only for a tied candidate`() {
        val t = setup("TR3")
        t.tieTwo()
        repeat(2) { t.endSpeech() }

        refused(t.voters[0], t.gameId, "SHERIFF_VOTE", t.cands[2].userId) // out of the tie
        refused(t.cands[0], t.gameId, "SHERIFF_VOTE", t.cands[1].userId) // tied candidate
        refused(t.cands[2], t.gameId, "SHERIFF_VOTE", t.cands[0].userId) // candidate outside the tie
        refused(t.cands[2], t.gameId, "SHERIFF_ABSTAIN")
        ok(t.voters[0], t.gameId, "SHERIFF_VOTE", t.cands[1].userId)
        ok(t.voters[2], t.gameId, "SHERIFF_ABSTAIN")

        val view = state(t.voters[1], t.gameId)["sheriffElection"] as Map<*, *>
        assertThat(view["pkCandidates"] as List<*>).containsExactly(t.cands[0].userId, t.cands[1].userId)
        assertThat(view["canVote"]).isEqualTo(true)
        assertThat(view["voteProgress"]).isEqualTo(mapOf("voted" to 5, "total" to 6))
        assertThat(view["allVoted"]).isEqualTo(false)
        assertThat((state(t.cands[2], t.gameId)["sheriffElection"] as Map<*, *>)["canVote"]).isEqualTo(false)
    }

    @Test
    fun `one leader in the re-vote is elected`() {
        val t = setup("TR4")
        t.tieTwo()
        repeat(2) { t.endSpeech() }
        ok(t.voters[0], t.gameId, "SHERIFF_VOTE", t.cands[1].userId)
        ok(t.voters[1], t.gameId, "SHERIFF_VOTE", t.cands[1].userId)
        ok(t.voters[2], t.gameId, "SHERIFF_VOTE", t.cands[0].userId)
        ok(t.host, t.gameId, "SHERIFF_REVEAL_RESULT")

        assertThat(election(t.gameId).subPhase).isEqualTo(ElectionSubPhase.RESULT)
        assertThat(game(t.gameId).sheriffUserId).isEqualTo(t.cands[1].userId)
        // The result screen lists the re-vote only: the candidate outside the tie is not in it.
        val result = (state(t.host, t.gameId)["sheriffElection"] as Map<*, *>)["result"] as Map<*, *>
        assertThat((result["tally"] as List<*>).map { (it as Map<*, *>)["candidateId"] })
            .containsExactlyInAnyOrder(t.cands[0].userId, t.cands[1].userId)
    }

    @Test
    fun `a second tie goes to the host, who may appoint only a candidate tied in the re-vote`() {
        val t = setup("TR5")
        t.tieThree()
        repeat(3) { t.endSpeech() }
        ok(t.voters[0], t.gameId, "SHERIFF_VOTE", t.cands[0].userId)
        ok(t.voters[1], t.gameId, "SHERIFF_VOTE", t.cands[1].userId)
        ok(t.voters[2], t.gameId, "SHERIFF_ABSTAIN")
        ok(t.host, t.gameId, "SHERIFF_REVEAL_RESULT")

        assertThat(election(t.gameId).subPhase).isEqualTo(ElectionSubPhase.TIED)
        refused(t.host, t.gameId, "SHERIFF_APPOINT", t.cands[2].userId) // in the re-vote, but not tied in it
        ok(t.host, t.gameId, "SHERIFF_APPOINT", t.cands[1].userId)
        assertThat(game(t.gameId).sheriffUserId).isEqualTo(t.cands[1].userId)
    }

    @Test
    fun `a re-vote with no votes goes to the host, who may appoint only a candidate of that re-vote`() {
        val t = setup("TR6")
        t.tieTwo()
        repeat(2) { t.endSpeech() }
        t.voters.forEach { ok(it, t.gameId, "SHERIFF_ABSTAIN") }
        ok(t.host, t.gameId, "SHERIFF_REVEAL_RESULT")

        assertThat(election(t.gameId).subPhase).isEqualTo(ElectionSubPhase.TIED)
        val result = (state(t.host, t.gameId)["sheriffElection"] as Map<*, *>)["result"] as Map<*, *>
        assertThat((result["tally"] as List<*>).map { (it as Map<*, *>)["candidateId"] })
            .containsExactlyInAnyOrder(t.cands[0].userId, t.cands[1].userId)
        refused(t.host, t.gameId, "SHERIFF_APPOINT", t.cands[2].userId) // was out of the tie
        ok(t.host, t.gameId, "SHERIFF_APPOINT", t.cands[0].userId)
        assertThat(game(t.gameId).sheriffUserId).isEqualTo(t.cands[0].userId)
    }

    // ── Rule 4 ────────────────────────────────────────────────────────────────

    @Test
    fun `a first round with no votes opens the re-vote at once for every running candidate`() {
        val t = setup("TR7")
        t.finishRound1Speeches()
        t.voters.forEach { ok(it, t.gameId, "SHERIFF_ABSTAIN") }
        ok(t.host, t.gameId, "SHERIFF_REVEAL_RESULT")

        assertThat(election(t.gameId).subPhase).isEqualTo(ElectionSubPhase.VOTING)
        assertThat(sheriffVotes(t.gameId)).isEmpty()
        val view = state(t.voters[0], t.gameId)["sheriffElection"] as Map<*, *>
        assertThat(view["pkCandidates"] as List<*>).containsExactlyElementsOf(t.cands.map { it.userId })
        assertThat(view["abstained"]).isEqualTo(false)

        // Nobody votes again: now the host appoints.
        t.voters.forEach { ok(it, t.gameId, "SHERIFF_ABSTAIN") }
        ok(t.host, t.gameId, "SHERIFF_REVEAL_RESULT")
        assertThat(election(t.gameId).subPhase).isEqualTo(ElectionSubPhase.TIED)
        ok(t.host, t.gameId, "SHERIFF_APPOINT", t.cands[2].userId)
    }

    // ── Rule 5 ────────────────────────────────────────────────────────────────

    @Test
    fun `a tied candidate who withdraws during the tie speeches leaves the other elected at once`() {
        val t = setup("TR8")
        t.tieTwo()
        ok(t.cands[1], t.gameId, "SHERIFF_QUIT_CAMPAIGN") // not speaking; cands[2] still RUNNING but out of the tie

        assertThat(election(t.gameId).subPhase).isEqualTo(ElectionSubPhase.RESULT)
        assertThat(game(t.gameId).sheriffUserId).isEqualTo(t.cands[0].userId)
        assertThat(game(t.gameId).timerRunning).isFalse()
    }

    @Test
    fun `with three tied, one withdrawing leaves the speeches going`() {
        val t = setup("TR9")
        t.tieThree()
        ok(t.cands[2], t.gameId, "SHERIFF_QUIT_CAMPAIGN")

        assertThat(election(t.gameId).subPhase).isEqualTo(ElectionSubPhase.SPEECH)
        assertThat(t.speaker()).isEqualTo(t.cands[0].userId)
        repeat(2) { t.endSpeech() }
        assertThat(election(t.gameId).subPhase).isEqualTo(ElectionSubPhase.VOTING)
        // A speech-quitter loses the vote, as in round 1.
        refused(t.cands[2], t.gameId, "SHERIFF_ABSTAIN")
    }

    @Test
    fun `a candidate outside the tie cannot withdraw in round 2`() {
        val t = setup("TR10")
        t.tieTwo()
        refused(t.cands[2], t.gameId, "SHERIFF_QUIT_CAMPAIGN")
        assertThat(sheriffCandidateRepository.findByElectionId(election(t.gameId).id!!).first { it.userId == t.cands[2].userId }.status)
            .isEqualTo(CandidateStatus.RUNNING)
    }

    // ── Round-2 events keep their round-1 behaviour ──────────────────────────

    @Test
    fun `the current tie speaker quitting passes the turn on, as in round 1`() {
        val t = setup("TR11")
        t.tieThree()
        ok(t.host, t.gameId, "SPEECH_START", payload = mapOf("durationSeconds" to 75))
        ok(t.cands[0], t.gameId, "SHERIFF_QUIT_CAMPAIGN")

        assertThat(t.speaker()).isEqualTo(t.cands[1].userId)
        assertThat(game(t.gameId).timerRunning).isFalse()
    }

    @Test
    fun `the host declaring out the speaking tied candidate passes the turn, as in round 1`() {
        val t = setup("TR12")
        t.tieThree()
        ok(t.host, t.gameId, "SPEECH_START", payload = mapOf("durationSeconds" to 75))
        ok(t.host, t.gameId, "HOST_DECLARE_OUT", t.cands[0].userId)

        assertThat(election(t.gameId).subPhase).isEqualTo(ElectionSubPhase.SPEECH)
        assertThat(t.speaker()).isEqualTo(t.cands[1].userId)
        assertThat(game(t.gameId).timerRunning).isFalse()
    }

    @Test
    fun `the host declaring out a voter in the re-vote drops their vote, as in round 1`() {
        val t = setup("TR13")
        t.tieTwo()
        repeat(2) { t.endSpeech() }
        ok(t.voters[1], t.gameId, "SHERIFF_VOTE", t.cands[1].userId)
        ok(t.host, t.gameId, "HOST_DECLARE_OUT", t.voters[1].userId.takeIf { t.voters[1] != t.wolf } ?: t.voters[2].userId)

        val dropped = if (t.voters[1] != t.wolf) t.voters[1] else t.voters[2]
        assertThat(sheriffVotes(t.gameId).map { it.voterUserId }).doesNotContain(dropped.userId)
        assertThat(election(t.gameId).subPhase).isEqualTo(ElectionSubPhase.VOTING)
    }

    @Test
    fun `the host declaring out a tied candidate in the re-vote leaves the vote going, as in round 1`() {
        val t = setup("TR18")
        t.tieTwo()
        repeat(2) { t.endSpeech() }
        ok(t.voters[0], t.gameId, "SHERIFF_VOTE", t.cands[0].userId)
        ok(t.host, t.gameId, "HOST_DECLARE_OUT", t.cands[0].userId)

        // One tied candidate left: no election at once, the re-vote goes on (owner 2026-12-20).
        assertThat(election(t.gameId).subPhase).isEqualTo(ElectionSubPhase.VOTING)
        ok(t.voters[1], t.gameId, "SHERIFF_ABSTAIN")
        ok(t.voters[2], t.gameId, "SHERIFF_ABSTAIN")
        ok(t.host, t.gameId, "SHERIFF_REVEAL_RESULT")

        // The only vote was for the declared-out candidate → no votes → the host appoints the one left.
        assertThat(election(t.gameId).subPhase).isEqualTo(ElectionSubPhase.TIED)
        refused(t.host, t.gameId, "SHERIFF_APPOINT", t.cands[0].userId)
        refused(t.host, t.gameId, "SHERIFF_APPOINT", t.cands[2].userId)
        ok(t.host, t.gameId, "SHERIFF_APPOINT", t.cands[1].userId)
        assertThat(game(t.gameId).sheriffUserId).isEqualTo(t.cands[1].userId)
    }

    @Test
    fun `a wolf self-destructing in round 2 ends the election as in round 1`() {
        val t = setup("TR14")
        t.tieTwo()
        ok(t.wolf, t.gameId, "WOLF_SELF_DESTRUCT")

        assertThat(game(t.gameId).phase).isEqualTo(GamePhase.DAY_DISCUSSION)
        assertThat(game(t.gameId).sheriffUserId).isNull()
    }

    @Test
    fun `a vote sent during the tie speeches is refused`() {
        val t = setup("TR15")
        t.tieTwo()
        refused(t.voters[0], t.gameId, "SHERIFF_VOTE", t.cands[0].userId)
        assertThat(sheriffVotes(t.gameId)).isEmpty()
    }

    @Test
    fun `a reload in round 2 gets the tied candidates, the speaker and who can vote from the state`() {
        val t = setup("TR16")
        t.tieTwo()

        val view = state(t.voters[0], t.gameId)["sheriffElection"] as Map<*, *>
        assertThat(view["subPhase"]).isEqualTo("SPEECH")
        assertThat(view["pkCandidates"] as List<*>).containsExactly(t.cands[0].userId, t.cands[1].userId)
        assertThat(view["currentSpeakerId"]).isEqualTo(t.cands[0].userId)
        assertThat(view["myVote"]).isNull()
        // speakingOrder still holds round 1: it is what marks a speech-quitter.
        assertThat((view["speakingOrder"] as List<*>)).hasSize(3)
        assertThat((state(t.cands[0], t.gameId)["sheriffElection"] as Map<*, *>)["canVote"]).isEqualTo(false)
    }

    // ── Rule 7 ────────────────────────────────────────────────────────────────

    @Test
    fun `the action log has round 1 with no winner, then round 2`() {
        val t = setup("TR17")
        t.tieTwo()
        repeat(2) { t.endSpeech() }
        ok(t.voters[0], t.gameId, "SHERIFF_VOTE", t.cands[1].userId)
        t.voters.drop(1).forEach { ok(it, t.gameId, "SHERIFF_ABSTAIN") }
        ok(t.host, t.gameId, "SHERIFF_REVEAL_RESULT")

        val logged = gameEventRepository.findByGameIdOrderByCreatedAtAscIdAsc(t.gameId)
            .filter { it.eventType == "SHERIFF_RESULT" }.map { mapper.readValue(it.message, Map::class.java) }
        assertThat(logged).hasSize(2)
        assertThat(logged[0]["winnerUserId"]).isNull()
        assertThat((logged[0]["tally"] as List<*>).map { (it as Map<*, *>)["userId"] })
            .containsExactlyInAnyOrder(t.cands[0].userId, t.cands[1].userId)
        assertThat(logged[0]["abstainCount"]).isEqualTo(1)
        // Round 1's rows are gone; its entry keeps every ballot for 投票倾向.
        assertThat(logged[0]["revote"]).isEqualTo(true)
        assertThat((logged[0]["ballots"] as List<*>).map { (it as Map<*, *>)["voterUserId"] })
            .containsExactlyInAnyOrderElementsOf(t.voters.map { it.userId })
        assertThat(logged[1]["winnerUserId"]).isEqualTo(t.cands[1].userId)
        assertThat(logged[1].keys).doesNotContain("revote")
    }
}
