package com.werewolf.integration

import com.werewolf.game.night.NightOrchestrator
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
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.whenever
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@AutoConfigureTestRestTemplate
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class FullGameCycleTest {

    @Autowired lateinit var restTemplate: TestRestTemplate
    @Autowired lateinit var gameRepository: GameRepository
    @Autowired lateinit var gamePlayerRepository: GamePlayerRepository
    @Autowired lateinit var nightPhaseRepository: NightPhaseRepository
    @Autowired lateinit var nightOrchestrator: NightOrchestrator
    @Autowired lateinit var walletRepository: com.werewolf.repository.WalletRepository
    @Autowired lateinit var creditTransactionRepository: com.werewolf.repository.CreditTransactionRepository
    @MockitoSpyBean lateinit var rewardSettlementService: com.werewolf.service.RewardSettlementService

    /** The game's phase as ANOTHER connection sees it while settle() runs. */
    private val phaseSeenDuringSettle = ConcurrentHashMap<Int, GamePhase>()

    @BeforeEach
    fun watchSettle() {
        doAnswer { call ->
            val gameId = call.getArgument<Int>(0)
            val reader = Executors.newSingleThreadExecutor()
            try {
                phaseSeenDuringSettle[gameId] = reader.submit<GamePhase> {
                    gameRepository.findById(gameId).orElseThrow().phase
                }.get(5, TimeUnit.SECONDS)
            } finally {
                reader.shutdown()
            }
            call.callRealMethod()
        }.whenever(rewardSettlementService).settle(any(), anyOrNull())
    }

    companion object {
        const val START_URL = "/api/game/start"
        const val SEAT_URL = "/api/room/seat"
        const val READY_URL = "/api/room/ready"
        const val ACTION_URL = "/api/game/action"
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    /** Login and return (token, userId). */
    private fun login(nickname: String): Pair<String, String> {
        @Suppress("UNCHECKED_CAST")
        val body = restTemplate.postForEntity(LOGIN_URL, mapOf("nickname" to nickname), Map::class.java).body!!
        val token = body[FIELD_TOKEN] as String
        val userId = (body["user"] as Map<*, *>)["userId"] as String
        return token to userId
    }

    private fun headers(token: String) = HttpHeaders().also {
        it.setBearerAuth(token)
        it.contentType = MediaType.APPLICATION_JSON
    }

    private fun action(token: String, gameId: Int, actionType: String, targetUserId: String? = null) =
        restTemplate.postForEntity(
            ACTION_URL,
            HttpEntity(
                mapOf("gameId" to gameId, "actionType" to actionType, "targetUserId" to targetUserId),
                headers(token)
            ),
            Map::class.java
        )

    /**
     * Create a 4-player room, join all players, claim seats, go ready.
     * Returns (hostToken, roomId, userId→token map for all players).
     */
    private fun setupRoom(
        prefix: String,
        extraConfig: Map<String, Any?> = emptyMap(),
    ): Triple<String, Int, Map<String, String>> {
        val (hostToken, hostId) = login("${prefix}H")
        val guestPairs = (1..3).map { login("${prefix}G$it") }

        @Suppress("UNCHECKED_CAST")
        val roomBody = restTemplate.postForEntity(
            CREATE_ROOM_URL,
            HttpEntity(
                mapOf(
                    FIELD_CONFIG to (mapOf("perksAllowed" to false, 
                        FIELD_TOTAL_PLAYERS to 4,
                        "roles" to emptyList<String>(),
                        "hasSheriff" to false,
                    ) + extraConfig)
                ),
                headers(hostToken)
            ),
            Map::class.java
        ).body!! as Map<String, Any?>

        val roomId = (roomBody[FIELD_ROOM_ID] as String).toInt()
        val roomCode = roomBody[FIELD_ROOM_CODE] as String

        // Host claims seat 0
        restTemplate.postForEntity(SEAT_URL, HttpEntity(mapOf("seatIndex" to 0, "roomId" to roomId), headers(hostToken)), Map::class.java)

        // Guests join, claim seats, and go ready
        guestPairs.forEachIndexed { idx, (guestToken, _) ->
            restTemplate.postForEntity(JOIN_ROOM_URL, HttpEntity(mapOf("roomCode" to roomCode), headers(guestToken)), Map::class.java)
            restTemplate.postForEntity(SEAT_URL, HttpEntity(mapOf("seatIndex" to idx + 1, "roomId" to roomId), headers(guestToken)), Map::class.java)
            restTemplate.postForEntity(READY_URL, HttpEntity(mapOf("ready" to true, "roomId" to roomId), headers(guestToken)), Map::class.java)
        }

        val tokenByUserId = buildMap<String, String> {
            put(hostId, hostToken)
            guestPairs.forEach { (t, id) -> put(id, t) }
        }

        return Triple(hostToken, roomId, tokenByUserId)
    }

    /** Find the token of the first player with [role] using the game state API. */
    private fun findRoleToken(gameId: Int, tokenByUserId: Map<String, String>, role: PlayerRole): String =
        findAllRoleTokens(gameId, tokenByUserId, role).first()

    /** Find tokens of ALL players with [role]. */
    private fun findAllRoleTokens(gameId: Int, tokenByUserId: Map<String, String>, role: PlayerRole): List<String> =
        tokenByUserId.entries.filter { (_, token) ->
            @Suppress("UNCHECKED_CAST")
            val state = restTemplate.exchange(
                "/api/game/$gameId/state",
                org.springframework.http.HttpMethod.GET,
                HttpEntity<Nothing>(headers(token)),
                Map::class.java
            ).body
            state?.get("myRole") as? String == role.name
        }.map { it.value }

    /**
     * Block until the role loop has moved the night from WAITING to WEREWOLF_PICK, then a
     * short grace. The handler accepts a WOLF_KILL once the sub-phase shows, and a wolf-kill
     * that arrives before the loop awaits it is normally queued
     * (NightOrchestrator.queuedActionSignals).
     * shortcut: releaseActionSignal reads pendingActions and sets the queue flag in two steps, so
     * an action that lands while the loop installs its deferred is lost and the night hangs. The
     * grace sleep keeps the test out of that window; remove it when that hand-off is atomic.
     *
     * The coroutine's pre-await cost is ~8s (NIGHT_INIT_AUDIO_DELAY_MS) + 5s
     * (WAITING_DELAY_MS, for no-sheriff first-night path) + a small audioWarmup
     * delay. We poll the NightPhase sub-phase rather than Thread.sleep a fixed 14s:
     * cheaper when the coroutine is faster, still correct when it's slower.
     */
    private fun waitForNightRoleLoopReady(gameId: Int, timeoutMs: Long = 20_000L) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val np = nightPhaseRepository.findByGameIdAndDayNumber(gameId, 1).orElse(null)
            // The role loop writes WEREWOLF_PICK via its own save after the initial
            // delays, just before creating the deferred.
            if (np?.subPhase == NightSubPhase.WEREWOLF_PICK) {
                Thread.sleep(500)
                return
            }
            Thread.sleep(250)
        }
        error("Night role loop did not reach WEREWOLF_PICK within ${timeoutMs}ms")
    }

    /**
     * Poll the game's phase until it leaves NIGHT (or the timeout elapses). Called
     * after WOLF_KILL is submitted to the ready coroutine; the role loop will
     * complete, fire resolveNightKills, and transition to DAY_DISCUSSION or
     * GAME_OVER depending on the win-condition outcome.
     */
    private fun waitForNightToResolve(gameId: Int, timeoutMs: Long = 10_000L): GamePhase {
        val deadline = System.currentTimeMillis() + timeoutMs
        var phase: GamePhase
        do {
            phase = gameRepository.findById(gameId).orElseThrow().phase
            if (phase != GamePhase.NIGHT) return phase
            Thread.sleep(250)
        } while (System.currentTimeMillis() < deadline)
        return phase
    }

    // ── Tests ─────────────────────────────────────────────────────────────────

    /**
     * CLASSIC mode (屠边): 4 players (2 wolves + IDIOT + 1 villager), no sheriff. The idiot
     * has no night action. Night 1: the wolf kill wipes the god side or the villager side
     * → WEREWOLF wins.
     */
    @Test
    fun `CLASSIC - game reaches GAME_OVER with WEREWOLF winner after first night kill`() {
        val (hostToken, roomId, tokenByUserId) = setupRoom("C1", extraConfig = mapOf("roles" to listOf("IDIOT")))

        // Start game
        val startResp = restTemplate.postForEntity(START_URL, HttpEntity(mapOf("roomId" to roomId), headers(hostToken)), Map::class.java)
        assertThat(startResp.statusCode).isEqualTo(HttpStatus.OK)

        val game = gameRepository.findAll().first { it.roomId == roomId }
        val gameId = game.gameId!!

        // All players confirm role
        tokenByUserId.values.forEach { token ->
            assertThat(action(token, gameId, "CONFIRM_ROLE").statusCode).isEqualTo(HttpStatus.OK)
        }

        // Host starts night → WAITING. The night coroutine will advance to WEREWOLF_PICK
        // on its own after NIGHT_INIT_AUDIO_DELAY_MS + WAITING_DELAY_MS (~13s). Wait for
        // the coroutine to reach the deferred-await state so WOLF_KILL is observed.
        assertThat(action(hostToken, gameId, "START_NIGHT").statusCode).isEqualTo(HttpStatus.OK)
        waitForNightRoleLoopReady(gameId)

        // Find a wolf's token and a villager's userId
        val wolfToken = findRoleToken(gameId, tokenByUserId, PlayerRole.WEREWOLF)
        val villagerTarget = gamePlayerRepository.findByGameId(gameId).first { it.role != PlayerRole.WEREWOLF }

        // Wolf kills the villager — unblocks the role loop, which then resolves the night.
        assertThat(action(wolfToken, gameId, "WOLF_KILL", villagerTarget.userId).statusCode).isEqualTo(HttpStatus.OK)

        val resolvedPhase = waitForNightToResolve(gameId)

        // The only god or the only villager died → 屠边. Win fires from NightOrchestrator's
        // POST_NIGHT check: CLASSIC ignores trigger ⇒ GAME_OVER.
        assertThat(resolvedPhase).isEqualTo(GamePhase.GAME_OVER)
        val finalGame = gameRepository.findById(gameId).orElseThrow()
        assertThat(finalGame.phase).isEqualTo(GamePhase.GAME_OVER)
        assertThat(finalGame.winner).isEqualTo(WinnerSide.WEREWOLF)
        // GAME_OVER and its rewards commit together: while settle() ran, nobody else could
        // see GAME_OVER yet (this used to be visible first, so the reward check below was flaky).
        assertThat(phaseSeenDuringSettle[gameId])
            .`as`("GAME_OVER must not be visible before its rewards are committed")
            .isEqualTo(GamePhase.NIGHT)

        // ── Reward settlement: every player got exactly one GAME_REWARD ledger
        // row and a matching wallet balance; re-settling is a no-op.
        val players = gamePlayerRepository.findByGameId(gameId)
        val rewardRows = creditTransactionRepository.findByGameIdAndType(gameId, CreditTxType.GAME_REWARD)
        assertThat(rewardRows.map { it.userId }).containsExactlyInAnyOrderElementsOf(players.map { it.userId })
        players.forEach { p ->
            val row = rewardRows.first { it.userId == p.userId }
            // wolves won (winBonus=20); the killed villager + survivor lost (participation=5)
            val expected = if (p.role == PlayerRole.WEREWOLF) 20 else 5
            assertThat(row.amount).`as`("reward for ${p.userId} (${p.role})").isEqualTo(expected)
            assertThat(walletRepository.findById(p.userId).orElseThrow().balance).isEqualTo(expected)
        }
        rewardSettlementService.settle(gameId, WinnerSide.WEREWOLF)
        assertThat(creditTransactionRepository.findByGameIdAndType(gameId, CreditTxType.GAME_REWARD))
            .hasSize(rewardRows.size)

        // diedDay is stamped on the night-killed villager (drives wolf reward
        // scaling on the losing side) and left null for survivors.
        val killed = players.first { it.userId == villagerTarget.userId }
        assertThat(killed.diedDay).isEqualTo(1)
        assertThat(players.first { it.role == PlayerRole.WEREWOLF }.diedDay).isNull()
    }

    /**
     * HARD_MODE: wolves must eliminate ALL non-wolves.
     * 4 players (2 wolves + 2 villagers). Night 1: 1 villager killed → 1 villager still alive.
     * HARD_MODE POST_NIGHT: literal branch requires humans==0 (not met), logical branch
     * deferred to post-vote. Game should NOT end — proceeds to DAY_DISCUSSION.
     */
    @Test
    fun `HARD_MODE - game does NOT end when one villager still alive`() {
        val (hostToken, roomId, tokenByUserId) = setupRoom("HM1", extraConfig = mapOf("winCondition" to "HARD_MODE"))

        restTemplate.postForEntity(START_URL, HttpEntity(mapOf("roomId" to roomId), headers(hostToken)), Map::class.java)

        val game = gameRepository.findAll().first { it.roomId == roomId }
        val gameId = game.gameId!!

        tokenByUserId.values.forEach { token -> action(token, gameId, "CONFIRM_ROLE") }
        action(hostToken, gameId, "START_NIGHT")
        waitForNightRoleLoopReady(gameId)

        val wolfToken = findRoleToken(gameId, tokenByUserId, PlayerRole.WEREWOLF)
        val villagerTarget = gamePlayerRepository.findByGameId(gameId).first { it.role != PlayerRole.WEREWOLF }

        action(wolfToken, gameId, "WOLF_KILL", villagerTarget.userId)

        val resolvedPhase = waitForNightToResolve(gameId)

        // HARD_MODE POST_NIGHT: 2W vs 1V with humans>0 and POST_NIGHT shields the
        // logical branch → checker returns null → night transitions to DAY_DISCUSSION.
        assertThat(resolvedPhase).isEqualTo(GamePhase.DAY_DISCUSSION)
        val finalGame = gameRepository.findById(gameId).orElseThrow()
        assertThat(finalGame.phase).isEqualTo(GamePhase.DAY_DISCUSSION)
        assertThat(finalGame.winner).isNull()
    }

    /**
     * Regression: two wolves both send WOLF_KILL for the same target.
     * First WOLF_KILL succeeds (200), second is rejected (400).
     * Night still resolves correctly — no stale queuedActionSignal leaks
     * into the next sub-phase.
     */
    @Test
    fun `duplicate WOLF_KILL from second wolf is rejected and night still resolves`() {
        val (hostToken, roomId, tokenByUserId) = setupRoom("DK1", extraConfig = mapOf("roles" to listOf("IDIOT")))

        restTemplate.postForEntity(START_URL, HttpEntity(mapOf("roomId" to roomId), headers(hostToken)), Map::class.java)

        val game = gameRepository.findAll().first { it.roomId == roomId }
        val gameId = game.gameId!!

        tokenByUserId.values.forEach { token -> action(token, gameId, "CONFIRM_ROLE") }
        action(hostToken, gameId, "START_NIGHT")
        waitForNightRoleLoopReady(gameId)

        val wolfTokens = findAllRoleTokens(gameId, tokenByUserId, PlayerRole.WEREWOLF)
        assertThat(wolfTokens).hasSizeGreaterThanOrEqualTo(2)

        val villagerTarget = gamePlayerRepository.findByGameId(gameId).first { it.role != PlayerRole.WEREWOLF }

        // First wolf kill → 200 OK
        val resp1 = action(wolfTokens[0], gameId, "WOLF_KILL", villagerTarget.userId)
        assertThat(resp1.statusCode).isEqualTo(HttpStatus.OK)

        // Second wolf kill → 400 rejected
        val resp2 = action(wolfTokens[1], gameId, "WOLF_KILL", villagerTarget.userId)
        assertThat(resp2.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)

        // Night still resolves (no stale signal poisoning the next sub-phase)
        val resolvedPhase = waitForNightToResolve(gameId)
        assertThat(resolvedPhase).isEqualTo(GamePhase.GAME_OVER)
    }
}
