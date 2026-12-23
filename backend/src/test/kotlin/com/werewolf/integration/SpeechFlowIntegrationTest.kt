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
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.resttestclient.TestRestTemplate
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment
import org.springframework.http.*
import org.springframework.test.context.ActiveProfiles

/**
 * The speech rules end to end, through the real action endpoint: the day order, the
 * countdown commands and who may send them, the vote gate, a speaker going out, and the
 * PK speeches between a tied vote and the re-vote. SpeechServiceTest covers each rule
 * alone; this proves they hold together with the dispatcher, the lock and the database.
 */
@AutoConfigureTestRestTemplate
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class SpeechFlowIntegrationTest {

    @Autowired lateinit var restTemplate: TestRestTemplate
    @Autowired lateinit var gameRepository: GameRepository
    @Autowired lateinit var gamePlayerRepository: GamePlayerRepository
    @Autowired lateinit var jdbcTemplate: org.springframework.jdbc.core.JdbcTemplate
    @Autowired lateinit var events: org.springframework.context.ApplicationEventPublisher
    @Autowired lateinit var walletService: com.werewolf.service.WalletService
    @Autowired lateinit var perkRepository: com.werewolf.repository.PerkRepository
    @Autowired lateinit var gameCanceller: com.werewolf.service.GameCanceller
    @Autowired lateinit var hostTimerService: com.werewolf.game.timer.HostTimerService
    @Autowired lateinit var roomRepository: com.werewolf.repository.RoomRepository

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
    ) = restTemplate.postForEntity(
        "/api/game/action",
        HttpEntity(
            mapOf("gameId" to gameId, "actionType" to actionType, "targetUserId" to targetUserId, "payload" to payload),
            headers(token),
        ),
        Map::class.java,
    )

    /** Room of 6 with sheriff enabled, started, all roles confirmed. Returns (gameId, players). */
    private fun startGame(prefix: String): Pair<Int, List<TestPlayer>> {
        val players = (0 until 6).map { login("$prefix$it") }
        val host = players[0]

        @Suppress("UNCHECKED_CAST")
        val roomBody = restTemplate.postForEntity(
            CREATE_ROOM_URL,
            HttpEntity(
                mapOf(
                    FIELD_CONFIG to mapOf("perksAllowed" to false, 
                        FIELD_TOTAL_PLAYERS to 6,
                        "roles" to listOf("WEREWOLF", "SEER", "WITCH", "VILLAGER", "VILLAGER"),
                        "hasSheriff" to true,
                    ),
                ),
                headers(host.token),
            ),
            Map::class.java,
        ).body!! as Map<String, Any?>
        val roomId = (roomBody[FIELD_ROOM_ID] as String).toInt()
        val roomCode = roomBody[FIELD_ROOM_CODE] as String

        players.forEachIndexed { idx, p ->
            if (idx > 0) {
                restTemplate.postForEntity(
                    JOIN_ROOM_URL, HttpEntity(mapOf("roomCode" to roomCode), headers(p.token)), Map::class.java,
                )
            }
            restTemplate.postForEntity(
                "/api/room/seat",
                HttpEntity(mapOf("seatIndex" to idx, "roomId" to roomId), headers(p.token)),
                Map::class.java,
            )
            if (idx > 0) {
                restTemplate.postForEntity(
                    "/api/room/ready",
                    HttpEntity(mapOf("ready" to true, "roomId" to roomId), headers(p.token)),
                    Map::class.java,
                )
            }
        }

        assertThat(
            restTemplate.postForEntity(
                "/api/game/start", HttpEntity(mapOf("roomId" to roomId), headers(host.token)), Map::class.java,
            ).statusCode
        ).isEqualTo(HttpStatus.OK)
        val gameId = gameRepository.findAll().first { it.roomId == roomId }.gameId!!
        players.forEach { assertThat(action(it.token, gameId, "CONFIRM_ROLE").statusCode).isEqualTo(HttpStatus.OK) }
        return gameId to players
    }

    private val ok = HttpStatus.OK
    private val rejected = HttpStatus.BAD_REQUEST

    @Suppress("UNCHECKED_CAST")
    private fun state(token: String, gameId: Int): Map<String, Any?> = restTemplate.exchange(
        "/api/game/$gameId/state", HttpMethod.GET, HttpEntity<Void>(headers(token)), Map::class.java,
    ).body!! as Map<String, Any?>

    @Suppress("UNCHECKED_CAST")
    private fun speech(token: String, gameId: Int) = state(token, gameId)["speech"] as Map<String, Any?>?

    @Suppress("UNCHECKED_CAST")
    private fun order(speech: Map<String, Any?>) = (speech["order"] as List<Map<String, Any?>>)

    private fun start(token: String, gameId: Int, seconds: Int = 75) =
        action(token, gameId, "SPEECH_START", payload = mapOf("durationSeconds" to seconds)).statusCode

    /** [first] speaks first under the option; [side] = LEFT (seat numbers going down) or RIGHT (going up). */
    private fun setOrder(token: String, gameId: Int, first: TestPlayer, side: String) =
        action(token, gameId, "DAY_SET_SPEECH_ORDER", first.userId, mapOf("side" to side)).statusCode

    /** Parks the game on day 2 after the reveal, nobody dead, [sheriff] holding the badge (or nobody). */
    private fun dayTwo(gameId: Int, sheriff: TestPlayer?) {
        val game = gameRepository.findById(gameId).orElseThrow()
        game.phase = GamePhase.DAY_DISCUSSION
        game.subPhase = DaySubPhase.RESULT_REVEALED.name
        game.dayNumber = 2
        game.sheriffUserId = sheriff?.userId
        gameRepository.save(game)
        sheriff?.let { s ->
            gamePlayerRepository.findByGameIdAndUserId(gameId, s.userId).ifPresent { it.sheriff = true; gamePlayerRepository.save(it) }
        }
    }

    /** The host starts and force-ends every speech that is left. */
    private fun hostEndsEverySpeech(host: TestPlayer, gameId: Int) {
        repeat(8) {
            if (speech(host.token, gameId)?.get("status") != "WAITING") return
            assertThat(start(host.token, gameId)).isEqualTo(ok)
            assertThat(action(host.token, gameId, "SPEECH_END").statusCode).isEqualTo(ok)
        }
    }

    @Test
    fun `day - the sheriff sets the order, speeches run one by one, then the host may start the vote`() {
        val (gameId, players) = startGame("SPD")
        val host = players[0]
        val seatOf = players.withIndex().associate { it.value.userId to it.index }
        // `out` is declared out while speaking. It must be a villager so the game goes on. Roles are
        // dealt at random, so seat 1 swaps roles with a villager instead of hoping one sits there.
        val out = players[2]
        val outRole = gamePlayerRepository.findByGameIdAndUserId(gameId, out.userId).orElseThrow().role
        if (outRole != PlayerRole.VILLAGER) {
            val villager = gamePlayerRepository.findByGameId(gameId).first { it.role == PlayerRole.VILLAGER }
            val setRole = "UPDATE game_players SET role = ? WHERE game_id = ? AND user_id = ?"
            jdbcTemplate.update(setRole, outRole.name, gameId, villager.userId)
            jdbcTemplate.update(setRole, PlayerRole.VILLAGER.name, gameId, out.userId)
        }
        val next = players[(seatOf[out.userId] ?: error("no seat")) + 1]
        // The sheriff sits just before `out`: with nobody dead last night, 警右 starts at `out`.
        val sheriff = players[1]
        val bystander = players[4]
        dayTwo(gameId, sheriff)

        // Nothing can happen before the order is set.
        assertThat(action(host.token, gameId, "DAY_ADVANCE").statusCode).isEqualTo(rejected)
        assertThat(start(host.token, gameId)).isEqualTo(rejected)
        assertThat(speech(host.token, gameId)).containsEntry("status", "CHOOSING").containsEntry("chooserUserId", sheriff.userId)

        // A sheriff and no death last night: 警左 and 警右 are on offer, to everyone, and nothing else.
        @Suppress("UNCHECKED_CAST")
        val choice = (speech(bystander.token, gameId) ?: error("no speech state"))["orderChoice"] as Map<String, Any?>
        assertThat(choice).containsEntry("kind", "SHERIFF").containsEntry("lastNightDead", emptyList<String>())
        @Suppress("UNCHECKED_CAST")
        assertThat((choice["options"] as List<Map<String, Any?>>).map { it["side"] to it["firstUserId"] })
            .containsExactly("LEFT" to host.userId, "RIGHT" to out.userId)

        // Only the sheriff (or the host) sets it; the sheriff cannot go first; no free pick; it is final.
        assertThat(setOrder(bystander.token, gameId, out, "RIGHT")).isEqualTo(rejected)
        assertThat(setOrder(sheriff.token, gameId, sheriff, "RIGHT")).isEqualTo(rejected)
        assertThat(setOrder(sheriff.token, gameId, next, "RIGHT")).isEqualTo(rejected)
        assertThat(setOrder(sheriff.token, gameId, out, "RIGHT")).isEqualTo(ok)
        assertThat(setOrder(host.token, gameId, host, "LEFT")).isEqualTo(rejected)

        var s = speech(bystander.token, gameId) ?: error("no speech state")
        assertThat(s).containsEntry("stage", "DAY").containsEntry("status", "WAITING").containsEntry("currentSpeakerId", out.userId)
        assertThat(order(s)).hasSize(6)
        assertThat(order(s).map { it["userId"] }.take(2)).containsExactly(out.userId, next.userId)
        assertThat(order(s).last()["userId"]).isEqualTo(sheriff.userId) // the sheriff speaks last

        // The speaker starts; of two starts the first wins.
        assertThat(start(bystander.token, gameId)).isEqualTo(rejected)
        assertThat(start(out.token, gameId, 75)).isEqualTo(ok)
        assertThat(start(host.token, gameId, 180)).isEqualTo(rejected)
        @Suppress("UNCHECKED_CAST")
        val timer = state(host.token, gameId)["timer"] as Map<String, Any?>
        assertThat(timer).containsEntry("running", true).containsEntry("durationMs", 75_000)

        // The speaker goes out mid-speech: the clock is cleared and the turn passes on.
        assertThat(action(host.token, gameId, "HOST_DECLARE_OUT", out.userId).statusCode).isEqualTo(ok)
        s = speech(host.token, gameId) ?: error("no speech state")
        assertThat(s).containsEntry("status", "WAITING").containsEntry("currentSpeakerId", next.userId)
        assertThat(order(s).first()["out"]).isEqualTo(true)
        @Suppress("UNCHECKED_CAST")
        assertThat(state(host.token, gameId)["timer"] as Map<String, Any?>).containsEntry("running", false).containsEntry("paused", false)

        // Pause and resume: the speaker or the host, two separate commands; only the host ends.
        assertThat(start(next.token, gameId)).isEqualTo(ok)
        assertThat(action(bystander.token, gameId, "SPEECH_PAUSE").statusCode).isEqualTo(rejected)
        assertThat(action(next.token, gameId, "SPEECH_PAUSE").statusCode).isEqualTo(ok)
        assertThat(action(host.token, gameId, "SPEECH_PAUSE").statusCode).isEqualTo(rejected) // already paused: no toggle
        assertThat(speech(host.token, gameId)).containsEntry("status", "PAUSED")
        assertThat(action(next.token, gameId, "SPEECH_END").statusCode).isEqualTo(rejected)
        assertThat(action(host.token, gameId, "SPEECH_RESUME").statusCode).isEqualTo(ok)
        assertThat(speech(host.token, gameId)).containsEntry("status", "RUNNING")
        assertThat(action(host.token, gameId, "SPEECH_END").statusCode).isEqualTo(ok)
        assertThat(speech(host.token, gameId)).containsEntry("status", "WAITING").containsEntry("currentIdx", 2)

        // The vote stays shut until the last speech is over.
        assertThat(action(host.token, gameId, "DAY_ADVANCE").statusCode).isEqualTo(rejected)
        hostEndsEverySpeech(host, gameId)
        assertThat(speech(host.token, gameId)).containsEntry("status", "DONE")
        assertThat(action(host.token, gameId, "DAY_ADVANCE").statusCode).isEqualTo(ok)
        assertThat(gameRepository.findById(gameId).orElseThrow().phase).isEqualTo(GamePhase.DAY_VOTING)
    }

    @Test
    fun `tie - the tied players speak in seat order, nobody votes meanwhile, then the re-vote opens by itself`() {
        val (gameId, players) = startGame("SPK")
        val host = players[0]
        dayTwo(gameId, sheriff = null)

        // No sheriff and no death: the host picks who speaks first. Left from seat 1 wraps round: 1, 0, 5, 4, 3, 2.
        assertThat(setOrder(players[1].token, gameId, players[2], "LEFT")).isEqualTo(rejected)
        assertThat(setOrder(host.token, gameId, players[1], "LEFT")).isEqualTo(ok)
        assertThat(order(speech(host.token, gameId) ?: error("no speech state")).map { it["userId"] })
            .containsExactly(*listOf(1, 0, 5, 4, 3, 2).map { players[it].userId }.toTypedArray())
        hostEndsEverySpeech(host, gameId)
        assertThat(action(host.token, gameId, "DAY_ADVANCE").statusCode).isEqualTo(ok)

        // 2 votes for seat 3, 2 votes for seat 5, the rest abstain: a tie.
        for ((voter, target) in listOf(1 to 3, 2 to 3, 3 to 5, 4 to 5)) {
            assertThat(action(players[voter].token, gameId, "SUBMIT_VOTE", players[target].userId).statusCode).isEqualTo(ok)
        }
        assertThat(action(host.token, gameId, "SUBMIT_VOTE").statusCode).isEqualTo(ok)
        assertThat(action(players[5].token, gameId, "SUBMIT_VOTE").statusCode).isEqualTo(ok)
        assertThat(action(host.token, gameId, "VOTING_REVEAL_TALLY").statusCode).isEqualTo(ok)

        assertThat(gameRepository.findById(gameId).orElseThrow().subPhase).isEqualTo(VotingSubPhase.PK_SPEECH.name)
        val s = speech(players[1].token, gameId) ?: error("no speech state")
        assertThat(s).containsEntry("stage", "PK").containsEntry("status", "WAITING").containsEntry("currentSpeakerId", players[3].userId)
        assertThat(order(s).map { it["userId"] }).containsExactly(players[3].userId, players[5].userId)

        // The tied players are listed from the start of the PK speeches, and they do not vote.
        @Suppress("UNCHECKED_CAST")
        val voting = state(players[3].token, gameId)["votingPhase"] as Map<String, Any?>
        assertThat(voting["pkCandidates"] as List<*>).containsExactlyInAnyOrder(players[3].userId, players[5].userId)
        assertThat(voting).containsEntry("canVote", false)
        // The others wait too: no vote is open until the re-vote.
        @Suppress("UNCHECKED_CAST")
        val bystander = state(players[1].token, gameId)["votingPhase"] as Map<String, Any?>
        assertThat(bystander).containsEntry("canVote", false)

        // No vote and no tally while they speak.
        assertThat(action(players[1].token, gameId, "SUBMIT_VOTE", players[3].userId).statusCode).isEqualTo(rejected)
        assertThat(action(host.token, gameId, "VOTING_REVEAL_TALLY").statusCode).isEqualTo(rejected)

        assertThat(start(players[5].token, gameId)).isEqualTo(rejected) // not their turn yet
        assertThat(start(players[3].token, gameId)).isEqualTo(ok)
        assertThat(action(host.token, gameId, "SPEECH_END").statusCode).isEqualTo(ok)
        assertThat(gameRepository.findById(gameId).orElseThrow().subPhase).isEqualTo(VotingSubPhase.PK_SPEECH.name)
        assertThat(start(host.token, gameId)).isEqualTo(ok)
        assertThat(action(host.token, gameId, "SPEECH_END").statusCode).isEqualTo(ok)

        // The last tied player has spoken: the re-vote is open, the card is gone.
        assertThat(gameRepository.findById(gameId).orElseThrow().subPhase).isEqualTo(VotingSubPhase.RE_VOTING.name)
        assertThat(speech(host.token, gameId)).isNull()
        assertThat(action(players[1].token, gameId, "SUBMIT_VOTE", players[3].userId).statusCode).isEqualTo(ok)
    }

    @Test
    fun `tie - one tied player is declared out - no re-vote, nobody is voted out, the night starts`() {
        val (gameId, players) = startGame("SPO")
        val host = players[0]
        dayTwo(gameId, sheriff = null)
        assertThat(setOrder(host.token, gameId, players[1], "RIGHT")).isEqualTo(ok)
        hostEndsEverySpeech(host, gameId)
        assertThat(action(host.token, gameId, "DAY_ADVANCE").statusCode).isEqualTo(ok)
        // Seats 3 and 5 tie. They must be villagers so that one going out does not end the game.
        val tied = gamePlayerRepository.findByGameId(gameId).filter { it.role == PlayerRole.VILLAGER }
            .map { row -> players.first { it.userId == row.userId } }
        assertThat(tied).hasSize(2)
        val voters = players.filter { it !in tied }
        voters.forEachIndexed { i, v ->
            assertThat(action(v.token, gameId, "SUBMIT_VOTE", tied[i % 2].userId).statusCode).isEqualTo(ok)
        }
        tied.forEach { assertThat(action(it.token, gameId, "SUBMIT_VOTE").statusCode).isEqualTo(ok) }
        assertThat(action(host.token, gameId, "VOTING_REVEAL_TALLY").statusCode).isEqualTo(ok)
        assertThat(gameRepository.findById(gameId).orElseThrow().subPhase).isEqualTo(VotingSubPhase.PK_SPEECH.name)
        assertThat(start(host.token, gameId)).isEqualTo(ok) // a countdown is running when it happens

        val out = tied.first { it != host }
        assertThat(action(host.token, gameId, "HOST_DECLARE_OUT", out.userId).statusCode).isEqualTo(ok)

        val game = gameRepository.findById(gameId).orElseThrow()
        assertThat(game.phase).isEqualTo(GamePhase.NIGHT)
        assertThat(game.timerRunning).isFalse()
        assertThat(game.speechOrder).isNull()
        val other = tied.first { it != out }
        assertThat(gamePlayerRepository.findByGameIdAndUserId(gameId, other.userId).orElseThrow().alive).isTrue()
    }

    /** The run the game's clock is on now; an expiry event names its run by this value. */
    private fun liveRun(gameId: Int): Long =
        gameRepository.findById(gameId).orElseThrow().timerStartedAt ?: error("the clock is not running")

    private fun expire(gameId: Int, run: Long) =
        events.publishEvent(com.werewolf.game.timer.SpeechTimerExpired(gameId, run))

    @Test
    fun `time-up - only the live run passes the turn - a paused, ended or old run changes nothing`() {
        val (gameId, players) = startGame("SPX")
        val host = players[0]
        dayTwo(gameId, sheriff = null)
        assertThat(setOrder(host.token, gameId, players[1], "RIGHT")).isEqualTo(ok)
        fun idx() = gameRepository.findById(gameId).orElseThrow().speechIdx

        // An expiry that names another run is dropped.
        assertThat(start(host.token, gameId)).isEqualTo(ok)
        val firstRun = liveRun(gameId)
        expire(gameId, firstRun - 1)
        assertThat(idx()).isEqualTo(0)
        assertThat(speech(host.token, gameId)).containsEntry("status", "RUNNING")

        // Paused before the expiry lands: dropped, the speech stays paused.
        assertThat(action(host.token, gameId, "SPEECH_PAUSE").statusCode).isEqualTo(ok)
        expire(gameId, firstRun)
        assertThat(idx()).isEqualTo(0)
        assertThat(speech(host.token, gameId)).containsEntry("status", "PAUSED")

        // The live run expires: the turn passes on, the clock is cleared, once.
        assertThat(action(host.token, gameId, "SPEECH_RESUME").statusCode).isEqualTo(ok)
        val secondRun = liveRun(gameId)
        expire(gameId, secondRun)
        assertThat(idx()).isEqualTo(1)
        assertThat(speech(host.token, gameId)).containsEntry("status", "WAITING").containsEntry("currentSpeakerId", players[2].userId)
        expire(gameId, secondRun) // the same expiry again
        assertThat(idx()).isEqualTo(1)

        // Force-ended first: the expiry of that run does not move the next speaker on.
        assertThat(start(host.token, gameId)).isEqualTo(ok)
        val thirdRun = liveRun(gameId)
        assertThat(action(host.token, gameId, "SPEECH_END").statusCode).isEqualTo(ok)
        expire(gameId, thirdRun)
        assertThat(idx()).isEqualTo(2)
    }

    // ── The VIP length: 3 minutes only for a speaker who bought 本局VIP (VOTE_INSIGHT) ──

    /** The DB is shared: seed the perk when absent and read its price. */
    private fun vipPrice(): Int = (perkRepository.findById("VOTE_INSIGHT").orElse(null)
        ?: perkRepository.save(Perk("VOTE_INSIGHT", "本局VIP", "test", 150))).priceCredits

    private fun buyVip(p: TestPlayer, gameId: Int, price: Int): HttpStatusCode {
        walletService.credit(p.userId, price, CreditTxType.GAME_REWARD, note = "test-seed")
        return restTemplate.postForEntity("/api/game/$gameId/vote-insight/unlock", HttpEntity<Void>(headers(p.token)), Map::class.java).statusCode
    }

    /** Day 2, no sheriff, the host set the order: players[1] speaks first. */
    private fun vipDay(prefix: String): Pair<Int, List<TestPlayer>> {
        val (gameId, players) = startGame(prefix)
        // Perks on, switched after the start so nobody has to choose a card before 準備.
        val room = roomRepository.findById(gameRepository.findById(gameId).orElseThrow().roomId).orElseThrow()
        room.config = (room.config ?: GameConfig()).copy(perksAllowed = true)
        roomRepository.save(room)
        dayTwo(gameId, sheriff = null)
        assertThat(setOrder(players[0].token, gameId, players[1], "RIGHT")).isEqualTo(ok)
        return gameId to players
    }

    @Test
    fun `vip - a 3-minute speech only for a speaker who bought 本局VIP, and the state says so`() {
        val price = vipPrice()
        val (gameId, players) = vipDay("SPV")
        val (host, speaker, other) = Triple(players[0], players[1], players[2])

        // Not a VIP: 1:15 only; the speaker sees 3:00 locked with the price, the host sees no lock.
        assertThat(state(speaker.token, gameId)).containsEntry("timerPresetsSeconds", listOf(75))
            .containsEntry("timerVipLock", mapOf("seconds" to listOf(180), "price" to price))
        assertThat(state(host.token, gameId)).containsEntry("timerPresetsSeconds", listOf(75)).containsEntry("timerVipLock", null)
        assertThat(start(speaker.token, gameId, 180)).isEqualTo(rejected)
        assertThat(start(host.token, gameId, 180)).isEqualTo(rejected)

        // Bought between two reads: the next read offers 3:00 to the speaker and the host only.
        assertThat(buyVip(speaker, gameId, price)).isEqualTo(ok)
        assertThat(state(speaker.token, gameId)).containsEntry("timerPresetsSeconds", listOf(75, 180)).containsEntry("timerVipLock", null)
        assertThat(state(host.token, gameId)).containsEntry("timerPresetsSeconds", listOf(75, 180))
        assertThat(state(other.token, gameId)).containsEntry("timerPresetsSeconds", listOf(75)).containsEntry("timerVipLock", null)

        assertThat(start(speaker.token, gameId, 180)).isEqualTo(ok)
        @Suppress("UNCHECKED_CAST")
        assertThat(state(host.token, gameId)["timer"] as Map<String, Any?>).containsEntry("running", true).containsEntry("durationMs", 180_000)
        hostTimerService.cancel(gameId)
    }

    @Test
    fun `vip - the host and the speaker start different lengths at once - one wins`() {
        val price = vipPrice()
        val (gameId, players) = vipDay("SPW")
        val (host, speaker) = players[0] to players[1]
        assertThat(buyVip(speaker, gameId, price)).isEqualTo(ok)

        val gate = java.util.concurrent.CountDownLatch(1)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
        val a = pool.submit<HttpStatusCode> { gate.await(); start(speaker.token, gameId, 180) }
        val b = pool.submit<HttpStatusCode> { gate.await(); start(host.token, gameId, 75) }
        gate.countDown()
        val (speakerResult, hostResult) = a.get() to b.get()
        pool.shutdown()

        assertThat(listOf(speakerResult, hostResult).count { it == ok }).isEqualTo(1)
        @Suppress("UNCHECKED_CAST")
        val timer = state(host.token, gameId)["timer"] as Map<String, Any?>
        assertThat(timer).containsEntry("running", true)
            .containsEntry("durationMs", if (speakerResult == ok) 180_000 else 75_000)
        hostTimerService.cancel(gameId)
    }

    @Test
    fun `vip - a cancelled game refunds the VIP who had a 3-minute speech`() {
        val price = vipPrice()
        val (gameId, players) = vipDay("SPX")
        val speaker = players[1]
        val before = walletService.balance(speaker.userId)
        assertThat(buyVip(speaker, gameId, price)).isEqualTo(ok)
        assertThat(start(speaker.token, gameId, 180)).isEqualTo(ok)
        assertThat(walletService.balance(speaker.userId)).isEqualTo(before)

        hostTimerService.cancel(gameId)
        assertThat(gameCanceller.cancel(gameId, "test")).isTrue()

        assertThat(walletService.balance(speaker.userId)).isEqualTo(before + price)
    }
}
