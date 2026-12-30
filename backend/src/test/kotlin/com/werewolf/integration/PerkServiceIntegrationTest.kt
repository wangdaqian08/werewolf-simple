package com.werewolf.integration

import com.werewolf.model.*
import com.werewolf.repository.*
import com.werewolf.service.InsufficientCreditsException
import com.werewolf.service.PERK_NIGHT1_CHECK_IMMUNITY
import com.werewolf.service.PERK_NIGHT1_IMMUNITY
import com.werewolf.service.NIGHT1_PERK_CODES
import com.werewolf.service.PERK_NIGHT1_KNIFE_IMMUNITY
import com.werewolf.service.PERK_NIGHT1_POISON_IMMUNITY
import com.werewolf.service.PERK_VOTE_INSIGHT
import com.werewolf.service.PerkNotFoundException
import com.werewolf.service.PerkService
import com.werewolf.service.RoomService
import com.werewolf.service.PerkSettlementService
import com.werewolf.service.PerkChoiceException
import com.werewolf.service.PerkNotOwnedException
import com.werewolf.service.PerksDisabledException
import com.werewolf.service.RoomNotOpenException
import com.werewolf.service.WalletService
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles
import org.springframework.transaction.support.TransactionTemplate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * Perk cards on the real H2 schema: a card is bought once (OWNED), chosen for a
 * room (ACTIVE), bound and drawn at the game start (the losers of the draw are
 * VOID), and at game end used up (CONSUMED) or given back (RETURNED + a new
 * OWNED row). No path pays coins back for a card; role picks keep their refunds.
 */
@SpringBootTest
@ActiveProfiles("test")
class PerkServiceIntegrationTest {

    @Autowired lateinit var perkService: PerkService
    @Autowired lateinit var roomService: RoomService
    @Autowired lateinit var perkSettlementService: PerkSettlementService
    @Autowired lateinit var walletService: WalletService
    @Autowired lateinit var perkRepository: PerkRepository
    @Autowired lateinit var perkActivationRepository: PerkActivationRepository
    @Autowired lateinit var userRepository: UserRepository
    @Autowired lateinit var roomRepository: RoomRepository
    @Autowired lateinit var roomPlayerRepository: RoomPlayerRepository
    @Autowired lateinit var creditTransactionRepository: CreditTransactionRepository
    @Autowired lateinit var transactionTemplate: TransactionTemplate

    private var seq = 0

    /** Flyway is disabled on H2 — seed the perk row the migration would insert. */
    private fun ensurePerk(): Perk =
        perkRepository.findById(PERK_NIGHT1_IMMUNITY).orElseGet {
            perkRepository.save(
                Perk(
                    perkCode = PERK_NIGHT1_IMMUNITY,
                    name = "First Night Immunity",
                    description = "test perk",
                    priceCredits = 30,
                ),
            )
        }

    private val originalPerks = mutableMapOf<String, Perk?>()

    /** The DB is shared with other specs that seed these codes at other prices: force ours, restore after. */
    private fun ensureFirstNightPerks() {
        ensurePerk()
        mapOf(PERK_NIGHT1_KNIFE_IMMUNITY to 30, PERK_NIGHT1_POISON_IMMUNITY to 20, PERK_NIGHT1_CHECK_IMMUNITY to 20).forEach { (code, price) ->
            originalPerks.putIfAbsent(code, perkRepository.findById(code).orElse(null))
            perkRepository.save(Perk(perkCode = code, name = code, description = "test", priceCredits = price))
        }
    }

    /** 本局VIP at 150 (the shared DB may hold it at another price); restored after. */
    private fun ensureVip(): Int {
        originalPerks.putIfAbsent(PERK_VOTE_INSIGHT, perkRepository.findById(PERK_VOTE_INSIGHT).orElse(null))
        return perkRepository.save(Perk(perkCode = PERK_VOTE_INSIGHT, name = "本局VIP", description = "test", priceCredits = 150)).priceCredits
    }

    @org.junit.jupiter.api.AfterEach
    fun restoreFirstNightPerks() {
        originalPerks.forEach { (code, orig) -> if (orig != null) perkRepository.save(orig) else perkRepository.deleteById(code) }
        originalPerks.clear()
    }

    private fun activeCodes(roomId: Int, userId: String) =
        perkActivationRepository.findByRoomIdAndStatus(roomId, PerkActivationStatus.ACTIVE)
            .filter { it.userId == userId }.map { it.perkCode }

    private fun owned(userId: String) = perkService.inventory(userId, null).owned

    /** Buy each card, then choose them all for [roomId]. */
    private fun use(userId: String, roomId: Int, vararg codes: String) {
        codes.forEach { perkService.buy(userId, roomId, it, java.util.UUID.randomUUID().toString()) }
        perkService.choose(userId, roomId, codes.toList())
    }

    private fun start(roomId: Int, gameId: Int, vararg players: Pair<String, PlayerRole>, random: Random = Random.Default) =
        perkService.onGameStart(
            roomId, gameId,
            players.mapIndexed { i, (u, r) -> GamePlayer(gameId = gameId, userId = u, seatIndex = i, role = r) },
            random,
        )

    private fun refunds(userId: String) =
        creditTransactionRepository.findTop20ByUserIdOrderByCreatedAtDesc(userId).filter { it.type == CreditTxType.REFUND }

    private fun ensureRolePickPerks() {
        listOf("ROLE_PICK_WOLF", "ROLE_PICK_GOD", "ROLE_PICK_VILLAGER").forEach { code ->
            if (perkRepository.findById(code).isEmpty)
                perkRepository.save(Perk(perkCode = code, name = code, description = "test", priceCredits = 20))
        }
    }

    /** Role-pick purchase is Task 3's endpoint; here we seed the row directly. */
    private fun pick(roomId: Int, userId: String, code: String) =
        perkActivationRepository.save(PerkActivation(roomId = roomId, userId = userId, perkCode = code, pricePaid = 20))

    private fun newUser(prefix: String): String {
        val id = "guest:$prefix-${++seq}-${System.nanoTime()}"
        userRepository.save(User(userId = id, nickname = prefix))
        return id
    }

    private fun newRoom(hostId: String, perksAllowed: Boolean = true): Int {
        val room = roomRepository.save(
            Room(
                roomCode = (100..999).random().toString(),
                hostUserId = hostId,
                totalPlayers = 6,
                config = GameConfig(perksAllowed = perksAllowed),
            ),
        )
        val roomId = room.roomId ?: error("room not persisted")
        roomPlayerRepository.save(RoomPlayer(roomId = roomId, userId = hostId, host = true))
        return roomId
    }

    private fun join(roomId: Int, userId: String) {
        roomPlayerRepository.save(RoomPlayer(roomId = roomId, userId = userId))
    }

    private fun fund(userId: String, amount: Int) {
        walletService.credit(userId, amount, CreditTxType.GAME_REWARD, note = "test-seed")
    }

    @Test
    fun `buy charges the wallet and adds an owned card`() {
        ensurePerk()
        val host = newUser("h")
        val roomId = newRoom(host)
        fund(host, 100)

        perkService.buy(host, roomId, PERK_NIGHT1_IMMUNITY, java.util.UUID.randomUUID().toString())

        assertThat(walletService.balance(host)).isEqualTo(70)
        assertThat(owned(host)).isEqualTo(mapOf(PERK_NIGHT1_IMMUNITY to 1))
        val card = perkActivationRepository.findAll().single { it.userId == host }
        assertThat(card.status).isEqualTo(PerkActivationStatus.OWNED)
        assertThat(card.roomId).isNull()
        val tx = creditTransactionRepository.findTop20ByUserIdOrderByCreatedAtDesc(host).first()
        assertThat(tx.type).isEqualTo(CreditTxType.PERK_SPEND)
        assertThat(tx.amount).isEqualTo(-30)
        assertThat(tx.perkActivationId).isEqualTo(card.id)
    }

    @Test
    fun `buying a card the player already has adds another and refunds nothing`() {
        ensureFirstNightPerks()
        val host = newUser("h")
        val roomId = newRoom(host)
        fund(host, 100)

        perkService.buy(host, roomId, PERK_NIGHT1_POISON_IMMUNITY, java.util.UUID.randomUUID().toString())
        perkService.buy(host, roomId, PERK_NIGHT1_POISON_IMMUNITY, java.util.UUID.randomUUID().toString())
        perkService.buy(host, roomId, PERK_NIGHT1_KNIFE_IMMUNITY, java.util.UUID.randomUUID().toString())

        assertThat(owned(host)).isEqualTo(mapOf(PERK_NIGHT1_POISON_IMMUNITY to 2, PERK_NIGHT1_KNIFE_IMMUNITY to 1))
        assertThat(walletService.balance(host)).isEqualTo(30)
        assertThat(refunds(host)).isEmpty()
    }

    @Test
    fun `buy with too few credits adds no card and charges nothing`() {
        ensurePerk()
        val host = newUser("h")
        val roomId = newRoom(host)
        fund(host, 10) // perk costs 30

        assertThatThrownBy { perkService.buy(host, roomId, PERK_NIGHT1_IMMUNITY, java.util.UUID.randomUUID().toString()) }
            .isInstanceOf(InsufficientCreditsException::class.java)
        assertThat(walletService.balance(host)).isEqualTo(10)
        assertThat(perkActivationRepository.findAll().filter { it.userId == host }).isEmpty()
    }

    @Test
    fun `two buys at the same moment give two cards and two charges`() {
        ensurePerk()
        val host = newUser("h")
        val roomId = newRoom(host)
        fund(host, 100)

        val pool = Executors.newFixedThreadPool(2)
        val go = CountDownLatch(1)
        repeat(2) { pool.submit { go.await(); perkService.buy(host, roomId, PERK_NIGHT1_IMMUNITY, java.util.UUID.randomUUID().toString()) } }
        go.countDown()
        pool.shutdown()
        assertThat(pool.awaitTermination(20, TimeUnit.SECONDS)).isTrue()

        assertThat(owned(host)).isEqualTo(mapOf(PERK_NIGHT1_IMMUNITY to 2))
        assertThat(walletService.balance(host)).isEqualTo(40)
    }

    @Test
    fun `two buys with one request id at the same moment give one card and one charge`() {
        ensurePerk()
        val host = newUser("h")
        val roomId = newRoom(host)
        fund(host, 100)

        val pool = Executors.newFixedThreadPool(2)
        val go = CountDownLatch(1)
        repeat(2) { pool.submit { go.await(); perkService.buy(host, roomId, PERK_NIGHT1_IMMUNITY, "same-id") } }
        go.countDown()
        pool.shutdown()
        assertThat(pool.awaitTermination(20, TimeUnit.SECONDS)).isTrue()

        assertThat(owned(host)).isEqualTo(mapOf(PERK_NIGHT1_IMMUNITY to 1))
        assertThat(walletService.balance(host)).isEqualTo(70)
    }

    @Test
    fun `the resend of a buy that went through is answered as that buy even after the game started`() {
        ensurePerk()
        val host = newUser("h")
        val roomId = newRoom(host)
        fund(host, 100)
        perkService.buy(host, roomId, PERK_NIGHT1_IMMUNITY, "lost-answer") // went through; its answer was lost
        val room = roomRepository.findById(roomId).orElseThrow()
        room.status = RoomStatus.IN_GAME
        roomRepository.save(room)

        perkService.buy(host, roomId, PERK_NIGHT1_IMMUNITY, "lost-answer") // the resend: no refusal

        assertThat(owned(host)).isEqualTo(mapOf(PERK_NIGHT1_IMMUNITY to 1))
        assertThat(walletService.balance(host)).isEqualTo(70)
    }

    @Test
    fun `a room with perks off refuses buy and choose`() {
        ensurePerk()
        val host = newUser("h")
        val open = newRoom(host)
        fund(host, 100)
        perkService.buy(host, open, PERK_NIGHT1_IMMUNITY, java.util.UUID.randomUUID().toString())
        val closed = newRoom(host, perksAllowed = false)

        assertThatThrownBy { perkService.buy(host, closed, PERK_NIGHT1_IMMUNITY, java.util.UUID.randomUUID().toString()) }
            .isInstanceOf(PerksDisabledException::class.java)
        assertThatThrownBy { perkService.choose(host, closed, listOf(PERK_NIGHT1_IMMUNITY)) }
            .isInstanceOf(PerksDisabledException::class.java)
        assertThat(walletService.balance(host)).isEqualTo(70)
        assertThat(owned(host)).isEqualTo(mapOf(PERK_NIGHT1_IMMUNITY to 1))
    }

    @Test
    fun `buy and choose after the game start are refused`() {
        ensurePerk()
        val host = newUser("h")
        val roomId = newRoom(host)
        fund(host, 100)
        perkService.buy(host, roomId, PERK_NIGHT1_IMMUNITY, java.util.UUID.randomUUID().toString())
        val room = roomRepository.findById(roomId).orElseThrow()
        room.status = RoomStatus.IN_GAME
        roomRepository.save(room)

        assertThatThrownBy { perkService.buy(host, roomId, PERK_NIGHT1_IMMUNITY, java.util.UUID.randomUUID().toString()) }
            .isInstanceOf(RoomNotOpenException::class.java)
        assertThatThrownBy { perkService.choose(host, roomId, listOf(PERK_NIGHT1_IMMUNITY)) }
            .isInstanceOf(RoomNotOpenException::class.java)
        assertThat(walletService.balance(host)).isEqualTo(70)
    }

    @Test
    fun `buy and choose refuse role-pick codes`() {
        ensureRolePickPerks()
        val a = newUser("a")
        val roomId = newRoom(a)
        fund(a, 100)
        assertThatThrownBy { perkService.buy(a, roomId, "ROLE_PICK_WOLF", java.util.UUID.randomUUID().toString()) }.isInstanceOf(PerkNotFoundException::class.java)
        assertThatThrownBy { perkService.choose(a, roomId, listOf("ROLE_PICK_WOLF")) }.isInstanceOf(PerkNotFoundException::class.java)
        assertThat(walletService.balance(a)).isEqualTo(100)
    }

    // ── 本局VIP as a kept card (owner 2026-12-20) ──

    @Test
    fun `本局VIP card - bought in the room, chosen with a first-night card and 免查`() {
        ensureFirstNightPerks()
        ensureVip()
        val a = newUser("a")
        val roomId = newRoom(a)
        fund(a, listOf(PERK_NIGHT1_IMMUNITY, PERK_NIGHT1_CHECK_IMMUNITY, PERK_VOTE_INSIGHT).sumOf { perkRepository.findById(it).orElseThrow().priceCredits })

        use(a, roomId, PERK_NIGHT1_IMMUNITY, PERK_NIGHT1_CHECK_IMMUNITY, PERK_VOTE_INSIGHT)

        assertThat(walletService.balance(a)).isEqualTo(0)
        assertThat(activeCodes(roomId, a)).containsExactlyInAnyOrder(PERK_NIGHT1_IMMUNITY, PERK_NIGHT1_CHECK_IMMUNITY, PERK_VOTE_INSIGHT)
        assertThat(perkService.inventory(a, roomId).chosen).contains(PERK_VOTE_INSIGHT)
    }

    @Test
    fun `本局VIP cards - every holder keeps it at the deal, no draw`() {
        val price = ensureVip()
        val users = listOf(newUser("a"), newUser("b"), newUser("c"))
        val roomId = newRoom(users[0])
        users.drop(1).forEach { join(roomId, it) }
        users.forEach { fund(it, price); use(it, roomId, PERK_VOTE_INSIGHT) }

        val gameId = 990_500 + seq
        start(roomId, gameId, *users.map { it to PlayerRole.VILLAGER }.toTypedArray(), random = Random(7))

        val rows = perkActivationRepository.findByGameId(gameId)
        assertThat(rows.map { it.userId }).containsExactlyInAnyOrderElementsOf(users)
        assertThat(rows).allMatch { it.status == PerkActivationStatus.ACTIVE && it.triggeredAt != null }
    }

    @Test
    fun `本局VIP card - used up when the game ends, even if never used`() {
        val price = ensureVip()
        val a = newUser("a")
        val roomId = newRoom(a)
        fund(a, price)
        use(a, roomId, PERK_VOTE_INSIGHT)
        val gameId = 990_700 + seq
        start(roomId, gameId, a to PlayerRole.WEREWOLF)

        perkSettlementService.settleForGame(gameId, cancelled = false)

        assertThat(perkActivationRepository.findByGameId(gameId).single().status).isEqualTo(PerkActivationStatus.CONSUMED)
        assertThat(owned(a)).isEmpty()
        assertThat(refunds(a)).isEmpty()
    }

    @Test
    fun `本局VIP card - a cancelled game gives the card back and pays no coins`() {
        val price = ensureVip()
        val a = newUser("a")
        val roomId = newRoom(a)
        fund(a, price)
        use(a, roomId, PERK_VOTE_INSIGHT)
        val gameId = 990_900 + seq
        start(roomId, gameId, a to PlayerRole.SEER)

        perkSettlementService.settleForGame(gameId, cancelled = true)

        assertThat(perkActivationRepository.findByGameId(gameId).single().status).isEqualTo(PerkActivationStatus.RETURNED)
        assertThat(owned(a)).isEqualTo(mapOf(PERK_VOTE_INSIGHT to 1))
        assertThat(walletService.balance(a)).isEqualTo(0)
        assertThat(refunds(a)).isEmpty()
    }

    @Test
    fun `choosing a card the player does not own is refused and chooses nothing`() {
        ensureFirstNightPerks()
        val host = newUser("h")
        val roomId = newRoom(host)
        fund(host, 100)
        perkService.buy(host, roomId, PERK_NIGHT1_CHECK_IMMUNITY, java.util.UUID.randomUUID().toString())

        assertThatThrownBy { perkService.choose(host, roomId, listOf(PERK_NIGHT1_KNIFE_IMMUNITY, PERK_NIGHT1_CHECK_IMMUNITY)) }
            .isInstanceOf(PerkNotOwnedException::class.java)
        assertThat(activeCodes(roomId, host)).isEmpty()
        assertThat(owned(host)).isEqualTo(mapOf(PERK_NIGHT1_CHECK_IMMUNITY to 1))
    }

    @Test
    fun `choosing two first-night cards is refused`() {
        ensureFirstNightPerks()
        val host = newUser("h")
        val roomId = newRoom(host)
        fund(host, 100)
        perkService.buy(host, roomId, PERK_NIGHT1_KNIFE_IMMUNITY, java.util.UUID.randomUUID().toString())
        perkService.buy(host, roomId, PERK_NIGHT1_POISON_IMMUNITY, java.util.UUID.randomUUID().toString())

        assertThatThrownBy { perkService.choose(host, roomId, listOf(PERK_NIGHT1_KNIFE_IMMUNITY, PERK_NIGHT1_POISON_IMMUNITY)) }
            .isInstanceOf(PerkChoiceException::class.java)
        assertThat(activeCodes(roomId, host)).isEmpty()
    }

    @Test
    fun `a first-night card is chosen together with check immunity`() {
        ensureFirstNightPerks()
        val host = newUser("h")
        val roomId = newRoom(host)
        fund(host, 100)
        use(host, roomId, PERK_NIGHT1_KNIFE_IMMUNITY, PERK_NIGHT1_CHECK_IMMUNITY)

        assertThat(activeCodes(roomId, host)).containsExactlyInAnyOrder(PERK_NIGHT1_KNIFE_IMMUNITY, PERK_NIGHT1_CHECK_IMMUNITY)
        assertThat(owned(host)).isEmpty()
        assertThat(walletService.balance(host)).isEqualTo(50)
    }

    @Test
    fun `choosing again puts the earlier card back`() {
        ensureFirstNightPerks()
        val host = newUser("h")
        val roomId = newRoom(host)
        fund(host, 100)
        perkService.buy(host, roomId, PERK_NIGHT1_KNIFE_IMMUNITY, java.util.UUID.randomUUID().toString())
        perkService.buy(host, roomId, PERK_NIGHT1_POISON_IMMUNITY, java.util.UUID.randomUUID().toString())

        perkService.choose(host, roomId, listOf(PERK_NIGHT1_KNIFE_IMMUNITY))
        perkService.choose(host, roomId, listOf(PERK_NIGHT1_POISON_IMMUNITY))
        assertThat(activeCodes(roomId, host)).containsExactly(PERK_NIGHT1_POISON_IMMUNITY)
        assertThat(owned(host)).isEqualTo(mapOf(PERK_NIGHT1_KNIFE_IMMUNITY to 1))

        perkService.choose(host, roomId, emptyList())
        assertThat(activeCodes(roomId, host)).isEmpty()
        assertThat(owned(host)).isEqualTo(mapOf(PERK_NIGHT1_KNIFE_IMMUNITY to 1, PERK_NIGHT1_POISON_IMMUNITY to 1))
        assertThat(walletService.balance(host)).isEqualTo(50)
        assertThat(refunds(host)).isEmpty()
    }

    @Test
    fun `two choices at the same moment leave at most one first-night card chosen`() {
        ensureFirstNightPerks()
        val host = newUser("h")
        val roomId = newRoom(host)
        fund(host, 100)
        perkService.buy(host, roomId, PERK_NIGHT1_KNIFE_IMMUNITY, java.util.UUID.randomUUID().toString())
        perkService.buy(host, roomId, PERK_NIGHT1_POISON_IMMUNITY, java.util.UUID.randomUUID().toString())

        val pool = Executors.newFixedThreadPool(2)
        val go = CountDownLatch(1)
        listOf(PERK_NIGHT1_KNIFE_IMMUNITY, PERK_NIGHT1_POISON_IMMUNITY).forEach { code ->
            pool.submit { go.await(); perkService.choose(host, roomId, listOf(code)) }
        }
        go.countDown()
        pool.shutdown()
        assertThat(pool.awaitTermination(20, TimeUnit.SECONDS)).isTrue()

        assertThat(activeCodes(roomId, host)).hasSize(1)
        assertThat(owned(host).values.sum()).isEqualTo(1)
    }

    @Test
    fun `inventory counts owned cards and lists the choice in this room`() {
        ensureFirstNightPerks()
        val host = newUser("h")
        val roomId = newRoom(host)
        fund(host, 200)
        perkService.buy(host, roomId, PERK_NIGHT1_POISON_IMMUNITY, java.util.UUID.randomUUID().toString())
        perkService.buy(host, roomId, PERK_NIGHT1_POISON_IMMUNITY, java.util.UUID.randomUUID().toString())
        perkService.buy(host, roomId, PERK_NIGHT1_CHECK_IMMUNITY, java.util.UUID.randomUUID().toString())
        perkService.choose(host, roomId, listOf(PERK_NIGHT1_POISON_IMMUNITY))

        val inv = perkService.inventory(host, roomId)
        assertThat(inv.owned).isEqualTo(mapOf(PERK_NIGHT1_POISON_IMMUNITY to 1, PERK_NIGHT1_CHECK_IMMUNITY to 1))
        assertThat(inv.chosen).containsExactly(PERK_NIGHT1_POISON_IMMUNITY)
        assertThat(perkService.inventory(host, null).chosen).isEmpty()
    }

    @Test
    fun `the room view names no card holder`() {
        ensurePerk()
        val a = newUser("a")
        val b = newUser("b")
        val roomId = newRoom(a)
        join(roomId, b)
        fund(a, 100)
        use(a, roomId, PERK_NIGHT1_IMMUNITY)

        // A data class prints every field: no card code and no holder anywhere in the room view.
        assertThat(roomService.getRoom(roomId).toString()).doesNotContain(PERK_NIGHT1_IMMUNITY).doesNotContain("perkActivations")
    }

    @Test
    fun `leaving the room puts the chosen card back without coins`() {
        ensurePerk()
        val a = newUser("a")
        val b = newUser("b")
        val roomId = newRoom(a)
        join(roomId, b)
        fund(b, 100)
        use(b, roomId, PERK_NIGHT1_IMMUNITY)

        roomService.leaveRoom(b, roomId)

        assertThat(activeCodes(roomId, b)).isEmpty()
        assertThat(owned(b)).isEqualTo(mapOf(PERK_NIGHT1_IMMUNITY to 1))
        assertThat(walletService.balance(b)).isEqualTo(70)
        assertThat(refunds(b)).isEmpty()
    }

    @Test
    fun `a card the game start bound is not put back by a late leave`() {
        ensurePerk()
        val host = newUser("h")
        val roomId = newRoom(host)
        fund(host, 100)
        use(host, roomId, PERK_NIGHT1_IMMUNITY)
        // A kick or leave reads the chosen card before the game start binds it ...
        val staleRead = perkActivationRepository.findByRoomIdAndStatus(roomId, PerkActivationStatus.ACTIVE).single()
        val gameId = 994_000 + seq
        start(roomId, gameId, host to PlayerRole.SEER)

        // ... and its put-back runs after the bind: the gate must refuse it.
        perkService.releaseForUser(roomId, host)
        transactionTemplate.executeWithoutResult { perkActivationRepository.returnIfUnbound(staleRead.id ?: error("no id")) }

        val row = perkActivationRepository.findByGameId(gameId).single()
        assertThat(row.status).isEqualTo(PerkActivationStatus.ACTIVE)
        assertThat(owned(host)).isEmpty()
        assertThat(perkService.night1Immunity(gameId).knife).containsExactly(host)
    }

    @Test
    fun `a wolf's card stays live at the deal`() {
        ensureFirstNightPerks()
        val users = listOf(newUser("w1"), newUser("w2"), newUser("w3"))
        val roomId = newRoom(users[0])
        users.drop(1).forEach { join(roomId, it) }
        users.forEach { fund(it, 100) }
        listOf(PERK_NIGHT1_IMMUNITY, PERK_NIGHT1_KNIFE_IMMUNITY, PERK_NIGHT1_POISON_IMMUNITY)
            .forEachIndexed { i, code -> use(users[i], roomId, code) }

        val gameId = 999_800 + seq
        start(roomId, gameId, users[0] to PlayerRole.WEREWOLF, users[1] to PlayerRole.WHITE_WOLF_KING, users[2] to PlayerRole.WEREWOLF)

        assertThat(perkActivationRepository.findByGameId(gameId).map { it.status }).containsOnly(PerkActivationStatus.ACTIVE)
        val immunity = perkService.night1Immunity(gameId)
        assertThat(immunity.knife).containsExactlyInAnyOrder(users[0], users[1])
        assertThat(immunity.poison).containsExactlyInAnyOrder(users[0], users[2])
    }

    @Test
    fun `several players chose the same card - one is drawn, the others get it back at game end`() {
        ensureFirstNightPerks()
        val users = listOf(newUser("a"), newUser("b"), newUser("c"))
        val roomId = newRoom(users[0])
        users.drop(1).forEach { join(roomId, it) }
        users.forEach { fund(it, 100); use(it, roomId, PERK_NIGHT1_KNIFE_IMMUNITY) }

        val gameId = 990_000 + seq
        start(roomId, gameId, *users.map { it to PlayerRole.VILLAGER }.toTypedArray(), random = Random(7))

        val rows = perkActivationRepository.findByGameId(gameId)
        assertThat(rows).hasSize(3)
        val winner = rows.single { it.status == PerkActivationStatus.ACTIVE }.userId
        assertThat(rows.filter { it.status == PerkActivationStatus.VOID }).hasSize(2)
        assertThat(perkService.night1Immunity(gameId).knife).containsExactly(winner)

        perkSettlementService.settleForGame(gameId, cancelled = false)
        users.forEach { assertThat(owned(it)).isEqualTo(mapOf(PERK_NIGHT1_KNIFE_IMMUNITY to 1)) }
        users.forEach { assertThat(walletService.balance(it)).isEqualTo(70) }
    }

    // ── Draw by role: a card that can never help its holder's role stays out of the draw (owner 2026-12-19) ──

    private fun statusOf(gameId: Int, userId: String) =
        perkActivationRepository.findByGameId(gameId).single { it.userId == userId }.status

    @Test
    fun `the witch and a villager chose 免毒 - the villager always holds it, the witch's card is VOID and comes back`() {
        ensureFirstNightPerks()
        (1..8).forEach { n ->
            val witch = newUser("wi"); val villager = newUser("vi")
            val roomId = newRoom(witch); join(roomId, villager)
            listOf(witch, villager).forEach { fund(it, 100); use(it, roomId, PERK_NIGHT1_POISON_IMMUNITY) }
            val gameId = 970_000 + seq * 20 + n
            start(roomId, gameId, witch to PlayerRole.WITCH, villager to PlayerRole.VILLAGER, random = Random(n))

            assertThat(statusOf(gameId, villager)).isEqualTo(PerkActivationStatus.ACTIVE)
            assertThat(statusOf(gameId, witch)).isEqualTo(PerkActivationStatus.VOID)
            assertThat(perkService.night1Immunity(gameId).poison).containsExactly(villager)

            perkSettlementService.settleForGame(gameId, cancelled = false)
            assertThat(owned(witch)).isEqualTo(mapOf(PERK_NIGHT1_POISON_IMMUNITY to 1))
            assertThat(walletService.balance(witch)).isEqualTo(80)
        }
    }

    @Test
    fun `only the seer chose 免查 - VOID, it comes back, and the seer's check is unaffected`() {
        val card = dealCheck(PlayerRole.SEER, listOf(PlayerRole.WEREWOLF))
        val gameId = card.gameId ?: error("not bound")
        assertThat(card.status).isEqualTo(PerkActivationStatus.VOID)
        assertThat(perkService.night1CheckImmune(gameId)).isEmpty()
        assertThat(perkService.myActivations(card.userId, gameId).single()["status"]).isEqualTo("ACTIVE")

        perkSettlementService.settleForGame(gameId, cancelled = false)
        assertThat(statusOf(gameId, card.userId)).isEqualTo(PerkActivationStatus.VOID)
        assertThat(owned(card.userId)).isEqualTo(mapOf(PERK_NIGHT1_CHECK_IMMUNITY to 1))
        assertThat(walletService.balance(card.userId)).isEqualTo(80)
    }

    @Test
    fun `狼美人 alone with 免刀 - VOID`() {
        ensureFirstNightPerks()
        val beauty = newUser("wb")
        val roomId = newRoom(beauty)
        fund(beauty, 100); use(beauty, roomId, PERK_NIGHT1_KNIFE_IMMUNITY)
        val gameId = 975_000 + seq
        start(roomId, gameId, beauty to PlayerRole.WOLF_BEAUTY)
        assertThat(statusOf(gameId, beauty)).isEqualTo(PerkActivationStatus.VOID)
        assertThat(perkService.night1Immunity(gameId).knife).isEmpty()
    }

    @Test
    fun `免死 on the witch stays in the draw`() {
        ensureFirstNightPerks()
        val witch = newUser("wi")
        val roomId = newRoom(witch)
        fund(witch, 100); use(witch, roomId, PERK_NIGHT1_IMMUNITY)
        val gameId = 976_000 + seq
        start(roomId, gameId, witch to PlayerRole.WITCH)
        assertThat(statusOf(gameId, witch)).isEqualTo(PerkActivationStatus.ACTIVE)
        assertThat(perkService.night1Immunity(gameId).knife).containsExactly(witch)
    }

    @Test
    fun `the draw picks each player with some seed`() {
        ensureFirstNightPerks()
        val winners = (1..12).map { n ->
            val a = newUser("a"); val b = newUser("b")
            val roomId = newRoom(a); join(roomId, b)
            listOf(a, b).forEach { fund(it, 100); use(it, roomId, PERK_NIGHT1_CHECK_IMMUNITY) }
            val gameId = 980_000 + seq * 20 + n
            start(roomId, gameId, a to PlayerRole.VILLAGER, b to PlayerRole.VILLAGER, random = Random(n))
            val w = perkActivationRepository.findByGameId(gameId).single { it.status == PerkActivationStatus.ACTIVE }.userId
            if (w == a) "first" else "second"
        }
        assertThat(winners).contains("first", "second")
    }

    @Test
    fun `a player who lost the draw sees the card in use until the game ends`() {
        ensurePerk()
        val a = newUser("a")
        val b = newUser("b")
        val roomId = newRoom(a)
        join(roomId, b)
        listOf(a, b).forEach { fund(it, 100); use(it, roomId, PERK_NIGHT1_IMMUNITY) }
        val gameId = 989_000 + seq
        start(roomId, gameId, a to PlayerRole.VILLAGER, b to PlayerRole.VILLAGER)
        val loser = perkActivationRepository.findByGameId(gameId).single { it.status == PerkActivationStatus.VOID }.userId

        assertThat(perkService.myActivations(loser).map { it["status"] }).containsExactly("ACTIVE")

        perkSettlementService.settleForGame(gameId, cancelled = false)
        assertThat(perkService.myActivations(loser).map { it["status"] }).containsExactlyInAnyOrder("RETURNED", "OWNED")
    }

    @Test
    fun `a card that saved its holder is used up`() {
        ensurePerk()
        val host = newUser("h")
        val roomId = newRoom(host)
        fund(host, 100)
        use(host, roomId, PERK_NIGHT1_IMMUNITY)
        val gameId = 998_000 + seq
        start(roomId, gameId, host to PlayerRole.SEER)

        perkService.markNight1Triggered(gameId, setOf(host))
        perkSettlementService.settleForGame(gameId, cancelled = false)

        val row = perkActivationRepository.findByGameId(gameId).single()
        assertThat(row.status).isEqualTo(PerkActivationStatus.CONSUMED)
        assertThat(owned(host)).isEmpty()
        assertThat(walletService.balance(host)).isEqualTo(70)
        assertThat(refunds(host)).isEmpty()
        // Still reported immune after settlement (CONSUMED stays in the set).
        assertThat(perkService.night1Immunity(gameId).knife).containsExactly(host)
    }

    @Test
    fun `a card that had no effect comes back after the game, with no coins`() {
        ensurePerk()
        val host = newUser("h")
        val roomId = newRoom(host)
        fund(host, 100)
        use(host, roomId, PERK_NIGHT1_IMMUNITY)
        val gameId = 997_500 + seq
        start(roomId, gameId, host to PlayerRole.WEREWOLF)

        perkSettlementService.settleForGame(gameId, cancelled = false)

        val row = perkActivationRepository.findByGameId(gameId).single()
        assertThat(row.status).isEqualTo(PerkActivationStatus.RETURNED)
        assertThat(row.settledAt).isNotNull()
        val back = perkActivationRepository.findAll().single { it.userId == host && it.status == PerkActivationStatus.OWNED }
        assertThat(back.roomId).isNull()
        assertThat(back.gameId).isNull()
        assertThat(back.pricePaid).isEqualTo(0)
        assertThat(owned(host)).isEqualTo(mapOf(PERK_NIGHT1_IMMUNITY to 1))
        assertThat(walletService.balance(host)).isEqualTo(70)
        assertThat(refunds(host)).isEmpty()
    }

    @Test
    fun `a cancelled game gives the chosen card back and pays no coins`() {
        ensurePerk()
        val host = newUser("h")
        val roomId = newRoom(host)
        fund(host, 100)
        use(host, roomId, PERK_NIGHT1_IMMUNITY)
        val gameId = 997_700 + seq
        start(roomId, gameId, host to PlayerRole.SEER)
        perkService.markNight1Triggered(gameId, setOf(host))

        perkSettlementService.settleForGame(gameId, cancelled = true)

        assertThat(perkActivationRepository.findByGameId(gameId).single().status).isEqualTo(PerkActivationStatus.RETURNED)
        assertThat(owned(host)).isEqualTo(mapOf(PERK_NIGHT1_IMMUNITY to 1))
        assertThat(walletService.balance(host)).isEqualTo(70)
    }

    @Test
    fun `settlement twice gives the card back once`() {
        ensurePerk()
        val host = newUser("h")
        val roomId = newRoom(host)
        fund(host, 100)
        use(host, roomId, PERK_NIGHT1_IMMUNITY)
        val gameId = 997_900 + seq
        start(roomId, gameId, host to PlayerRole.VILLAGER)

        perkSettlementService.settleForGame(gameId, cancelled = false)
        perkSettlementService.settleForGame(gameId, cancelled = false)

        assertThat(owned(host)).isEqualTo(mapOf(PERK_NIGHT1_IMMUNITY to 1))
    }

    @Test
    fun `a card put back before the start is not bound`() {
        ensurePerk()
        val host = newUser("h")
        val roomId = newRoom(host)
        fund(host, 100)
        use(host, roomId, PERK_NIGHT1_IMMUNITY)
        perkService.choose(host, roomId, emptyList())

        val gameId = 997_000 + seq
        start(roomId, gameId, host to PlayerRole.SEER)

        assertThat(perkActivationRepository.findByGameId(gameId)).isEmpty()
        assertThat(owned(host)).isEqualTo(mapOf(PERK_NIGHT1_IMMUNITY to 1))
    }

    @Test
    fun `a pre-game refund that read the row before the game bound it pays nothing`() {
        // Audit #6, interleaving A: a kick/sweep reads the card unbound, the game start binds and
        // deals it, then the kick's refund UPDATE runs. The card was used: no refund.
        ensureRolePickPerks()
        val a = newUser("a")
        val roomId = newRoom(a)
        pick(roomId, a, "ROLE_PICK_WOLF")
        val staleRead = perkActivationRepository.findByRoomIdAndStatus(roomId, PerkActivationStatus.ACTIVE).single()
        val gameId = 893_000 + seq

        perkService.onGameStart(
            roomId, gameId,
            listOf(GamePlayer(gameId = gameId, userId = a, seatIndex = 0, role = PlayerRole.WEREWOLF)),
        )
        transactionTemplate.executeWithoutResult { perkService.refundActivation(staleRead) }

        val row = perkActivationRepository.findByGameId(gameId).single()
        assertThat(row.status).isEqualTo(PerkActivationStatus.ACTIVE)
        assertThat(row.triggeredAt).isNotNull()
        assertThat(walletService.balance(a)).isEqualTo(0)

        perkSettlementService.settleForGame(gameId, cancelled = false)
        assertThat(perkActivationRepository.findByGameId(gameId).single().status).isEqualTo(PerkActivationStatus.CONSUMED)
        assertThat(walletService.balance(a)).isEqualTo(0)
    }

    @Test
    fun `a card refunded before the bind is left out of the deal`() {
        // Interleaving B, kick commits first: the refund is legal and the deal must not see the card.
        ensureRolePickPerks()
        val a = newUser("a")
        val roomId = newRoom(a)
        pick(roomId, a, "ROLE_PICK_WOLF")

        perkService.releaseForUser(roomId, a)
        val gameId = 892_000 + seq
        assertThat(perkService.bindForDeal(roomId, gameId)).isEmpty()

        assertThat(perkActivationRepository.findByGameId(gameId)).isEmpty()
        assertThat(walletService.balance(a)).isEqualTo(20)
    }

    @Test
    fun `a card bound for the deal is not refunded by a late kick`() {
        // Interleaving B, game start binds first: the late kick/sweep refund pays nothing.
        ensureRolePickPerks()
        val a = newUser("a")
        val roomId = newRoom(a)
        pick(roomId, a, "ROLE_PICK_WOLF")
        val staleRead = perkActivationRepository.findByRoomIdAndStatus(roomId, PerkActivationStatus.ACTIVE).single()
        val gameId = 891_000 + seq

        assertThat(perkService.bindForDeal(roomId, gameId)).isEqualTo(mapOf(a to RolePickChoice.WOLF))
        perkService.releaseForUser(roomId, a)
        transactionTemplate.executeWithoutResult { perkService.refundActivation(staleRead) }

        val row = perkActivationRepository.findByGameId(gameId).single()
        assertThat(row.status).isEqualTo(PerkActivationStatus.ACTIVE)
        assertThat(row.gameId).isEqualTo(gameId)
        assertThat(walletService.balance(a)).isEqualTo(0)
    }

    @Test
    fun `markNight1Triggered is idempotent - second call keeps the first timestamp, one CONSUME, no refund`() {
        ensurePerk()
        val host = newUser("h")
        val roomId = newRoom(host)
        fund(host, 100)
        use(host, roomId, PERK_NIGHT1_IMMUNITY)

        val gameId = 995_000 + seq
        perkService.onGameStart(
            roomId, gameId,
            listOf(GamePlayer(gameId = gameId, userId = host, seatIndex = 0, role = PlayerRole.SEER)),
        )

        perkService.markNight1Triggered(gameId, setOf(host))
        val first = perkActivationRepository.findByGameId(gameId).single().triggeredAt
        assertThat(first).isNotNull()

        // Let CURRENT_TIMESTAMP move on so a buggy re-mark would be visible.
        Thread.sleep(50)
        perkService.markNight1Triggered(gameId, setOf(host))
        val second = perkActivationRepository.findByGameId(gameId).single().triggeredAt
        assertThat(second).isEqualTo(first)

        // Settlement still consumes exactly once with no refund row.
        perkSettlementService.settleForGame(gameId, cancelled = false)
        assertThat(perkActivationRepository.findByGameId(gameId).single().status)
            .isEqualTo(PerkActivationStatus.CONSUMED)
        assertThat(walletService.balance(host)).isEqualTo(70)
        assertThat(
            creditTransactionRepository.findTop20ByUserIdOrderByCreatedAtDesc(host)
                .filter { it.type == CreditTxType.REFUND },
        ).isEmpty()
    }

    @Test
    fun `wolf-dealt role-pick WOLF is marked triggered and a wolf card stays live`() {
        ensurePerk(); ensureRolePickPerks()
        val a = newUser("a")
        val roomId = newRoom(a)
        pick(roomId, a, "ROLE_PICK_WOLF")
        pick(roomId, a, PERK_NIGHT1_IMMUNITY)
        val gameId = 997_000 + seq

        perkService.onGameStart(
            roomId, gameId,
            listOf(GamePlayer(gameId = gameId, userId = a, seatIndex = 0, role = PlayerRole.WEREWOLF)),
        )

        val rows = perkActivationRepository.findByGameId(gameId).associateBy { it.perkCode }
        assertThat(rows.getValue("ROLE_PICK_WOLF").status).isEqualTo(PerkActivationStatus.ACTIVE)
        assertThat(rows.getValue("ROLE_PICK_WOLF").triggeredAt).isNotNull()
        assertThat(rows.getValue(PERK_NIGHT1_IMMUNITY).status).isEqualTo(PerkActivationStatus.ACTIVE)
    }

    @Test
    fun `role-pick that did not match is refunded at the deal, and game-end settlement does not refund it again`() {
        ensureRolePickPerks()
        val a = newUser("a")
        val roomId = newRoom(a)
        pick(roomId, a, "ROLE_PICK_GOD")
        val gameId = 896_000 + seq

        perkService.onGameStart(
            roomId, gameId,
            listOf(GamePlayer(gameId = gameId, userId = a, seatIndex = 0, role = PlayerRole.VILLAGER)),
        )

        val row = perkActivationRepository.findByGameId(gameId).single()
        assertThat(row.status).isEqualTo(PerkActivationStatus.REFUNDED)
        assertThat(row.triggeredAt).isNull()
        assertThat(walletService.balance(a)).isEqualTo(20)
        assertThat(perkService.myRolePick(gameId, a, listOf(PlayerRole.VILLAGER)))
            .isEqualTo(mapOf("choice" to "GOD", "tookEffect" to false, "noSeats" to true, "price" to 20))

        perkSettlementService.settleForGame(gameId, cancelled = true)
        assertThat(walletService.balance(a)).isEqualTo(20)
        assertThat(creditTransactionRepository.findAll().filter { it.userId == a && it.type == CreditTxType.REFUND })
            .hasSize(1)
    }

    @Test
    fun `at the deal only the missed role-pick is refunded, the hit card and other perks stay live`() {
        ensurePerk(); ensureRolePickPerks()
        val hit = newUser("hit")
        val miss = newUser("miss")
        val roomId = newRoom(hit)
        join(roomId, miss)
        pick(roomId, hit, "ROLE_PICK_WOLF")
        pick(roomId, miss, "ROLE_PICK_WOLF")
        pick(roomId, miss, PERK_NIGHT1_IMMUNITY)
        val gameId = 895_000 + seq

        perkService.onGameStart(
            roomId, gameId,
            listOf(
                GamePlayer(gameId = gameId, userId = hit, seatIndex = 0, role = PlayerRole.WEREWOLF),
                GamePlayer(gameId = gameId, userId = miss, seatIndex = 1, role = PlayerRole.VILLAGER),
            ),
        )

        val rows = perkActivationRepository.findByGameId(gameId).associateBy { it.userId to it.perkCode }
        assertThat(rows.getValue(hit to "ROLE_PICK_WOLF").status).isEqualTo(PerkActivationStatus.ACTIVE)
        assertThat(rows.getValue(miss to "ROLE_PICK_WOLF").status).isEqualTo(PerkActivationStatus.REFUNDED)
        assertThat(rows.getValue(miss to PERK_NIGHT1_IMMUNITY).status).isEqualTo(PerkActivationStatus.ACTIVE)
        assertThat(walletService.balance(hit)).isEqualTo(0)
        assertThat(walletService.balance(miss)).isEqualTo(20)
    }

    @Test
    fun `catalog excludes role-pick perks`() {
        ensurePerk(); ensureRolePickPerks()
        assertThat(perkService.catalog().map { it["perkCode"] as String }).noneMatch { it.startsWith("ROLE_PICK_") }
            .contains(PERK_NIGHT1_IMMUNITY)
    }

    @Test
    fun `catalog lists the cards in a fixed order, 本局VIP last`() {
        ensureFirstNightPerks()
        ensureVip()
        assertThat(
            perkService.catalog().map { it["perkCode"] as String }
                .filter { it in NIGHT1_PERK_CODES || it == PERK_NIGHT1_CHECK_IMMUNITY || it == PERK_VOTE_INSIGHT },
        ).containsExactly(
            PERK_NIGHT1_IMMUNITY, PERK_NIGHT1_KNIFE_IMMUNITY, PERK_NIGHT1_POISON_IMMUNITY, PERK_NIGHT1_CHECK_IMMUNITY, PERK_VOTE_INSIGHT,
        )
    }

    private fun dealCheck(holderRole: PlayerRole, otherRoles: List<PlayerRole>): PerkActivation {
        ensureFirstNightPerks()
        val host = newUser("h")
        val roomId = newRoom(host)
        fund(host, 100)
        use(host, roomId, PERK_NIGHT1_CHECK_IMMUNITY)
        val gameId = 8_000_000 + (System.nanoTime() % 1_000_000).toInt()
        val players = listOf(GamePlayer(gameId = gameId, userId = host, seatIndex = 0, role = holderRole)) +
            otherRoles.mapIndexed { i, r -> GamePlayer(gameId = gameId, userId = newUser("o"), seatIndex = i + 1, role = r) }
        perkService.onGameStart(roomId, gameId, players)
        return perkActivationRepository.findByGameId(gameId).single()
    }

    @Test
    fun `onGameStart does not stamp check immunity even with a seer - only a blocked check does`() {
        val v = dealCheck(PlayerRole.VILLAGER, listOf(PlayerRole.SEER, PlayerRole.WEREWOLF))
        assertThat(v.triggeredAt).isNull()
        assertThat(v.status).isEqualTo(PerkActivationStatus.ACTIVE)
        val w = dealCheck(PlayerRole.WEREWOLF, listOf(PlayerRole.SEER))
        assertThat(w.triggeredAt).isNull()
        assertThat(w.status).isEqualTo(PerkActivationStatus.ACTIVE)
    }

    @Test
    fun `onGameStart does not stamp check immunity without another seer`() {
        assertThat(dealCheck(PlayerRole.VILLAGER, listOf(PlayerRole.WITCH)).triggeredAt).isNull()
        assertThat(dealCheck(PlayerRole.SEER, listOf(PlayerRole.VILLAGER)).triggeredAt).isNull()
    }

    @Test
    fun `night1CheckImmune lists a bound holder of any role, and not a holder who put it back before the game`() {
        val wolf = dealCheck(PlayerRole.WEREWOLF, listOf(PlayerRole.SEER))
        val gid = wolf.gameId ?: error("not bound")
        assertThat(perkService.night1CheckImmune(gid)).containsExactly(wolf.userId)

        ensureFirstNightPerks()
        val host = newUser("h")
        val roomId = newRoom(host)
        fund(host, 100)
        use(host, roomId, PERK_NIGHT1_CHECK_IMMUNITY)
        perkService.choose(host, roomId, emptyList())
        val gid2 = 8_500_000 + (System.nanoTime() % 1_000_000).toInt()
        perkService.onGameStart(roomId, gid2, listOf(GamePlayer(gameId = gid2, userId = host, seatIndex = 0, role = PlayerRole.WEREWOLF)))
        assertThat(perkService.night1CheckImmune(gid2)).isEmpty()
    }

    @Test
    fun `liveRolePicks and myRolePick expose the caller's own pick only`() {
        ensureRolePickPerks()
        val a = newUser("a")
        val b = newUser("b")
        val roomId = newRoom(a)
        join(roomId, b)
        pick(roomId, a, "ROLE_PICK_GOD")
        assertThat(perkService.liveRolePicks(roomId)).isEqualTo(mapOf(a to RolePickChoice.GOD))

        val gameId = 895_000 + seq
        perkService.onGameStart(
            roomId, gameId,
            listOf(
                GamePlayer(gameId = gameId, userId = a, seatIndex = 0, role = PlayerRole.SEER),
                GamePlayer(gameId = gameId, userId = b, seatIndex = 1, role = PlayerRole.VILLAGER),
            ),
        )

        val dealt = listOf(PlayerRole.SEER, PlayerRole.VILLAGER)
        assertThat(perkService.myRolePick(gameId, a, dealt))
            .isEqualTo(mapOf("choice" to "GOD", "tookEffect" to true, "noSeats" to false, "price" to 20))
        assertThat(perkService.myRolePick(gameId, b, dealt)).isNull()
    }

    @Test
    fun `myRolePick tells a lost draw from a board with no such role`() {
        ensureRolePickPerks()
        val a = newUser("a")
        val b = newUser("b")
        val roomId = newRoom(a)
        join(roomId, b)
        pick(roomId, a, "ROLE_PICK_GOD")
        val gameId = 894_000 + seq
        // The board has a god, but the deal gave it to b: a lost the draw.
        val dealt = listOf(
            GamePlayer(gameId = gameId, userId = a, seatIndex = 0, role = PlayerRole.VILLAGER),
            GamePlayer(gameId = gameId, userId = b, seatIndex = 1, role = PlayerRole.SEER),
        )
        perkService.onGameStart(roomId, gameId, dealt)

        assertThat(perkService.myRolePick(gameId, a, dealt.map { it.role }))
            .isEqualTo(mapOf("choice" to "GOD", "tookEffect" to false, "noSeats" to false, "price" to 20))
    }
}
