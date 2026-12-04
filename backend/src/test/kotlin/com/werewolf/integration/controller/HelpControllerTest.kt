package com.werewolf.integration.controller

import com.werewolf.model.Perk
import com.werewolf.repository.PerkRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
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
import org.springframework.test.context.ActiveProfiles

/** Public help-page facts: prices, reward rules, refund limits; readable without login. */
@AutoConfigureTestRestTemplate
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class HelpControllerTest {

    @Autowired lateinit var restTemplate: TestRestTemplate
    @Autowired lateinit var perkRepository: PerkRepository

    companion object {
        const val FACTS_URL = "/api/help/facts"
    }

    private val originals = mutableMapOf<String, Perk?>()

    /**
     * Flyway is disabled on H2 — seed the perks the migrations would insert. The DB is shared with
     * other specs that seed these codes at other prices, so force ours and restore afterwards.
     */
    @BeforeEach
    fun seedPerks() {
        mapOf(
            "NIGHT1_IMMUNITY" to 30,
            "ROLE_PICK_VILLAGER" to 10,
            "ROLE_PICK_GOD" to 25,
            "ROLE_PICK_WOLF" to 30,
            "ROLE_PICK_MIXED_BLOOD" to 30,
        ).forEach { (code, price) ->
            originals[code] = perkRepository.findById(code).orElse(null)
            perkRepository.save(Perk(perkCode = code, name = code, description = code, priceCredits = price))
        }
    }

    @AfterEach
    fun restorePerks() {
        originals.forEach { (code, perk) -> if (perk != null) perkRepository.save(perk) else perkRepository.deleteById(code) }
        originals.clear()
    }

    @Suppress("UNCHECKED_CAST")
    @Test
    fun `facts are public`() {
        val res = restTemplate.getForEntity(FACTS_URL, Map::class.java)
        assertThat(res.statusCode).isEqualTo(HttpStatus.OK)
        val body = res.body as Map<String, Any>
        val perks = body["perks"] as List<Map<String, Any>>
        assertThat(perks.first { it["perkCode"] == "ROLE_PICK_WOLF" }["priceCredits"]).isEqualTo(30)
        assertThat(perks.map { it["perkCode"] }).contains("NIGHT1_IMMUNITY")
        val rewards = body["rewards"] as List<Map<String, Any>>
        assertThat(rewards.map { it["reason"] })
            .containsExactly("WIN", "PARTICIPATION", "WOLF_SURVIVAL", "SHERIFF", "WOLF_VOTE")
        assertThat(rewards.first()["amount"]).isEqualTo(20)
        assertThat(body["refund"] as Map<String, Any>)
            .containsEntry("days", 14).containsEntry("windowDays", 30).containsEntry("maxPerWindow", 1)
    }

    @Test
    fun `facts ignore an invalid token`() {
        val headers = HttpHeaders().also { it.setBearerAuth("not-a-jwt") }
        val res = restTemplate.exchange(FACTS_URL, HttpMethod.GET, HttpEntity<Void>(headers), Map::class.java)
        assertThat(res.statusCode).isEqualTo(HttpStatus.OK)
    }

    @Test
    fun `facts are cacheable`() {
        val cc = restTemplate.getForEntity(FACTS_URL, Map::class.java).headers.getFirst(HttpHeaders.CACHE_CONTROL)
        assertThat(cc).contains("max-age=300").contains("public")
    }

    @Test
    // The app has no authentication entry point, so anonymous requests get 403, not 401.
    fun `own perks still need login`() {
        val res = restTemplate.getForEntity("/api/perks/my", Map::class.java)
        assertThat(res.statusCode).isEqualTo(HttpStatus.FORBIDDEN)
    }
}
