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
import com.werewolf.repository.PerkActivationRepository
import com.werewolf.service.PERK_NIGHT1_IMMUNITY
import com.werewolf.service.PERK_NIGHT1_POISON_IMMUNITY
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.resttestclient.TestRestTemplate
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment
import org.springframework.http.HttpEntity
import org.springframework.http.HttpMethod
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.context.ActiveProfiles

/**
 * Integration coverage for the "hunter killed by wolves at night shoots during
 * the day-reveal flow" contract. The shot is private: the day stays on its
 * normal sub-phase, only the shooter's state says `canShoot`, and the chance
 * ends when the host starts the vote.
 *
 * Setup mirrors SheriffNightDeathHandoverIntegrationTest: the night flow isn't
 * under test, so we park the game at "Day 2 morning, ready to reveal", force the
 * roles we need, populate the NightPhase row directly, then drive the real HTTP
 * endpoints.
 *
 * Roles are forced to a fixed layout (1 werewolf, rest village-side) so no test
 * accidentally trips a win condition except the dedicated game-ending case. The
 * HARD_MODE counterplay accounting is correct by construction — a wolf-killed
 * hunter is dead, so WinConditionChecker.buildCounterplay's hasHunterWithBullet
 * (which only counts *alive* hunters) already excludes them; no EliminationHistory
 * row is written for the night shot (it would collide with uq_game_day).
 */
@AutoConfigureTestRestTemplate
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class HunterNightDeathShootIntegrationTest {

    @Autowired lateinit var daySpeeches: com.werewolf.support.DaySpeeches
    @Autowired lateinit var restTemplate: TestRestTemplate
    @Autowired lateinit var gameRepository: GameRepository
    @Autowired lateinit var gamePlayerRepository: GamePlayerRepository
    @Autowired lateinit var nightPhaseRepository: NightPhaseRepository
    @Autowired lateinit var perkActivationRepository: PerkActivationRepository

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
    ) = restTemplate.postForEntity(
        ACTION_URL,
        HttpEntity(
            mapOf("gameId" to gameId, "actionType" to actionType, "targetUserId" to targetUserId, "payload" to payload),
            headers(token)
        ),
        Map::class.java
    )

    private data class Room6(
        val host: TestPlayer,
        val g1: TestPlayer,
        val g2: TestPlayer,
        val g3: TestPlayer,
        val g4: TestPlayer,
        val g5: TestPlayer,
        val roomId: Int,
    ) {
        val all get() = listOf(host, g1, g2, g3, g4, g5)
    }

    private fun setupRoom(prefix: String): Room6 {
        val host = login("${prefix}H")
        val g1 = login("${prefix}G1")
        val g2 = login("${prefix}G2")
        val g3 = login("${prefix}G3")
        val g4 = login("${prefix}G4")
        val g5 = login("${prefix}G5")

        @Suppress("UNCHECKED_CAST")
        val roomBody = restTemplate.postForEntity(
            CREATE_ROOM_URL,
            HttpEntity(
                mapOf(
                    FIELD_CONFIG to mapOf("perksAllowed" to false, 
                        FIELD_TOTAL_PLAYERS to 6,
                        "roles" to listOf("WEREWOLF", "SEER", "HUNTER", "VILLAGER", "VILLAGER"),
                        "hasSheriff" to true,
                    ),
                ),
                headers(host.token),
            ),
            Map::class.java,
        ).body!! as Map<String, Any?>

        val roomId = (roomBody[FIELD_ROOM_ID] as String).toInt()
        val roomCode = roomBody[FIELD_ROOM_CODE] as String

        restTemplate.postForEntity(
            SEAT_URL,
            HttpEntity(mapOf("seatIndex" to 0, "roomId" to roomId), headers(host.token)),
            Map::class.java,
        )

        listOf(g1, g2, g3, g4, g5).forEachIndexed { idx, player ->
            restTemplate.postForEntity(
                JOIN_ROOM_URL,
                HttpEntity(mapOf("roomCode" to roomCode), headers(player.token)),
                Map::class.java,
            )
            restTemplate.postForEntity(
                SEAT_URL,
                HttpEntity(mapOf("seatIndex" to idx + 1, "roomId" to roomId), headers(player.token)),
                Map::class.java,
            )
            restTemplate.postForEntity(
                READY_URL,
                HttpEntity(mapOf("ready" to true, "roomId" to roomId), headers(player.token)),
                Map::class.java,
            )
        }

        return Room6(host, g1, g2, g3, g4, g5, roomId)
    }

    /** Overwrite a player's (val) role in the DB — the night flow isn't under test. */
    private fun forceRole(gameId: Int, userId: String, role: PlayerRole) {
        val gp = gamePlayerRepository.findByGameIdAndUserId(gameId, userId).orElseThrow()
        val f = GamePlayer::class.java.getDeclaredField("role")
        f.isAccessible = true
        f.set(gp, role)
        gamePlayerRepository.save(gp)
    }

    /**
     * Start the game, confirm roles, and park it at Day-2 RESULT_HIDDEN with a
     * fixed role layout: host=GUARD (keeps a god alive for 屠边), g1=HUNTER, g2=WEREWOLF, g3=SEER,
     * g4/g5=VILLAGER. Returns the gameId.
     */
    private fun openDay2(room: Room6): Int {
        val startResp = restTemplate.postForEntity(
            START_URL, HttpEntity(mapOf("roomId" to room.roomId), headers(room.host.token)), Map::class.java
        )
        assertThat(startResp.statusCode).isEqualTo(HttpStatus.OK)

        val game = gameRepository.findAll().first { it.roomId == room.roomId }
        val gameId = game.gameId!!

        room.all.forEach { player ->
            assertThat(action(player.token, gameId, "CONFIRM_ROLE").statusCode).isEqualTo(HttpStatus.OK)
        }

        forceRole(gameId, room.host.userId, PlayerRole.GUARD)
        forceRole(gameId, room.g1.userId, PlayerRole.HUNTER)
        forceRole(gameId, room.g2.userId, PlayerRole.WEREWOLF)
        forceRole(gameId, room.g3.userId, PlayerRole.SEER)
        forceRole(gameId, room.g4.userId, PlayerRole.VILLAGER)
        forceRole(gameId, room.g5.userId, PlayerRole.VILLAGER)

        game.phase = GamePhase.DAY_DISCUSSION
        game.subPhase = DaySubPhase.RESULT_HIDDEN.name
        game.dayNumber = 2
        gameRepository.save(game)

        return gameId
    }

    private fun setSheriff(gameId: Int, userId: String) {
        val game = gameRepository.findById(gameId).orElseThrow()
        game.sheriffUserId = userId
        gameRepository.save(game)
        gamePlayerRepository.findByGameIdAndUserId(gameId, userId).ifPresent {
            it.sheriff = true; gamePlayerRepository.save(it)
        }
    }

    private fun saveNight(gameId: Int, wolfTarget: String?, poisonTarget: String? = null) {
        nightPhaseRepository.save(NightPhase(gameId = gameId, dayNumber = 2).also {
            it.subPhase = NightSubPhase.COMPLETE
            it.wolfTargetUserId = wolfTarget
            it.witchPoisonTargetUserId = poisonTarget
        })
    }

    private fun reveal(room: Room6, gameId: Int) =
        action(room.host.token, gameId, "REVEAL_NIGHT_RESULT").also {
            assertThat(it.statusCode).isEqualTo(HttpStatus.OK)
        }

    /** The day state as [token]'s player sees it. */
    @Suppress("UNCHECKED_CAST")
    private fun dayState(token: String, gameId: Int): Map<String, Any?> =
        restTemplate.exchange(
            "/api/game/$gameId/state", HttpMethod.GET, HttpEntity<Void>(headers(token)), Map::class.java
        ).body!!["dayPhase"] as Map<String, Any?>

    private fun canShoot(player: TestPlayer, gameId: Int) = dayState(player.token, gameId)["canShoot"] == true

    private fun subPhase(gameId: Int) = gameRepository.findById(gameId).orElseThrow().subPhase
    private fun phase(gameId: Int) = gameRepository.findById(gameId).orElseThrow().phase
    private fun alive(gameId: Int, userId: String) =
        gamePlayerRepository.findByGameIdAndUserId(gameId, userId).orElseThrow().alive

    /** What may be chosen as the day speech order now: the kind, last night's dead, and (side, first speaker) per option. */
    @Suppress("UNCHECKED_CAST")
    private fun orderChoice(token: String, gameId: Int): Triple<Any?, Any?, List<Pair<Any?, Any?>>> {
        val state = restTemplate.exchange(
            "/api/game/$gameId/state", HttpMethod.GET, HttpEntity<Void>(headers(token)), Map::class.java
        ).body!!
        val choice = (state["speech"] as Map<String, Any?>)["orderChoice"] as Map<String, Any?>
        return Triple(choice["kind"], choice["lastNightDead"], (choice["options"] as List<Map<String, Any?>>).map { it["side"] to it["firstUserId"] })
    }

    private fun setOrder(token: String, gameId: Int, first: TestPlayer, side: String) =
        action(token, gameId, "DAY_SET_SPEECH_ORDER", first.userId, mapOf("side" to side)).statusCode

    // ── Tests ──────────────────────────────────────────────────────────────────

    // Seats: host 0, g1 1 (hunter), g2 2, g3 3, g4 4, g5 5.

    @Test
    fun `day order - the night's dead give 死左 and 死右 - a shot at dawn makes two dead apart, the host taps one of them`() {
        val room = setupRoom("HNO1")
        val gameId = openDay2(room)
        saveNight(gameId, wolfTarget = room.g1.userId)
        reveal(room, gameId)

        // One death, no sheriff: beside the dead seat, left (seat 0) or right (seat 2).
        assertThat(orderChoice(room.g4.token, gameId)).isEqualTo(Triple(
            "DEAD", listOf(room.g1.userId), listOf("LEFT" to room.host.userId, "RIGHT" to room.g2.userId),
        ))

        // The hunter takes seat 3 along: two of last night's dead, with seat 2 alive between them.
        assertThat(action(room.g1.token, gameId, "HUNTER_SHOOT", room.g3.userId).statusCode).isEqualTo(HttpStatus.OK)
        assertThat(orderChoice(room.g4.token, gameId)).isEqualTo(Triple(
            "PICK_DEAD", listOf(room.g1.userId, room.g3.userId),
            listOf("LEFT" to room.host.userId, "RIGHT" to room.g2.userId, "LEFT" to room.g2.userId, "RIGHT" to room.g4.userId),
        ))

        // Seat 5 is beside neither of them: not on offer. Right of seat 3 is.
        assertThat(setOrder(room.host.token, gameId, room.g5, "RIGHT")).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(setOrder(room.host.token, gameId, room.g4, "RIGHT")).isEqualTo(HttpStatus.OK)
        assertThat(gameRepository.findById(gameId).orElseThrow().speechOrder)
            .isEqualTo(listOf(room.g4, room.g5, room.host, room.g2).joinToString(",") { it.userId })
    }

    @Test
    fun `day order - with a sheriff a shot at dawn turns 死左 and 死右 into 警左 and 警右 - the choice made before it is refused`() {
        val room = setupRoom("HNO2")
        val gameId = openDay2(room)
        setSheriff(gameId, room.g4.userId)
        saveNight(gameId, wolfTarget = room.g1.userId)
        reveal(room, gameId)
        assertThat(orderChoice(room.g4.token, gameId).first).isEqualTo("DEAD")

        // The sheriff is about to tap 死左 (seat 0 first). The hunter's shot at seat 3 comes first.
        assertThat(action(room.g1.token, gameId, "HUNTER_SHOOT", room.g3.userId).statusCode).isEqualTo(HttpStatus.OK)
        assertThat(setOrder(room.g4.token, gameId, room.host, "LEFT")).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(gameRepository.findById(gameId).orElseThrow().speechOrder).isNull()

        // Two deaths: beside the sheriff (seat 4). Left skips the dead seat 3 and starts at seat 2.
        assertThat(orderChoice(room.host.token, gameId)).isEqualTo(Triple(
            "SHERIFF", listOf(room.g1.userId, room.g3.userId), listOf("LEFT" to room.g2.userId, "RIGHT" to room.g5.userId),
        ))
        assertThat(setOrder(room.g4.token, gameId, room.g2, "LEFT")).isEqualTo(HttpStatus.OK)
        assertThat(gameRepository.findById(gameId).orElseThrow().speechOrder)
            .isEqualTo(listOf(room.g2, room.host, room.g5, room.g4).joinToString(",") { it.userId })
    }

    @Test
    fun `day order - a player the host declared out is not one of last night's dead`() {
        val room = setupRoom("HNO3")
        val gameId = openDay2(room)
        saveNight(gameId, wolfTarget = room.g1.userId)
        reveal(room, gameId)

        assertThat(action(room.host.token, gameId, "HOST_DECLARE_OUT", room.g4.userId).statusCode).isEqualTo(HttpStatus.OK)

        // Still one of last night's dead (seat 1): 死左 / 死右 beside it; seat 4 is only skipped.
        assertThat(orderChoice(room.g5.token, gameId)).isEqualTo(Triple(
            "DEAD", listOf(room.g1.userId), listOf("LEFT" to room.host.userId, "RIGHT" to room.g2.userId),
        ))
        assertThat(setOrder(room.host.token, gameId, room.g2, "RIGHT")).isEqualTo(HttpStatus.OK)
        assertThat(gameRepository.findById(gameId).orElseThrow().speechOrder)
            .isEqualTo(listOf(room.g2, room.g3, room.g5, room.host).joinToString(",") { it.userId })
    }

    @Test
    fun `wolf-killed hunter - the day looks normal and only the hunter can shoot`() {
        val room = setupRoom("HNS1")
        val gameId = openDay2(room)
        saveNight(gameId, wolfTarget = room.g1.userId) // g1 = hunter

        reveal(room, gameId)

        assertThat(phase(gameId)).isEqualTo(GamePhase.DAY_DISCUSSION)
        assertThat(subPhase(gameId)).isEqualTo(DaySubPhase.RESULT_REVEALED.name)
        assertThat(alive(gameId, room.g1.userId)).isFalse() // dead from the wolf attack
        assertThat(canShoot(room.g1, gameId)).isTrue()
        for (other in listOf(room.host, room.g2, room.g4)) {
            val day = dayState(other.token, gameId)
            assertThat(day["canShoot"]).isEqualTo(false)
            assertThat(day).doesNotContainKey("hunterUserId")
        }
    }

    @Test
    fun `the host starting the vote ends an unused shot`() {
        val room = setupRoom("HNW3")
        val gameId = openDay2(room)
        saveNight(gameId, wolfTarget = room.g1.userId)
        reveal(room, gameId)

        // The host does not know a shot is pending, so the vote can start at once.
        daySpeeches.finish(gameId)
        assertThat(action(room.host.token, gameId, "DAY_ADVANCE").statusCode).isEqualTo(HttpStatus.OK)

        assertThat(action(room.g1.token, gameId, "HUNTER_SHOOT", room.g4.userId).statusCode)
            .isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(alive(gameId, room.g4.userId)).isTrue()
        assertThat(gameRepository.findById(gameId).orElseThrow().pendingShooterUserId).isNull()
    }
    @Test
    fun `wolf-killed hunter cannot shoot before the host reveals the night result`() {
        val room = setupRoom("HNW1")
        val gameId = openDay2(room)
        saveNight(gameId, wolfTarget = room.g1.userId)

        val resp = action(room.g1.token, gameId, "HUNTER_SHOOT", room.g4.userId)

        assertThat(resp.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(alive(gameId, room.g4.userId)).isTrue()
    }

    @Test
    fun `wolf-killed hunter who passed on the reveal cannot shoot later during the vote`() {
        val room = setupRoom("HNW2")
        val gameId = openDay2(room)
        saveNight(gameId, wolfTarget = room.g1.userId)
        reveal(room, gameId)
        assertThat(action(room.g1.token, gameId, "HUNTER_PASS").statusCode).isEqualTo(HttpStatus.OK)
        daySpeeches.finish(gameId)
        assertThat(action(room.host.token, gameId, "DAY_ADVANCE").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(phase(gameId)).isEqualTo(GamePhase.DAY_VOTING)

        val resp = action(room.g1.token, gameId, "HUNTER_SHOOT", room.g4.userId)

        assertThat(resp.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(alive(gameId, room.g4.userId)).isTrue()
    }

    @Test
    fun `hunter shoot kills the target and lands on RESULT_REVEALED`() {
        val room = setupRoom("HNS2")
        val gameId = openDay2(room)
        saveNight(gameId, wolfTarget = room.g1.userId)
        reveal(room, gameId)

        // g1 (the dead hunter) shoots g4 (a villager — keeps a wolf alive, no win).
        val resp = action(room.g1.token, gameId, "HUNTER_SHOOT", room.g4.userId)
        assertThat(resp.statusCode).isEqualTo(HttpStatus.OK)

        assertThat(alive(gameId, room.g4.userId)).isFalse()
        assertThat(subPhase(gameId)).isEqualTo(DaySubPhase.RESULT_REVEALED.name)
        assertThat(phase(gameId)).isEqualTo(GamePhase.DAY_DISCUSSION)
    }

    @Test
    fun `hunter pass lands on RESULT_REVEALED with no extra death`() {
        val room = setupRoom("HNS3")
        val gameId = openDay2(room)
        saveNight(gameId, wolfTarget = room.g1.userId)
        reveal(room, gameId)

        val resp = action(room.g1.token, gameId, "HUNTER_PASS")
        assertThat(resp.statusCode).isEqualTo(HttpStatus.OK)

        assertThat(subPhase(gameId)).isEqualTo(DaySubPhase.RESULT_REVEALED.name)
        // Everyone except the wolf-killed hunter is still alive.
        assertThat(alive(gameId, room.g4.userId)).isTrue()
        assertThat(canShoot(room.g1, gameId)).isFalse()
    }

    @Test
    fun `poisoned-only hunter cannot shoot - reveal goes straight to RESULT_REVEALED`() {
        val room = setupRoom("HNS4")
        val gameId = openDay2(room)
        // Hunter killed by poison, not wolves → no gun.
        saveNight(gameId, wolfTarget = null, poisonTarget = room.g1.userId)

        reveal(room, gameId)

        assertThat(subPhase(gameId)).isEqualTo(DaySubPhase.RESULT_REVEALED.name)
        assertThat(alive(gameId, room.g1.userId)).isFalse()
    }

    @Test
    fun `hunter both wolf-targeted and poisoned cannot shoot`() {
        val room = setupRoom("HNS5")
        val gameId = openDay2(room)
        // Poison disables the gun even though the wolves also attacked.
        saveNight(gameId, wolfTarget = room.g1.userId, poisonTarget = room.g1.userId)

        reveal(room, gameId)

        assertThat(subPhase(gameId)).isEqualTo(DaySubPhase.RESULT_REVEALED.name)
        // And a HUNTER_SHOOT attempt is rejected (no shot pending).
        val resp = action(room.g1.token, gameId, "HUNTER_SHOOT", room.g4.userId)
        assertThat(resp.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
    }

    @Test
    fun `night-1 immunity perk saves the wolf-targeted hunter - no shoot prompt`() {
        val room = setupRoom("HNS9")
        val gameId = openDay2(room)
        // The perk only covers night 1 — park on Day 1 instead of Day 2.
        val game = gameRepository.findById(gameId).orElseThrow()
        game.dayNumber = 1
        gameRepository.save(game)
        perkActivationRepository.save(
            PerkActivation(
                roomId = room.roomId, gameId = gameId, userId = room.g1.userId,
                perkCode = PERK_NIGHT1_IMMUNITY, pricePaid = 30,
            ),
        )
        nightPhaseRepository.save(NightPhase(gameId = gameId, dayNumber = 1).also {
            it.subPhase = NightSubPhase.COMPLETE
            it.wolfTargetUserId = room.g1.userId // g1 = hunter, holds the perk
        })

        reveal(room, gameId)

        // The perk saved him: he is alive, so there is no death shot to take.
        assertThat(alive(gameId, room.g1.userId)).isTrue()
        assertThat(subPhase(gameId)).isEqualTo(DaySubPhase.RESULT_REVEALED.name)
        val resp = action(room.g1.token, gameId, "HUNTER_SHOOT", room.g4.userId)
        assertThat(resp.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(alive(gameId, room.g4.userId)).isTrue()
    }

    @Test
    fun `night-1 免毒 hunter both wolf-targeted and poisoned can shoot`() {
        val room = setupRoom("HNS10")
        val gameId = openDay2(room)
        val game = gameRepository.findById(gameId).orElseThrow()
        game.dayNumber = 1
        gameRepository.save(game)
        perkActivationRepository.save(
            PerkActivation(
                roomId = room.roomId, gameId = gameId, userId = room.g1.userId,
                perkCode = PERK_NIGHT1_POISON_IMMUNITY, pricePaid = 30,
            ),
        )
        nightPhaseRepository.save(NightPhase(gameId = gameId, dayNumber = 1).also {
            it.subPhase = NightSubPhase.COMPLETE
            it.wolfTargetUserId = room.g1.userId
            it.witchPoisonTargetUserId = room.g1.userId // blocked by 免毒; the knife still kills
        })

        reveal(room, gameId)

        assertThat(alive(gameId, room.g1.userId)).isFalse()
        assertThat(canShoot(room.g1, gameId)).isTrue()
    }

    @Test
    fun `sheriff and a different hunter both die - the hunter can shoot during the badge handover`() {
        val room = setupRoom("HNS6")
        val gameId = openDay2(room)
        setSheriff(gameId, room.g3.userId) // g3 (SEER) holds the badge
        // Wolves kill the hunter (g1); witch poisons the sheriff (g3).
        saveNight(gameId, wolfTarget = room.g1.userId, poisonTarget = room.g3.userId)

        reveal(room, gameId)
        // The public sub-phase is the handover; the shot is open in parallel.
        assertThat(subPhase(gameId)).isEqualTo(DaySubPhase.BADGE_HANDOVER.name)
        assertThat(canShoot(room.g1, gameId)).isTrue()

        // Hunter fires at g5 (villager); the handover is still pending.
        assertThat(action(room.g1.token, gameId, "HUNTER_SHOOT", room.g5.userId).statusCode)
            .isEqualTo(HttpStatus.OK)
        assertThat(alive(gameId, room.g5.userId)).isFalse()
        assertThat(subPhase(gameId)).isEqualTo(DaySubPhase.BADGE_HANDOVER.name)

        // Sheriff passes the badge to g4 → finally lands on RESULT_REVEALED.
        assertThat(action(room.g3.token, gameId, "BADGE_PASS", room.g4.userId).statusCode)
            .isEqualTo(HttpStatus.OK)
        assertThat(subPhase(gameId)).isEqualTo(DaySubPhase.RESULT_REVEALED.name)
    }

    @Test
    fun `hunter is the sheriff - shoot then badge handover then RESULT_REVEALED with no loop`() {
        val room = setupRoom("HNS7")
        val gameId = openDay2(room)
        setSheriff(gameId, room.g1.userId) // the hunter also holds the badge
        saveNight(gameId, wolfTarget = room.g1.userId)

        reveal(room, gameId)
        assertThat(subPhase(gameId)).isEqualTo(DaySubPhase.BADGE_HANDOVER.name)

        // Shoots g5 (villager) → now hands over the badge.
        assertThat(action(room.g1.token, gameId, "HUNTER_SHOOT", room.g5.userId).statusCode)
            .isEqualTo(HttpStatus.OK)
        assertThat(subPhase(gameId)).isEqualTo(DaySubPhase.BADGE_HANDOVER.name)

        // The shot player cannot inherit the badge; g4 can → terminal RESULT_REVEALED, no re-entry.
        assertThat(action(room.g1.token, gameId, "BADGE_PASS", room.g5.userId).statusCode)
            .isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(action(room.g1.token, gameId, "BADGE_PASS", room.g4.userId).statusCode)
            .isEqualTo(HttpStatus.OK)
        assertThat(subPhase(gameId)).isEqualTo(DaySubPhase.RESULT_REVEALED.name)
    }

    @Test
    fun `hunter is the sheriff - may hand over the badge first and still shoot`() {
        val room = setupRoom("HNS15")
        val gameId = openDay2(room)
        setSheriff(gameId, room.g1.userId)
        saveNight(gameId, wolfTarget = room.g1.userId)
        reveal(room, gameId)

        assertThat(action(room.g1.token, gameId, "BADGE_PASS", room.g4.userId).statusCode)
            .isEqualTo(HttpStatus.OK)
        assertThat(subPhase(gameId)).isEqualTo(DaySubPhase.RESULT_REVEALED.name)
        assertThat(canShoot(room.g1, gameId)).isTrue()

        assertThat(action(room.g1.token, gameId, "HUNTER_SHOOT", room.g5.userId).statusCode)
            .isEqualTo(HttpStatus.OK)
        assertThat(alive(gameId, room.g5.userId)).isFalse()
        assertThat(subPhase(gameId)).isEqualTo(DaySubPhase.RESULT_REVEALED.name)
    }

    @Test
    fun `night-death hunter shooting the alive sheriff triggers badge handover`() {
        val room = setupRoom("HNS8")
        val gameId = openDay2(room)
        setSheriff(gameId, room.g3.userId) // g3 (SEER, non-wolf) is the living sheriff
        saveNight(gameId, wolfTarget = room.g1.userId) // only the hunter dies at night

        reveal(room, gameId)
        assertThat(subPhase(gameId)).isEqualTo(DaySubPhase.RESULT_REVEALED.name)

        // Hunter shoots the living sheriff (g3) → kill, then badge handover.
        assertThat(action(room.g1.token, gameId, "HUNTER_SHOOT", room.g3.userId).statusCode)
            .isEqualTo(HttpStatus.OK)
        assertThat(alive(gameId, room.g3.userId)).isFalse()
        assertThat(subPhase(gameId)).isEqualTo(DaySubPhase.BADGE_HANDOVER.name)

        // New sheriff handover finishes the day.
        assertThat(action(room.g3.token, gameId, "BADGE_PASS", room.g4.userId).statusCode)
            .isEqualTo(HttpStatus.OK)
        assertThat(subPhase(gameId)).isEqualTo(DaySubPhase.RESULT_REVEALED.name)
    }

    @Test
    fun `night-death hunter shot that clears the last wolf ends the game`() {
        val room = setupRoom("HNS9")
        val gameId = openDay2(room)
        saveNight(gameId, wolfTarget = room.g1.userId) // hunter dies

        reveal(room, gameId)

        // Hunter shoots the only werewolf (g2) → villagers win.
        assertThat(action(room.g1.token, gameId, "HUNTER_SHOOT", room.g2.userId).statusCode)
            .isEqualTo(HttpStatus.OK)

        val game = gameRepository.findById(gameId).orElseThrow()
        assertThat(game.phase).isEqualTo(GamePhase.GAME_OVER)
        assertThat(game.winner).isEqualTo(WinnerSide.VILLAGER)
    }

    @Test
    fun `a double fire is rejected once the hunter has already shot`() {
        val room = setupRoom("HNS10")
        val gameId = openDay2(room)
        saveNight(gameId, wolfTarget = room.g1.userId)
        reveal(room, gameId)

        assertThat(action(room.g1.token, gameId, "HUNTER_SHOOT", room.g4.userId).statusCode)
            .isEqualTo(HttpStatus.OK)
        // The pending shot is used up → second shot rejected.
        assertThat(action(room.g1.token, gameId, "HUNTER_SHOOT", room.g5.userId).statusCode)
            .isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(alive(gameId, room.g5.userId)).isTrue()
    }

    @Test
    fun `only the wolf-killed hunter may fire - other players are rejected`() {
        val room = setupRoom("HNS11")
        val gameId = openDay2(room)
        saveNight(gameId, wolfTarget = room.g1.userId)
        reveal(room, gameId)

        // Host (a villager, not the hunter) cannot shoot.
        assertThat(action(room.host.token, gameId, "HUNTER_SHOOT", room.g4.userId).statusCode)
            .isEqualTo(HttpStatus.BAD_REQUEST)
        // g3 (the seer) cannot shoot either.
        assertThat(action(room.g3.token, gameId, "HUNTER_SHOOT", room.g4.userId).statusCode)
            .isEqualTo(HttpStatus.BAD_REQUEST)
        // The real hunter still can.
        assertThat(action(room.g1.token, gameId, "HUNTER_SHOOT", room.g4.userId).statusCode)
            .isEqualTo(HttpStatus.OK)
    }

    @Test
    fun `night-death hunter cannot shoot an already-dead target`() {
        val room = setupRoom("HNS12")
        val gameId = openDay2(room)
        // Wolves kill the hunter (g1); witch poisons g4 — both are dead at reveal.
        saveNight(gameId, wolfTarget = room.g1.userId, poisonTarget = room.g4.userId)
        reveal(room, gameId)

        // g4 is already dead (poison) → the shot is rejected; the shot stays open.
        assertThat(action(room.g1.token, gameId, "HUNTER_SHOOT", room.g4.userId).statusCode)
            .isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(canShoot(room.g1, gameId)).isTrue()
    }

    @Test
    fun `night-death hunter shoot requires a target`() {
        val room = setupRoom("HNS13")
        val gameId = openDay2(room)
        saveNight(gameId, wolfTarget = room.g1.userId)
        reveal(room, gameId)

        assertThat(action(room.g1.token, gameId, "HUNTER_SHOOT", null).statusCode)
            .isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(canShoot(room.g1, gameId)).isTrue()
    }

    @Test
    fun `hunter pass during the sheriff handover changes nothing public`() {
        val room = setupRoom("HNS14")
        val gameId = openDay2(room)
        setSheriff(gameId, room.g3.userId)
        // Wolves kill the hunter (g1); witch poisons the sheriff (g3).
        saveNight(gameId, wolfTarget = room.g1.userId, poisonTarget = room.g3.userId)

        reveal(room, gameId)
        assertThat(subPhase(gameId)).isEqualTo(DaySubPhase.BADGE_HANDOVER.name)

        assertThat(action(room.g1.token, gameId, "HUNTER_PASS").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(subPhase(gameId)).isEqualTo(DaySubPhase.BADGE_HANDOVER.name)
        assertThat(canShoot(room.g1, gameId)).isFalse()

        // Sheriff destroys the badge → RESULT_REVEALED.
        assertThat(action(room.g3.token, gameId, "BADGE_DESTROY").statusCode).isEqualTo(HttpStatus.OK)
        assertThat(subPhase(gameId)).isEqualTo(DaySubPhase.RESULT_REVEALED.name)
    }
}
