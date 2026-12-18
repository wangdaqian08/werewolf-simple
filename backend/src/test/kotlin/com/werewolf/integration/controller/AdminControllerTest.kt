package com.werewolf.integration.controller

import com.werewolf.auth.AuthService
import com.werewolf.integration.TestConstants.FIELD_NICKNAME
import com.werewolf.integration.TestConstants.FIELD_TOKEN
import com.werewolf.integration.TestConstants.FIELD_USER
import com.werewolf.integration.TestConstants.FIELD_USER_ID
import com.werewolf.integration.TestConstants.LOGIN_URL
import com.werewolf.model.CreditTxType
import com.werewolf.repository.CreditTransactionRepository
import com.werewolf.service.WalletService
import org.assertj.core.api.Assertions.assertThat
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
import org.springframework.http.ResponseEntity
import org.springframework.test.context.ActiveProfiles

/**
 * /api/admin contract: only the ids in werewolf.admin.user-ids (here a Google
 * id; never a guest) may search players and grant credits; a grant needs the ADMIN_PIN, 1..600 credits and a
 * player that exists, and is journaled as ADMIN_GRANT.
 */
@AutoConfigureTestRestTemplate
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = ["werewolf.admin.pin=4321", "werewolf.admin.user-ids=google:admin-test"])
@ActiveProfiles("test")
class AdminControllerTest {

    @Autowired lateinit var restTemplate: TestRestTemplate
    @Autowired lateinit var authService: AuthService
    @Autowired lateinit var walletService: WalletService
    @Autowired lateinit var creditTransactionRepository: CreditTransactionRepository

    companion object {
        const val PIN = "4321"
        const val ADMIN_ID = "google:admin-test"
    }

    private fun adminToken(): String = authService.loginOrRegister(ADMIN_ID, "Admin", null).token

    @Suppress("UNCHECKED_CAST")
    private fun login(nickname: String): Pair<String, String> {
        val body = restTemplate.postForEntity(LOGIN_URL, mapOf(FIELD_NICKNAME to nickname), Map::class.java).body!!
        val token = body[FIELD_TOKEN] as String
        val userId = (body[FIELD_USER] as Map<*, *>)[FIELD_USER_ID] as String
        return token to userId
    }

    private fun headers(token: String) = HttpHeaders().also { it.setBearerAuth(token) }

    private fun get(url: String, token: String): ResponseEntity<Any> =
        restTemplate.exchange(url, HttpMethod.GET, HttpEntity<Nothing>(headers(token)), Any::class.java)

    @Suppress("UNCHECKED_CAST")
    private fun grant(token: String, userId: String, amount: Int, pin: String = PIN): ResponseEntity<Map<String, Any?>> =
        restTemplate.exchange(
            "/api/admin/grant", HttpMethod.POST,
            HttpEntity(mapOf("userId" to userId, "amount" to amount, "pin" to pin), headers(token)),
            Map::class.java,
        ) as ResponseEntity<Map<String, Any?>>

    @Test
    fun `status says admin only for the configured id, and tells the admin the grant limit`() {
        val (otherToken, _) = login("AdminStatusOther")
        assertThat(get("/api/admin/status", adminToken()).body).isEqualTo(mapOf("admin" to true, "maxGrant" to 600))
        assertThat(get("/api/admin/status", otherToken).body).isEqualTo(mapOf("admin" to false))
    }

    @Test
    fun `the guest Ray is an ordinary player now - no status, no search, no grant`() {
        val (token, rayId) = login("  RAY ")
        assertThat(rayId).isEqualTo("guest:ray")
        assertThat(get("/api/admin/status", token).body).isEqualTo(mapOf("admin" to false))
        assertThat(get("/api/admin/players?q=a", token).statusCode).isEqualTo(HttpStatus.FORBIDDEN)
        val resp = grant(token, rayId, 50)
        assertThat(resp.statusCode).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(resp.body!!["code"]).isEqualTo("NOT_ADMIN")
        assertThat(walletService.balance(rayId)).isEqualTo(0)
    }

    @Test
    fun `non-admin can neither search nor grant`() {
        val (token, selfId) = login("AdminSneaky")
        val search = get("/api/admin/players?q=a", token)
        assertThat(search.statusCode).isEqualTo(HttpStatus.FORBIDDEN)

        val resp = grant(token, selfId, 50)
        assertThat(resp.statusCode).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(resp.body!!["code"]).isEqualTo("NOT_ADMIN")
        assertThat(walletService.balance(selfId)).isEqualTo(0)
    }

    @Test
    @Suppress("UNCHECKED_CAST")
    fun `admin search lists matching existing players with their balance`() {
        val token = adminToken()
        val (_, aliceId) = login("AdminSearchAlice")
        walletService.credit(aliceId, 7, CreditTxType.GAME_REWARD)

        val resp = get("/api/admin/players?q=adminsearchal", token)

        assertThat(resp.statusCode).isEqualTo(HttpStatus.OK)
        val rows = resp.body as List<Map<String, Any?>>
        assertThat(rows).containsExactly(mapOf("userId" to aliceId, "nickname" to "AdminSearchAlice", "balance" to 7))
        assertThat(get("/api/admin/players?q=%20", token).body as List<*>).isEmpty()
    }

    @Test
    @Suppress("UNCHECKED_CAST")
    fun `grant credits an existing player and journals ADMIN_GRANT with the admin id`() {
        val token = adminToken()
        val (bobToken, bobId) = login("AdminGrantBob")

        val resp = grant(token, bobId, 30)

        assertThat(resp.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(resp.body).isEqualTo(mapOf("userId" to bobId, "nickname" to "AdminGrantBob", "balance" to 30))
        val tx = creditTransactionRepository.findTop20ByUserIdOrderByCreatedAtDesc(bobId).single()
        assertThat(tx.type).isEqualTo(CreditTxType.ADMIN_GRANT)
        assertThat(tx.amount).isEqualTo(30)
        assertThat(tx.balanceAfter).isEqualTo(30)
        assertThat(tx.note).isEqualTo(ADMIN_ID)
        // the player's own history must not show who the admin is
        val recent = (get("/api/wallet", bobToken).body as Map<String, Any?>)["recent"] as List<Map<String, Any?>>
        assertThat(recent.single()["type"]).isEqualTo("ADMIN_GRANT")
        assertThat(recent.single()["note"]).isNull()
    }

    @Test
    fun `amount must be 1 to 600 per grant, with no cap on the resulting balance`() {
        val token = adminToken()
        val (_, carolId) = login("AdminGrantCarol")

        for (bad in listOf(0, -5, 601)) {
            val resp = grant(token, carolId, bad)
            assertThat(resp.statusCode).`as`("amount $bad").isEqualTo(HttpStatus.BAD_REQUEST)
            assertThat(resp.body!!["code"]).isEqualTo("INVALID_AMOUNT")
        }
        assertThat(grant(token, carolId, 600).body!!["balance"]).isEqualTo(600)
        assertThat(grant(token, carolId, 600).body!!["balance"]).isEqualTo(1200)
    }

    @Test
    fun `wrong PIN is refused and changes nothing`() {
        val token = adminToken()
        val (_, daveId) = login("AdminGrantDave")

        val resp = grant(token, daveId, 10, pin = "0000")

        assertThat(resp.statusCode).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(resp.body!!["code"]).isEqualTo("WRONG_PIN")
        assertThat(walletService.balance(daveId)).isEqualTo(0)
    }

    @Test
    fun `player must already exist`() {
        val token = adminToken()

        val resp = grant(token, "guest:nobody-ever-logged-in", 10)

        assertThat(resp.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
        assertThat(resp.body!!["code"]).isEqualTo("PLAYER_NOT_FOUND")
        assertThat(walletService.balance("guest:nobody-ever-logged-in")).isEqualTo(0)
    }

    @Test
    fun `grant is POST only`() {
        val token = adminToken()
        assertThat(get("/api/admin/grant", token).statusCode).isEqualTo(HttpStatus.METHOD_NOT_ALLOWED)
    }
}
