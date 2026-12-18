package com.werewolf.integration.controller

import com.werewolf.integration.TestConstants.CREATE_ROOM_URL
import com.werewolf.integration.TestConstants.FIELD_CONFIG
import com.werewolf.integration.TestConstants.FIELD_NICKNAME
import com.werewolf.integration.TestConstants.FIELD_ROLES
import com.werewolf.integration.TestConstants.FIELD_ROOM_CODE
import com.werewolf.integration.TestConstants.FIELD_ROOM_ID
import com.werewolf.integration.TestConstants.FIELD_TOKEN
import com.werewolf.integration.TestConstants.FIELD_TOTAL_PLAYERS
import com.werewolf.integration.TestConstants.FIELD_USER
import com.werewolf.integration.TestConstants.FIELD_USER_ID
import com.werewolf.integration.TestConstants.JOIN_ROOM_URL
import com.werewolf.integration.TestConstants.LOGIN_URL
import com.werewolf.model.Perk
import com.werewolf.model.PerkActivationStatus
import com.werewolf.model.PlayerRole
import com.werewolf.repository.PerkActivationRepository
import com.werewolf.repository.PerkRepository
import com.werewolf.service.PERK_NIGHT1_IMMUNITY
import com.werewolf.service.PERK_NIGHT1_KNIFE_IMMUNITY
import com.werewolf.service.WalletService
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
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.context.ActiveProfiles

/**
 * PerkController endpoint contract: catalog read, buy / choose / inventory,
 * and the exception→HTTP-400 mapping with a stable code the client translates
 * (insufficient credits, card not owned, perks disabled).
 */
@AutoConfigureTestRestTemplate
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class PerkControllerTest {

    @Autowired lateinit var restTemplate: TestRestTemplate
    @Autowired lateinit var walletService: WalletService
    @Autowired lateinit var perkRepository: PerkRepository
    @Autowired lateinit var perkActivationRepository: PerkActivationRepository
    @Autowired lateinit var jdbcTemplate: org.springframework.jdbc.core.JdbcTemplate

    companion object {
        const val PERKS_URL = "/api/perks"
        const val BUY_URL = "/api/room/perk/buy"
        const val CHOOSE_URL = "/api/room/perk/choose"
        const val INVENTORY_URL = "/api/perks/inventory"
        val DEFAULT_ROLES = listOf(PlayerRole.SEER, PlayerRole.WITCH, PlayerRole.HUNTER)
    }

    /** Flyway is disabled on H2 — seed the perk the migration would insert. */
    @BeforeEach
    fun seedPerk() {
        if (perkRepository.findById(PERK_NIGHT1_IMMUNITY).isEmpty) {
            perkRepository.save(
                Perk(
                    perkCode = PERK_NIGHT1_IMMUNITY,
                    name = "First Night Immunity",
                    description = "If wolves target you on night 1 and you are not a wolf, the kill fails.",
                    priceCredits = 30,
                ),
            )
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun login(nickname: String): Pair<String, String> {
        val body = restTemplate.postForEntity(LOGIN_URL, mapOf(FIELD_NICKNAME to nickname), Map::class.java).body!!
        return (body[FIELD_TOKEN] as String) to ((body[FIELD_USER] as Map<*, *>)[FIELD_USER_ID] as String)
    }

    private fun headers(token: String) = HttpHeaders().also {
        it.setBearerAuth(token)
        it.contentType = MediaType.APPLICATION_JSON
    }

    @Suppress("UNCHECKED_CAST")
    private fun createRoom(hostToken: String, perksAllowed: Boolean = true): Pair<Int, String> {
        val config = mapOf(
            FIELD_TOTAL_PLAYERS to 6,
            FIELD_ROLES to DEFAULT_ROLES,
            "perksAllowed" to perksAllowed,
        )
        val room = restTemplate.postForEntity(
            CREATE_ROOM_URL, HttpEntity(mapOf(FIELD_CONFIG to config), headers(hostToken)), Map::class.java,
        ).body!! as Map<String, Any?>
        return (room[FIELD_ROOM_ID] as String).toInt() to (room[FIELD_ROOM_CODE] as String)
    }

    private fun join(token: String, roomCode: String) {
        restTemplate.postForEntity(
            JOIN_ROOM_URL, HttpEntity(mapOf("roomCode" to roomCode), headers(token)), Map::class.java,
        )
    }

    private fun buy(token: String, roomId: Int, perkCode: String = PERK_NIGHT1_IMMUNITY, requestId: String = "req-${java.util.UUID.randomUUID()}") =
        restTemplate.postForEntity(
            BUY_URL,
            HttpEntity(
                mapOf("roomId" to roomId, "perkCode" to perkCode, "requestId" to requestId),
                headers(token),
            ),
            Map::class.java,
        )

    private fun choose(token: String, roomId: Int, vararg perkCodes: String) =
        restTemplate.postForEntity(
            CHOOSE_URL, HttpEntity(mapOf("roomId" to roomId, "perkCodes" to perkCodes.toList()), headers(token)), Map::class.java,
        )

    @Suppress("UNCHECKED_CAST")
    private fun body(resp: org.springframework.http.ResponseEntity<Map<*, *>>) = resp.body!! as Map<String, Any?>

    @Test
    fun `GET perks returns the active catalog including NIGHT1_IMMUNITY`() {
        val (token, _) = login("PerkCat")
        val resp = restTemplate.exchange(
            PERKS_URL, org.springframework.http.HttpMethod.GET, HttpEntity<Nothing>(headers(token)), List::class.java,
        )
        assertThat(resp.statusCode).isEqualTo(HttpStatus.OK)
        @Suppress("UNCHECKED_CAST")
        val perks = resp.body!! as List<Map<String, Any?>>
        val immunity = perks.first { it["perkCode"] == PERK_NIGHT1_IMMUNITY }
        assertThat(immunity["name"]).isNotNull()
        assertThat(immunity["priceCredits"]).isEqualTo(30)
        assertThat(immunity["description"]).isNotNull()
    }

    @Test
    fun `POST buy returns 200 with the caller's counts and charges once`() {
        val (token, userId) = login("PerkBuy")
        val (roomId, _) = createRoom(token)
        walletService.credit(userId, 70, com.werewolf.model.CreditTxType.GAME_REWARD)

        val resp = buy(token, roomId)

        assertThat(resp.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(body(resp)["owned"]).isEqualTo(mapOf(PERK_NIGHT1_IMMUNITY to 1))
        assertThat(body(resp)["chosen"]).isEqualTo(emptyList<String>())
        assertThat(walletService.balance(userId)).isEqualTo(40)
    }

    @Test
    fun `POST choose returns the choice, and 400 PERK_NOT_OWNED for a card the caller does not have`() {
        val (token, userId) = login("PerkChoose")
        val (roomId, _) = createRoom(token)
        walletService.credit(userId, 50, com.werewolf.model.CreditTxType.GAME_REWARD)
        buy(token, roomId)

        val ok = choose(token, roomId, PERK_NIGHT1_IMMUNITY)
        assertThat(ok.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(body(ok)["chosen"]).isEqualTo(listOf(PERK_NIGHT1_IMMUNITY))
        assertThat(body(ok)["owned"]).isEqualTo(emptyMap<String, Int>())

        val refused = choose(token, roomId, PERK_NIGHT1_IMMUNITY, "NIGHT1_CHECK_IMMUNITY")
        assertThat(refused.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(body(refused)["code"]).isIn("PERK_NOT_OWNED", "PERK_NOT_FOUND")
    }

    @Test
    fun `POST buy returns 400 with code INSUFFICIENT_CREDITS when the player has too few credits`() {
        val (token, userId) = login("PerkBroke")
        val (roomId, _) = createRoom(token)
        walletService.credit(userId, 10, com.werewolf.model.CreditTxType.GAME_REWARD) // perk costs 30

        val resp = buy(token, roomId)

        assertThat(resp.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(body(resp)["error"] as String).contains("Insufficient")
        // The client shows its own text for this code.
        assertThat(body(resp)["code"]).isEqualTo("INSUFFICIENT_CREDITS")
    }

    @Test
    fun `POST buy sent twice with one request id charges once and answers the inventory both times`() {
        val (token, userId) = login("PerkIdem")
        val (roomId, roomCode) = createRoom(token)
        val (otherToken, otherId) = login("PerkIdemOther")
        join(otherToken, roomCode)
        walletService.credit(userId, 100, com.werewolf.model.CreditTxType.GAME_REWARD)
        walletService.credit(otherId, 100, com.werewolf.model.CreditTxType.GAME_REWARD)
        val price = perkRepository.findById(PERK_NIGHT1_IMMUNITY).orElseThrow().priceCredits
        val (before, otherBefore) = walletService.balance(userId) to walletService.balance(otherId)
        val requestId = "req-${System.nanoTime()}"

        val first = buy(token, roomId, requestId = requestId)
        val again = buy(token, roomId, requestId = requestId) // the first answer was lost; the client sends it again
        val other = buy(otherToken, roomId, requestId = requestId) // another player's id is their own

        listOf(first, again, other).forEach { assertThat(it.statusCode).isEqualTo(HttpStatus.OK) }
        assertThat(body(again)["owned"]).isEqualTo(mapOf(PERK_NIGHT1_IMMUNITY to 1))
        assertThat(walletService.balance(userId)).isEqualTo(before - price)
        assertThat(body(other)["owned"]).isEqualTo(mapOf(PERK_NIGHT1_IMMUNITY to 1))
        assertThat(walletService.balance(otherId)).isEqualTo(otherBefore - price)
    }

    @Test
    fun `POST buy without a valid request id is 400 and charges nothing`() {
        val (token, userId) = login("PerkNoId")
        val (roomId, _) = createRoom(token)
        walletService.credit(userId, 100, com.werewolf.model.CreditTxType.GAME_REWARD)
        val before = walletService.balance(userId)

        val missing = restTemplate.postForEntity(
            BUY_URL, HttpEntity(mapOf("roomId" to roomId, "perkCode" to PERK_NIGHT1_IMMUNITY), headers(token)), Map::class.java,
        )
        val empty = buy(token, roomId, requestId = "")
        val tooLong = buy(token, roomId, requestId = "x".repeat(65))

        listOf(missing, empty, tooLong).forEach { assertThat(it.statusCode).isEqualTo(HttpStatus.BAD_REQUEST) }
        assertThat(body(empty)["code"]).isEqualTo("PERK_REQUEST_INVALID")
        assertThat(body(tooLong)["code"]).isEqualTo("PERK_REQUEST_INVALID")
        assertThat(walletService.balance(userId)).isEqualTo(before)
        assertThat(perkActivationRepository.findByUserIdAndStatus(userId, PerkActivationStatus.OWNED)).isEmpty()
    }

    @Test
    fun `POST buy with a used request id for another card is 400 and charges nothing`() {
        val (token, userId) = login("PerkIdOther")
        val (roomId, _) = createRoom(token)
        if (perkRepository.findById(PERK_NIGHT1_KNIFE_IMMUNITY).isEmpty) {
            perkRepository.save(Perk(perkCode = PERK_NIGHT1_KNIFE_IMMUNITY, name = "Knife", description = "test", priceCredits = 30))
        }
        walletService.credit(userId, 200, com.werewolf.model.CreditTxType.GAME_REWARD)
        val requestId = "req-${System.nanoTime()}"
        assertThat(buy(token, roomId, PERK_NIGHT1_IMMUNITY, requestId).statusCode).isEqualTo(HttpStatus.OK)
        val after = walletService.balance(userId)

        val other = buy(token, roomId, PERK_NIGHT1_KNIFE_IMMUNITY, requestId)

        assertThat(other.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(body(other)["code"]).isEqualTo("PERK_REQUEST_INVALID")
        assertThat(walletService.balance(userId)).isEqualTo(after)
    }

    @Test
    fun `the same card bought again after it was used, with a new request id, is charged again and gives a new card`() {
        val (token, userId) = login("PerkAgain")
        val (roomId, _) = createRoom(token)
        walletService.credit(userId, 200, com.werewolf.model.CreditTxType.GAME_REWARD)
        val price = perkRepository.findById(PERK_NIGHT1_IMMUNITY).orElseThrow().priceCredits
        val before = walletService.balance(userId)
        assertThat(buy(token, roomId, requestId = "req-a-${System.nanoTime()}").statusCode).isEqualTo(HttpStatus.OK)
        // The card saved its holder in a game: used up.
        perkActivationRepository.findByUserIdAndStatus(userId, PerkActivationStatus.OWNED).single().let {
            it.status = PerkActivationStatus.CONSUMED
            perkActivationRepository.save(it)
        }

        val again = buy(token, roomId, requestId = "req-b-${System.nanoTime()}")

        assertThat(again.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(body(again)["owned"]).isEqualTo(mapOf(PERK_NIGHT1_IMMUNITY to 1))
        assertThat(walletService.balance(userId)).isEqualTo(before - 2 * price)
    }

    @Test
    fun `POST buy and choose return 400 PERKS_DISABLED when perks are off for the room`() {
        val (token, userId) = login("PerkOff")
        val (roomId, _) = createRoom(token, perksAllowed = false)
        walletService.credit(userId, 50, com.werewolf.model.CreditTxType.GAME_REWARD)

        listOf(buy(token, roomId), choose(token, roomId, PERK_NIGHT1_IMMUNITY)).forEach {
            assertThat(it.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
            assertThat(body(it)["code"]).isEqualTo("PERKS_DISABLED")
        }
        assertThat(walletService.balance(userId)).isEqualTo(50)
    }

    @Test
    fun `GET inventory returns the caller's counts and the choice in the asked room`() {
        val (token, userId) = login("PerkInv")
        val (roomId, _) = createRoom(token)
        walletService.credit(userId, 100, com.werewolf.model.CreditTxType.GAME_REWARD)
        buy(token, roomId); buy(token, roomId)
        choose(token, roomId, PERK_NIGHT1_IMMUNITY)

        val inRoom = restTemplate.exchange(
            "$INVENTORY_URL?roomId=$roomId", org.springframework.http.HttpMethod.GET, HttpEntity<Nothing>(headers(token)), Map::class.java,
        )
        assertThat(inRoom.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(body(inRoom)["owned"]).isEqualTo(mapOf(PERK_NIGHT1_IMMUNITY to 1))
        assertThat(body(inRoom)["chosen"]).isEqualTo(listOf(PERK_NIGHT1_IMMUNITY))

        val anywhere = restTemplate.exchange(
            INVENTORY_URL, org.springframework.http.HttpMethod.GET, HttpEntity<Nothing>(headers(token)), Map::class.java,
        )
        assertThat(body(anywhere)["chosen"]).isEqualTo(emptyList<String>())
    }

    @Test
    fun `GET perks-my returns the caller's activations with all 8 fields`() {
        val (tokenA, userIdA) = login("PerkMyA")
        val (tokenB, userIdB) = login("PerkMyB")
        val (roomIdA, _) = createRoom(tokenA)
        val (roomIdB, _) = createRoom(tokenB)
        walletService.credit(userIdA, 100, com.werewolf.model.CreditTxType.GAME_REWARD)
        walletService.credit(userIdB, 100, com.werewolf.model.CreditTxType.GAME_REWARD)

        // A chooses a card in room A; B in room B
        buy(tokenA, roomIdA); choose(tokenA, roomIdA, PERK_NIGHT1_IMMUNITY)
        buy(tokenB, roomIdB); choose(tokenB, roomIdB, PERK_NIGHT1_IMMUNITY)

        val resp = restTemplate.exchange(
            "/api/perks/my",
            org.springframework.http.HttpMethod.GET,
            HttpEntity<Nothing>(headers(tokenA)),
            List::class.java,
        )

        assertThat(resp.statusCode).isEqualTo(HttpStatus.OK)
        @Suppress("UNCHECKED_CAST")
        val rows = resp.body!! as List<Map<String, Any?>>

        // Only A's activation returned (not B's)
        assertThat(rows).hasSize(1)
        val row = rows.single()
        assertThat(row["perkCode"]).isEqualTo(PERK_NIGHT1_IMMUNITY)
        assertThat(row["perkName"]).isNotNull()
        assertThat(row["status"]).isEqualTo("ACTIVE")
        assertThat(row["pricePaid"]).isEqualTo(30)
        assertThat(row["roomId"]).isNotNull()
        // gameId is null pre-game — key must be present
        assertThat(row.containsKey("gameId")).isTrue()
        assertThat(row["createdAt"]).isNotNull()
        // settledAt is null pre-game — key must be present
        assertThat(row.containsKey("settledAt")).isTrue()
    }

    @Test
    fun `GET perks-my returns activations in most-recent-first order`() {
        val (token, userId) = login("PerkMyOrder")
        walletService.credit(userId, 200, com.werewolf.model.CreditTxType.GAME_REWARD)

        // Buy 3 cards across separate rooms.
        repeat(3) {
            val (roomId, _) = createRoom(token)
            buy(token, roomId)
        }

        val resp = restTemplate.exchange(
            "/api/perks/my",
            org.springframework.http.HttpMethod.GET,
            HttpEntity<Nothing>(headers(token)),
            List::class.java,
        )

        assertThat(resp.statusCode).isEqualTo(HttpStatus.OK)
        @Suppress("UNCHECKED_CAST")
        val rows = resp.body!! as List<Map<String, Any?>>
        assertThat(rows).hasSize(3)
        // Timestamps must be non-ascending (most-recent first)
        val timestamps = rows.map { it["createdAt"] as String }
        assertThat(timestamps).isSortedAccordingTo(Comparator.reverseOrder())
    }

    @Test
    fun `GET perks-my caps the response at 50 rows`() {
        val (token, userId) = login("PerkMyCap")
        // Seed straight through the repository — the cap is a read-side contract,
        // independent of how the rows were created .
        // Sentinel roomIds (roomId has no FK): real ids start at 1 in the shared
        // schema, and an ACTIVE card on a real room would show as chosen there.
        repeat(51) {
            perkActivationRepository.save(
                com.werewolf.model.PerkActivation(
                    roomId = 910_000 + it, userId = userId, perkCode = PERK_NIGHT1_IMMUNITY, pricePaid = 30,
                ),
            )
        }

        val resp = restTemplate.exchange(
            "/api/perks/my",
            org.springframework.http.HttpMethod.GET,
            HttpEntity<Nothing>(headers(token)),
            List::class.java,
        )

        assertThat(resp.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(resp.body!!).hasSize(50)
    }

    @Test
    fun `GET perks-my returns 200 and an empty list when the caller has no activations`() {
        val (token, _) = login("PerkMyEmpty")

        val resp = restTemplate.exchange(
            "/api/perks/my",
            org.springframework.http.HttpMethod.GET,
            HttpEntity<Nothing>(headers(token)),
            List::class.java,
        )

        assertThat(resp.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(resp.body!!).isEmpty()
    }

    @Test
    fun `GET perks-my for a guest-prefixed userId returns only that guest's activations`() {
        // /api/user/login mints guest JWTs ("guest:<nickname>") — the same way
        // every other test in this file authenticates.
        val (token, userId) = login("PerkMyGuest")
        val (_, otherId) = login("PerkMyGuestOther")
        assertThat(userId).startsWith("guest:")

        // Sentinel roomIds (no FK) — never squat an ACTIVE perk on a real room.
        perkActivationRepository.save(
            com.werewolf.model.PerkActivation(
                roomId = 920_000, userId = userId, perkCode = PERK_NIGHT1_IMMUNITY, pricePaid = 30,
            ),
        )
        perkActivationRepository.save(
            com.werewolf.model.PerkActivation(
                roomId = 920_001, userId = otherId, perkCode = PERK_NIGHT1_IMMUNITY, pricePaid = 30,
            ),
        )

        val resp = restTemplate.exchange(
            "/api/perks/my",
            org.springframework.http.HttpMethod.GET,
            HttpEntity<Nothing>(headers(token)),
            List::class.java,
        )

        assertThat(resp.statusCode).isEqualTo(HttpStatus.OK)
        @Suppress("UNCHECKED_CAST")
        val rows = resp.body!! as List<Map<String, Any?>>
        // Scoped to the caller: only the one row seeded for this guest.
        assertThat(rows).hasSize(1)
        assertThat(rows.single()["perkCode"]).isEqualTo(PERK_NIGHT1_IMMUNITY)
    }

    @Test
    fun `GET perks-my with gameId returns that game's rows behind 50 newer ones, and never another user's`() {
        val (token, userId) = login("PerkMyGame")
        val (_, otherId) = login("PerkMyGameOther")
        val gameId = 940_000 + (System.nanoTime() % 50_000).toInt()
        // Sentinel ids (no FK). The game's row is dated an hour back, so 51 newer rows push it out of
        // the plain history on any clock (equal timestamps would make the order undefined).
        val gameRow = perkActivationRepository.save(
            com.werewolf.model.PerkActivation(
                roomId = 940_000, gameId = gameId, userId = userId, perkCode = PERK_NIGHT1_IMMUNITY, pricePaid = 30,
                status = PerkActivationStatus.CONSUMED,
            ),
        )
        jdbcTemplate.update(
            "UPDATE perk_activations SET created_at = ? WHERE id = ?",
            java.time.LocalDateTime.now().minusHours(1), gameRow.id,
        )
        perkActivationRepository.save(
            com.werewolf.model.PerkActivation(
                roomId = 940_000, gameId = gameId, userId = otherId, perkCode = PERK_NIGHT1_IMMUNITY, pricePaid = 30,
            ),
        )
        repeat(51) {
            perkActivationRepository.save(
                com.werewolf.model.PerkActivation(
                    roomId = null, userId = userId, perkCode = PERK_NIGHT1_IMMUNITY, pricePaid = 0,
                    status = PerkActivationStatus.OWNED,
                ),
            )
        }

        fun get(url: String): List<Map<String, Any?>> {
            val resp = restTemplate.exchange(
                url, org.springframework.http.HttpMethod.GET, HttpEntity<Nothing>(headers(token)), List::class.java,
            )
            assertThat(resp.statusCode).isEqualTo(HttpStatus.OK)
            @Suppress("UNCHECKED_CAST")
            return resp.body!! as List<Map<String, Any?>>
        }

        assertThat(get("/api/perks/my").map { it["gameId"] }).doesNotContain(gameId)
        val rows = get("/api/perks/my?gameId=$gameId")
        assertThat(rows).hasSize(1)
        assertThat(rows.single()["gameId"]).isEqualTo(gameId)
        assertThat(rows.single()["perkCode"]).isEqualTo(PERK_NIGHT1_IMMUNITY)
        assertThat(rows.single()["status"]).isEqualTo("CONSUMED")
    }

    @Test
    fun `GET perks-my without token is rejected with 401 or 403`() {
        val resp = restTemplate.getForEntity("/api/perks/my", Map::class.java)
        assertThat(resp.statusCode).isIn(HttpStatus.UNAUTHORIZED, HttpStatus.FORBIDDEN)
    }

    private fun ensureWolfCard() {
        if (perkRepository.findById("ROLE_PICK_WOLF").isEmpty)
            perkRepository.save(Perk(perkCode = "ROLE_PICK_WOLF", name = "w", description = "d", priceCredits = 20))
    }

    private fun rolePick(token: String, roomId: Int, choice: String) =
        restTemplate.postForEntity(
            "/api/room/role-pick", HttpEntity(mapOf("roomId" to roomId, "choice" to choice), headers(token)), Map::class.java,
        )

    @Test
    fun `POST role-pick returns the caller's view`() {
        ensureWolfCard()
        val (token, userId) = login("RolePick")
        val (roomId, _) = createRoom(token)
        walletService.credit(userId, 50, com.werewolf.model.CreditTxType.GAME_REWARD)

        val resp = rolePick(token, roomId, "WOLF")

        assertThat(resp.statusCode).isEqualTo(HttpStatus.OK)
        @Suppress("UNCHECKED_CAST")
        val body = resp.body!! as Map<String, Any?>
        assertThat(body["choice"]).isEqualTo("WOLF")
        assertThat(body["frozenCredits"]).isEqualTo(20)
        assertThat((body["prices"] as Map<*, *>)["WOLF"]).isEqualTo(20)
        assertThat((body["seats"] as Map<*, *>)["WOLF"]).isNotNull()
    }

    @Test
    fun `POST role-pick with an unknown choice returns 400`() {
        val (token, _) = login("RolePickBad")
        val (roomId, _) = createRoom(token)
        assertThat(rolePick(token, roomId, "DRAGON").statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
    }

    @Test
    fun `POST role-pick failure carries a stable code for the client to translate`() {
        ensureWolfCard()
        val (token, _) = login("RolePickPoor") // fresh account: balance 0
        val (roomId, _) = createRoom(token)

        val resp = rolePick(token, roomId, "WOLF")

        assertThat(resp.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(resp.body!!["code"]).isEqualTo("INSUFFICIENT_CREDITS")
    }
}
