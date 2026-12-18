package com.werewolf.integration

import com.werewolf.integration.TestConstants.CREATE_ROOM_URL
import com.werewolf.integration.TestConstants.FIELD_CONFIG
import com.werewolf.integration.TestConstants.FIELD_ROOM_CODE
import com.werewolf.integration.TestConstants.FIELD_ROOM_ID
import com.werewolf.integration.TestConstants.FIELD_TOKEN
import com.werewolf.integration.TestConstants.FIELD_TOTAL_PLAYERS
import com.werewolf.integration.TestConstants.JOIN_ROOM_URL
import com.werewolf.integration.TestConstants.LOGIN_URL
import com.werewolf.model.CreditTxType
import com.werewolf.model.GamePhase
import com.werewolf.model.GamePlayer
import com.werewolf.model.NightSubPhase
import com.werewolf.model.Perk
import com.werewolf.model.PerkActivationStatus
import com.werewolf.model.PlayerRole
import com.werewolf.model.RolePickChoice
import com.werewolf.model.WinnerSide
import com.werewolf.repository.CreditTransactionRepository
import com.werewolf.repository.GamePlayerRepository
import com.werewolf.repository.GameRepository
import com.werewolf.repository.NightPhaseRepository
import com.werewolf.repository.PerkActivationRepository
import com.werewolf.repository.PerkRepository
import com.werewolf.service.GameReviewService
import com.werewolf.service.GameService
import com.werewolf.service.RewardSettlementService
import com.werewolf.service.StompPublisher
import com.werewolf.service.UserStatsService
import com.werewolf.service.WalletService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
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

/**
 * The 混血兒's game-over result, from a real start to a real end through POST /api/game/action,
 * with 点将卡 and 首夜免死 in play. The engine decides the winner; then every place that shows or
 * pays the 混血兒's result must agree: its game state, both reviews, the stored wolf_side, the
 * stats, the GAME_REWARD row and the wallet (card and perk charges, refunds).
 *
 * Board: 6 seats, 2 wolves, seer, witch, 混血兒, 1 villager, no sheriff. Guest 1 buys
 * 点将卡·混血兒, guest 2 点将卡·狼人, guest 3 点将卡·村民: each the only buyer, so each card
 * takes effect.
 *
 * Context config mirrors [MixedBloodNightIntegrationTest] (same annotations, same single
 * `@MockitoSpyBean StompPublisher`) so they share one cached Spring context (CI Postgres budget).
 */
@AutoConfigureTestRestTemplate
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Timeout(180)
class MixedBloodGameOverIntegrationTest {

    @Autowired lateinit var daySpeeches: com.werewolf.support.DaySpeeches
    @Autowired lateinit var restTemplate: TestRestTemplate
    @Autowired lateinit var gameRepository: GameRepository
    @Autowired lateinit var gamePlayerRepository: GamePlayerRepository
    @Autowired lateinit var nightPhaseRepository: NightPhaseRepository
    @Autowired lateinit var perkRepository: PerkRepository
    @Autowired lateinit var perkActivationRepository: PerkActivationRepository
    @Autowired lateinit var creditTransactionRepository: CreditTransactionRepository
    @Autowired lateinit var walletService: WalletService
    @Autowired lateinit var gameService: GameService
    @Autowired lateinit var gameReviewService: GameReviewService
    @Autowired lateinit var userStatsService: UserStatsService
    @Autowired lateinit var rewardSettlementService: RewardSettlementService

    @MockitoSpyBean lateinit var stompPublisher: StompPublisher

    companion object {
        private const val START_URL = "/api/game/start"
        private const val SEAT_URL = "/api/room/seat"
        private const val READY_URL = "/api/room/ready"
        private const val ACTION_URL = "/api/game/action"
        private const val ROLE_PICK_URL = "/api/room/role-pick"
        private const val PERK_BUY_URL = "/api/room/perk/buy"
        private const val PERK_CHOOSE_URL = "/api/room/perk/choose"
        private const val FUND = 200
        private const val IMMUNITY = "NIGHT1_IMMUNITY"
        private const val KNIFE_IMMUNITY = "NIGHT1_KNIFE_IMMUNITY"
        private val CARD_CODES = listOf("ROLE_PICK_MIXED_BLOOD", "ROLE_PICK_WOLF", "ROLE_PICK_VILLAGER")
    }

    private class Table(val hostId: String, val hostToken: String, val gameId: Int, val tokens: Map<String, String>) {
        lateinit var players: List<GamePlayer>
        lateinit var mixed: GamePlayer
        lateinit var wolfBuyer: GamePlayer
        lateinit var villager: GamePlayer
        fun token(p: GamePlayer) = tokens.getValue(p.userId)
        fun one(role: PlayerRole) = players.single { it.role == role }
        val wolves get() = players.filter { it.role == PlayerRole.WEREWOLF }
    }

    // ── Setup ─────────────────────────────────────────────────────────────────

    /** The test profile builds the schema without Flyway, so the perk catalog is seeded here (20, like the other tests). */
    private fun ensurePerks() {
        (CARD_CODES + IMMUNITY + KNIFE_IMMUNITY).forEach { code ->
            if (perkRepository.findById(code).isEmpty)
                perkRepository.save(Perk(perkCode = code, name = code, description = "test", priceCredits = 20))
        }
    }

    private fun price(code: String) = perkRepository.findById(code).orElseThrow().priceCredits

    private fun login(nickname: String): Pair<String, String> {
        val body = restTemplate.postForEntity(LOGIN_URL, mapOf("nickname" to nickname), Map::class.java).body!!
        return (body[FIELD_TOKEN] as String) to ((body["user"] as Map<*, *>)["userId"] as String)
    }

    private fun headers(token: String) = HttpHeaders().also {
        it.setBearerAuth(token)
        it.contentType = MediaType.APPLICATION_JSON
    }

    private fun post(url: String, token: String, body: Map<String, Any?>) =
        restTemplate.postForEntity(url, HttpEntity(body, headers(token)), Map::class.java)

    private fun ok(token: String, gameId: Int, actionType: String, target: String? = null, payload: Map<String, Any?>? = null) {
        val resp = post(
            ACTION_URL, token,
            buildMap {
                put("gameId", gameId)
                put("actionType", actionType)
                if (target != null) put("targetUserId", target)
                if (payload != null) put("payload", payload)
            },
        )
        assertThat(resp.statusCode).describedAs("$actionType accepted, body=${resp.body}").isEqualTo(HttpStatus.OK)
    }

    /**
     * A started 6-seat game with roles confirmed. [immunityFor] = which card buyer also activates
     * 首夜免死 (one per room): 0 = the 混血兒 buyer, 1 = the wolf buyer.
     */
    private fun setupGame(prefix: String, immunityFor: Int? = null, immunityCode: String = IMMUNITY): Table {
        ensurePerks()
        val (hostToken, hostId) = login("${prefix}H")
        val guests = (1..5).map { login("${prefix}G$it") }

        @Suppress("UNCHECKED_CAST")
        val room = post(
            CREATE_ROOM_URL, hostToken,
            mapOf(
                FIELD_CONFIG to mapOf(
                    "perksAllowed" to true,
                    FIELD_TOTAL_PLAYERS to 6,
                    "wolfCount" to 2,
                    "roles" to listOf("SEER", "WITCH", "MIXED_BLOOD"),
                    "hasSheriff" to false,
                ),
            ),
        ).body!! as Map<String, Any?>
        val roomId = (room[FIELD_ROOM_ID] as String).toInt()
        val roomCode = room[FIELD_ROOM_CODE] as String

        post(SEAT_URL, hostToken, mapOf("seatIndex" to 0, "roomId" to roomId))
        guests.forEachIndexed { idx, (t, _) ->
            post(JOIN_ROOM_URL, t, mapOf("roomCode" to roomCode))
            post(SEAT_URL, t, mapOf("seatIndex" to idx + 1, "roomId" to roomId))
        }
        // Cards are chosen before READY (the choice locks once ready).
        listOf(RolePickChoice.MIXED_BLOOD, RolePickChoice.WOLF, RolePickChoice.VILLAGER).forEachIndexed { i, choice ->
            val (t, id) = guests[i]
            walletService.credit(id, FUND, CreditTxType.GAME_REWARD, note = "test-seed")
            assertThat(post(ROLE_PICK_URL, t, mapOf("roomId" to roomId, "choice" to choice.name)).statusCode)
                .describedAs("$choice card bought").isEqualTo(HttpStatus.OK)
            if (i == immunityFor) {
                assertThat(post(PERK_BUY_URL, t, mapOf("roomId" to roomId, "perkCode" to immunityCode, "requestId" to "buy-$i")).statusCode)
                    .describedAs("首夜免死 bought").isEqualTo(HttpStatus.OK)
                assertThat(post(PERK_CHOOSE_URL, t, mapOf("roomId" to roomId, "perkCodes" to listOf(immunityCode))).statusCode)
                    .describedAs("首夜免死 chosen").isEqualTo(HttpStatus.OK)
            }
        }
        // With perks on, every player must choose a card (here: none); guests before READY.
        (listOf(hostToken to hostId) + guests.drop(3)).forEach { (t, _) ->
            assertThat(post(ROLE_PICK_URL, t, mapOf("roomId" to roomId, "choice" to RolePickChoice.NONE.name)).statusCode)
                .isEqualTo(HttpStatus.OK)
        }
        guests.forEach { (t, _) -> post(READY_URL, t, mapOf("ready" to true, "roomId" to roomId)) }

        assertThat(post(START_URL, hostToken, mapOf("roomId" to roomId)).statusCode).isEqualTo(HttpStatus.OK)
        val gameId = gameRepository.findAll().first { it.roomId == roomId }.gameId!!
        val tokens = buildMap { put(hostId, hostToken); guests.forEach { (t, id) -> put(id, t) } }
        tokens.values.forEach { ok(it, gameId, "CONFIRM_ROLE") }

        return Table(hostId, hostToken, gameId, tokens).also { g ->
            g.players = gamePlayerRepository.findByGameId(gameId)
            val byId = g.players.associateBy { it.userId }
            g.mixed = byId.getValue(guests[0].second)
            g.wolfBuyer = byId.getValue(guests[1].second)
            g.villager = byId.getValue(guests[2].second)
            // Each card had one buyer and a free seat, so each came true.
            assertThat(g.mixed.role).isEqualTo(PlayerRole.MIXED_BLOOD)
            assertThat(g.wolfBuyer.role).isEqualTo(PlayerRole.WEREWOLF)
            assertThat(g.villager.role).isEqualTo(PlayerRole.VILLAGER)
        }
    }

    // ── Driving ───────────────────────────────────────────────────────────────

    private fun waitFor(what: String, timeoutMs: Long = 30_000L, done: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (done()) return
            Thread.sleep(100)
        }
        error("$what did not happen within ${timeoutMs}ms")
    }

    private fun waitForSubPhase(g: Table, target: NightSubPhase) = waitFor("night 1 reaching $target") {
        nightPhaseRepository.findByGameIdAndDayNumber(g.gameId, 1).orElse(null)?.subPhase == target
    }

    private fun game(g: Table) = gameRepository.findById(g.gameId).orElseThrow()

    private fun alive(g: Table, p: GamePlayer) = gamePlayerRepository.findByGameIdAndUserId(g.gameId, p.userId).orElseThrow().alive

    /** Night 1, every turn; [mentor] null = the 混血兒 is already out and its turn walks by itself. */
    private fun night1(g: Table, mentor: GamePlayer?, kill: GamePlayer, poison: GamePlayer?, seerChecks: GamePlayer) {
        ok(g.hostToken, g.gameId, "START_NIGHT")
        if (mentor != null) {
            waitForSubPhase(g, NightSubPhase.MIXED_BLOOD_PICK)
            ok(g.token(g.mixed), g.gameId, "MIXED_BLOOD_PICK", mentor.userId)
        }
        waitForSubPhase(g, NightSubPhase.WEREWOLF_PICK)
        ok(g.token(g.wolfBuyer), g.gameId, "WOLF_KILL", kill.userId)
        waitForSubPhase(g, NightSubPhase.WITCH_ACT)
        ok(
            g.token(g.one(PlayerRole.WITCH)), g.gameId, "WITCH_ACT",
            payload = buildMap {
                put("useAntidote", false)
                if (poison != null) put("poisonTargetUserId", poison.userId)
            },
        )
        val seer = g.one(PlayerRole.SEER)
        waitForSubPhase(g, NightSubPhase.SEER_PICK)
        ok(g.token(seer), g.gameId, "SEER_CHECK", seerChecks.userId)
        waitForSubPhase(g, NightSubPhase.SEER_RESULT)
        ok(g.token(seer), g.gameId, "SEER_CONFIRM")
        waitFor("dawn of night 1") { game(g).phase in setOf(GamePhase.DAY_DISCUSSION, GamePhase.GAME_OVER) }
    }

    /** Day 1, after the reveal: open the vote, every other living player votes [target], reveal the tally. */
    private fun voteOut(g: Table, target: GamePlayer) {
        daySpeeches.finish(g.gameId)
        ok(g.hostToken, g.gameId, "DAY_ADVANCE")
        gamePlayerRepository.findByGameId(g.gameId).filter { it.alive && it.userId != target.userId }
            .forEach { ok(g.tokens.getValue(it.userId), g.gameId, "SUBMIT_VOTE", target.userId) }
        ok(g.hostToken, g.gameId, "VOTING_REVEAL_TALLY")
        waitFor("game over") { game(g).phase == GamePhase.GAME_OVER }
    }

    // ── Assertions ────────────────────────────────────────────────────────────

    private fun reward(g: Table, p: GamePlayer) =
        creditTransactionRepository.findByGameIdAndType(g.gameId, CreditTxType.GAME_REWARD).singleOrNull { it.userId == p.userId }?.amount ?: 0

    private fun perk(g: Table, p: GamePlayer, code: String) =
        perkActivationRepository.findByGameId(g.gameId).single { it.userId == p.userId && it.perkCode == code }.status

    /** Every place that shows or pays the 混血兒's result says the same thing. */
    private fun assertMixedBloodResult(g: Table, winner: WinnerSide, wolfSide: Boolean, won: Boolean, mentorRole: PlayerRole?, paid: Int) {
        assertThat(game(g).winner).describedAs("the engine's winner").isEqualTo(winner)

        @Suppress("UNCHECKED_CAST")
        val state = gameService.getGameState(g.gameId, g.mixed.userId)["mixedBlood"] as Map<String, Any?>
        assertThat(state["wolfSide"]).describedAs("state wolfSide").isEqualTo(wolfSide)
        assertThat(state["won"]).describedAs("state won (result page)").isEqualTo(won)
        assertThat(state["mentorRole"]).describedAs("state mentorRole").isEqualTo(mentorRole?.name)

        val review = gameReviewService.getReview(g.gameId, g.hostId).mixedBloodResult
        assertThat(review?.player?.userId).isEqualTo(g.mixed.userId)
        assertThat(review?.wolfSide).describedAs("game review wolfSide").isEqualTo(wolfSide)
        assertThat(review?.won).describedAs("game review won").isEqualTo(won)
        val mine = gameReviewService.getPlayerReview(g.gameId, g.mixed.userId).mixedBlood
        assertThat(mine?.wolfSide).describedAs("personal review wolfSide").isEqualTo(wolfSide)
        assertThat(mine?.won).describedAs("personal review won").isEqualTo(won)

        val row = gamePlayerRepository.findByGameIdAndUserId(g.gameId, g.mixed.userId).orElseThrow()
        assertThat(row.wolfSide).describedAs("stored wolf_side (stats)").isEqualTo(wolfSide)
        val stats = userStatsService.statsFor(g.mixed.userId)
        val camp = if (wolfSide) stats.wolf else stats.good
        assertThat(camp.wins to camp.losses).describedAs("stats on the followed camp").isEqualTo(if (won) 1 to 0 else 0 to 1)
        assertThat(stats.wins).isEqualTo(if (won) 1 else 0)

        assertThat(reward(g, g.mixed)).describedAs("GAME_REWARD").isEqualTo(paid)
    }

    /** A second settle (any game-over path may call it again) pays and refunds nothing more. */
    private fun assertSettleIsIdempotent(g: Table) {
        val before = g.players.associate { it.userId to walletService.balance(it.userId) }
        rewardSettlementService.settle(g.gameId, game(g).winner)
        assertThat(g.players.associate { it.userId to walletService.balance(it.userId) }).isEqualTo(before)
    }

    // ── Tests ─────────────────────────────────────────────────────────────────

    @Test
    fun `good wins - a 混血兒 that follows a villager survives the night-1 knife with 首夜免死 and is paid as good`() {
        val g = setupGame("MGA", immunityFor = 0)
        val (wolfA, wolfB) = g.wolves.sortedBy { it.userId == g.wolfBuyer.userId }

        // The pack knifes the 混血兒: 首夜免死 saves it. The witch poisons wolf A.
        night1(g, mentor = g.villager, kill = g.mixed, poison = wolfA, seerChecks = g.mixed)
        assertThat(game(g).phase).isEqualTo(GamePhase.DAY_DISCUSSION)
        // The night's deaths land when the host reveals them.
        ok(g.hostToken, g.gameId, "REVEAL_NIGHT_RESULT")
        assertThat(alive(g, g.mixed)).describedAs("首夜免死 blocked the knife").isTrue()
        assertThat(alive(g, wolfA)).describedAs("poisoned").isFalse()

        voteOut(g, wolfB)

        // 20 win + 3 for voting out a wolf — the same as the villager it followed.
        assertMixedBloodResult(g, WinnerSide.VILLAGER, wolfSide = false, won = true, mentorRole = PlayerRole.VILLAGER, paid = 23)
        assertThat(reward(g, g.villager)).isEqualTo(23)
        assertThat(perk(g, g.mixed, IMMUNITY)).describedAs("首夜免死 took effect").isEqualTo(PerkActivationStatus.CONSUMED)
        assertThat(perk(g, g.mixed, "ROLE_PICK_MIXED_BLOOD")).isEqualTo(PerkActivationStatus.CONSUMED)
        assertThat(perk(g, g.wolfBuyer, "ROLE_PICK_WOLF")).isEqualTo(PerkActivationStatus.CONSUMED)
        assertThat(perk(g, g.villager, "ROLE_PICK_VILLAGER")).isEqualTo(PerkActivationStatus.CONSUMED)
        assertThat(creditTransactionRepository.findByGameIdAndType(g.gameId, CreditTxType.REFUND)).isEmpty()
        assertThat(walletService.balance(g.mixed.userId))
            .isEqualTo(FUND - price("ROLE_PICK_MIXED_BLOOD") - price(IMMUNITY) + 23)
        assertThat(gameReviewService.getReview(g.gameId, g.hostId).rolePicks.filter { it.player.userId == g.mixed.userId })
            .singleElement().matches { it.choice == RolePickChoice.MIXED_BLOOD && it.tookEffect }
        assertSettleIsIdempotent(g)
    }

    @Test
    fun `wolves win - a 混血兒 that follows a wolf wins though it died, the seer saw it as good, unused 首夜免刀 comes back`() {
        val g = setupGame("MGB", immunityFor = 0, immunityCode = KNIFE_IMMUNITY)

        // The pack knifes the villager; the witch poisons the 混血兒 (poison is not a knife: the 首夜免刀 bought here does not help).
        night1(g, mentor = g.wolfBuyer, kill = g.villager, poison = g.mixed, seerChecks = g.mixed)
        assertThat(nightPhaseRepository.findByGameIdAndDayNumber(g.gameId, 1).orElseThrow().seerResultIsWerewolf)
            .describedAs("the seer reads a wolf-side 混血兒 as good").isFalse()
        // 屠民: the villager and the 混血兒 (counted as 民) are out → the wolves win at dawn.
        assertThat(alive(g, g.mixed)).isFalse()

        assertMixedBloodResult(g, WinnerSide.WEREWOLF, wolfSide = true, won = true, mentorRole = PlayerRole.WEREWOLF, paid = 20)
        assertThat(reward(g, g.wolfBuyer)).describedAs("paid like the wolf it followed").isEqualTo(20)
        assertThat(reward(g, g.villager)).describedAs("good side: participation").isEqualTo(5)
        assertThat(perk(g, g.mixed, KNIFE_IMMUNITY)).describedAs("never knifed").isEqualTo(PerkActivationStatus.RETURNED)
        assertThat(perk(g, g.mixed, "ROLE_PICK_MIXED_BLOOD")).isEqualTo(PerkActivationStatus.CONSUMED)
        // The card comes back as a card, not as coins.
        assertThat(walletService.balance(g.mixed.userId))
            .isEqualTo(FUND - price("ROLE_PICK_MIXED_BLOOD") - price(KNIFE_IMMUNITY) + 20)
        assertSettleIsIdempotent(g)
    }

    @Test
    fun `a 混血兒 declared out before night 1 never picks, counts as good and loses, and a wolf's 首夜免死 stays live and comes back unused`() {
        val g = setupGame("MGC", immunityFor = 1)
        // A wolf keeps its 首夜免死 (owner 2026-12-19).
        assertThat(perk(g, g.wolfBuyer, IMMUNITY)).isEqualTo(PerkActivationStatus.ACTIVE)
        // Guest 1 holds the 混血兒, so the host can declare it out.
        ok(g.hostToken, g.gameId, "HOST_DECLARE_OUT", g.mixed.userId)

        val wolf = g.wolves.first { it.userId != g.wolfBuyer.userId }
        night1(g, mentor = null, kill = g.villager, poison = null, seerChecks = wolf)
        assertThat(gamePlayerRepository.findByGameIdAndUserId(g.gameId, g.mixed.userId).orElseThrow().mentorUserId).isNull()

        // Villager knifed + 混血兒 out → 屠民; with no 榜樣 the 混血兒 is good, so it loses.
        assertMixedBloodResult(g, WinnerSide.WEREWOLF, wolfSide = false, won = false, mentorRole = null, paid = 5)
        // The card was dealt as bought, so it counts as used even though the seat never played.
        assertThat(perk(g, g.mixed, "ROLE_PICK_MIXED_BLOOD")).isEqualTo(PerkActivationStatus.CONSUMED)
        assertThat(walletService.balance(g.mixed.userId)).isEqualTo(FUND - price("ROLE_PICK_MIXED_BLOOD") + 5)
        assertThat(perk(g, g.wolfBuyer, IMMUNITY)).isEqualTo(PerkActivationStatus.RETURNED)
        assertThat(reward(g, g.wolfBuyer)).isEqualTo(20)
        assertThat(walletService.balance(g.wolfBuyer.userId)).isEqualTo(FUND - price("ROLE_PICK_WOLF") - price(IMMUNITY) + 20)
        assertSettleIsIdempotent(g)
    }
}
