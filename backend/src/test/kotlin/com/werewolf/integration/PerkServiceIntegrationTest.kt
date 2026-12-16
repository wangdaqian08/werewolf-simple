package com.werewolf.integration

import com.werewolf.model.*
import com.werewolf.repository.*
import com.werewolf.service.InsufficientCreditsException
import com.werewolf.service.PERK_NIGHT1_CHECK_IMMUNITY
import com.werewolf.service.PERK_NIGHT1_IMMUNITY
import com.werewolf.service.NIGHT1_PERK_CODES
import com.werewolf.service.PERK_NIGHT1_KNIFE_IMMUNITY
import com.werewolf.service.PERK_NIGHT1_POISON_IMMUNITY
import com.werewolf.service.PerkNotFoundException
import com.werewolf.service.PerkService
import com.werewolf.service.RoomService
import com.werewolf.service.PerkSettlementService
import com.werewolf.service.PerkTakenException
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

/**
 * Perk activation lifecycle on the real H2 schema: FCFS exclusivity (incl.
 * under concurrency via the pessimistic room lock), charge/refund wallet
 * consistency, VOID on wolf assignment, trigger recording mid-game, and the
 * game-end settlement that decides CONSUMED vs REFUNDED.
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

    @org.junit.jupiter.api.AfterEach
    fun restoreFirstNightPerks() {
        originalPerks.forEach { (code, orig) -> if (orig != null) perkRepository.save(orig) else perkRepository.deleteById(code) }
        originalPerks.clear()
    }

    private fun activeCodes(roomId: Int, userId: String) =
        perkActivationRepository.findByRoomIdAndStatus(roomId, PerkActivationStatus.ACTIVE)
            .filter { it.userId == userId }.map { it.perkCode }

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
    fun `activate charges the wallet and is visible as ACTIVE`() {
        ensurePerk()
        val host = newUser("h")
        val roomId = newRoom(host)
        fund(host, 100)

        perkService.activate(host, roomId, PERK_NIGHT1_IMMUNITY)

        assertThat(walletService.balance(host)).isEqualTo(70)
        val active = perkActivationRepository.findByRoomIdAndStatus(roomId, PerkActivationStatus.ACTIVE)
        assertThat(active).hasSize(1)
        assertThat(active.first().userId).isEqualTo(host)
        // Ledger row links back to the activation
        val tx = creditTransactionRepository.findTop20ByUserIdOrderByCreatedAtDesc(host).first()
        assertThat(tx.type).isEqualTo(CreditTxType.PERK_SPEND)
        assertThat(tx.amount).isEqualTo(-30)
        assertThat(tx.perkActivationId).isEqualTo(active.first().id)
    }

    @Test
    fun `second activation of the same perk is rejected (FCFS)`() {
        ensurePerk()
        val host = newUser("h")
        val guest = newUser("g")
        val roomId = newRoom(host)
        join(roomId, guest)
        fund(host, 100)
        fund(guest, 100)

        perkService.activate(host, roomId, PERK_NIGHT1_IMMUNITY)
        assertThatThrownBy { perkService.activate(guest, roomId, PERK_NIGHT1_IMMUNITY) }
            .isInstanceOf(PerkTakenException::class.java)
        // Loser is not charged
        assertThat(walletService.balance(guest)).isEqualTo(100)
    }

    @Test
    fun `insufficient credits rejects and leaves no activation`() {
        ensurePerk()
        val host = newUser("h")
        val roomId = newRoom(host)
        fund(host, 10) // perk costs 30

        assertThatThrownBy { perkService.activate(host, roomId, PERK_NIGHT1_IMMUNITY) }
            .isInstanceOf(InsufficientCreditsException::class.java)
        assertThat(walletService.balance(host)).isEqualTo(10)
        assertThat(perkActivationRepository.findByRoomIdAndStatus(roomId, PerkActivationStatus.ACTIVE)).isEmpty()
    }

    @Test
    fun `perks disabled in room config rejects activation`() {
        ensurePerk()
        val host = newUser("h")
        val roomId = newRoom(host, perksAllowed = false)
        fund(host, 100)

        assertThatThrownBy { perkService.activate(host, roomId, PERK_NIGHT1_IMMUNITY) }
            .isInstanceOf(PerksDisabledException::class.java)
    }

    @Test
    fun `withdraw refunds the full price`() {
        ensurePerk()
        val host = newUser("h")
        val roomId = newRoom(host)
        fund(host, 100)

        perkService.activate(host, roomId, PERK_NIGHT1_IMMUNITY)
        perkService.withdraw(host, roomId, PERK_NIGHT1_IMMUNITY)

        assertThat(walletService.balance(host)).isEqualTo(100)
        assertThat(perkActivationRepository.findByRoomIdAndStatus(roomId, PerkActivationStatus.ACTIVE)).isEmpty()
        // After withdraw the perk is free again for someone else
        perkService.activate(host, roomId, PERK_NIGHT1_IMMUNITY)
        assertThat(walletService.balance(host)).isEqualTo(70)
    }

    @Test
    fun `onGameStart binds gameId and VOIDs a wolf holder, settlement refunds at game end`() {
        ensurePerk()
        val host = newUser("h")
        val roomId = newRoom(host)
        fund(host, 100)
        perkService.activate(host, roomId, PERK_NIGHT1_IMMUNITY)

        val gameId = 999_000 + seq
        perkService.onGameStart(
            roomId, gameId,
            listOf(GamePlayer(gameId = gameId, userId = host, seatIndex = 0, role = PlayerRole.WEREWOLF)),
        )

        val activation = perkActivationRepository.findByGameId(gameId).single()
        assertThat(activation.status).isEqualTo(PerkActivationStatus.VOID)
        assertThat(walletService.balance(host)).isEqualTo(70) // not refunded yet — wolf identity would leak
        assertThat(perkService.night1Immunity(gameId).knife).isEmpty()

        // Game-end settlement refunds the inapplicable (wolf-dealt) activation.
        perkSettlementService.settleForGame(gameId, cancelled = false)
        val settled = perkActivationRepository.findByGameId(gameId).single()
        assertThat(settled.status).isEqualTo(PerkActivationStatus.REFUNDED)
        assertThat(settled.settledAt).isNotNull()
        assertThat(walletService.balance(host)).isEqualTo(100)
        // Exactly one REFUND ledger row, linked back to the activation.
        val refunds = creditTransactionRepository.findTop20ByUserIdOrderByCreatedAtDesc(host)
            .filter { it.type == CreditTxType.REFUND }
        assertThat(refunds).hasSize(1)
        assertThat(refunds.single().amount).isEqualTo(30)
        assertThat(refunds.single().perkActivationId).isEqualTo(settled.id)
    }

    @Test
    fun `buying a second first-night perk switches`() {
        ensureFirstNightPerks()
        val host = newUser("h")
        val roomId = newRoom(host)
        fund(host, 100)

        perkService.activate(host, roomId, PERK_NIGHT1_POISON_IMMUNITY)
        perkService.activate(host, roomId, PERK_NIGHT1_KNIFE_IMMUNITY)

        assertThat(activeCodes(roomId, host)).containsExactly(PERK_NIGHT1_KNIFE_IMMUNITY)
        val poison = perkActivationRepository.findAll()
            .single { it.roomId == roomId && it.perkCode == PERK_NIGHT1_POISON_IMMUNITY }
        assertThat(poison.status).isEqualTo(PerkActivationStatus.REFUNDED)
        assertThat(walletService.balance(host)).isEqualTo(70)
        val txs = creditTransactionRepository.findTop20ByUserIdOrderByCreatedAtDesc(host)
        val knife = perkActivationRepository.findAll().single { it.roomId == roomId && it.perkCode == PERK_NIGHT1_KNIFE_IMMUNITY }
        assertThat(txs.filter { it.type == CreditTxType.REFUND }.map { it.perkActivationId }).containsExactly(poison.id)
        assertThat(txs.filter { it.type == CreditTxType.PERK_SPEND && it.perkActivationId == knife.id }).hasSize(1)
    }

    @Test
    fun `a switch without enough coins keeps the old perk`() {
        ensureFirstNightPerks()
        val host = newUser("h")
        val roomId = newRoom(host)
        fund(host, 25)
        perkService.activate(host, roomId, PERK_NIGHT1_POISON_IMMUNITY)

        assertThatThrownBy { perkService.activate(host, roomId, PERK_NIGHT1_KNIFE_IMMUNITY) }
            .isInstanceOf(InsufficientCreditsException::class.java)

        assertThat(activeCodes(roomId, host)).containsExactly(PERK_NIGHT1_POISON_IMMUNITY)
        assertThat(walletService.balance(host)).isEqualTo(5)
        assertThat(perkActivationRepository.findAll().filter { it.roomId == roomId }).hasSize(1)
    }

    @Test
    fun `a switch to a perk another player holds keeps the old perk`() {
        ensureFirstNightPerks()
        val a = newUser("a")
        val b = newUser("b")
        val roomId = newRoom(a)
        join(roomId, b)
        fund(a, 100)
        fund(b, 100)
        perkService.activate(b, roomId, PERK_NIGHT1_KNIFE_IMMUNITY)
        perkService.activate(a, roomId, PERK_NIGHT1_POISON_IMMUNITY)

        assertThatThrownBy { perkService.activate(a, roomId, PERK_NIGHT1_KNIFE_IMMUNITY) }
            .isInstanceOf(PerkTakenException::class.java)

        assertThat(activeCodes(roomId, a)).containsExactly(PERK_NIGHT1_POISON_IMMUNITY)
        assertThat(walletService.balance(a)).isEqualTo(80)
    }

    @Test
    fun `two players may hold different first-night perks`() {
        ensureFirstNightPerks()
        val a = newUser("a")
        val b = newUser("b")
        val roomId = newRoom(a)
        join(roomId, b)
        fund(a, 100)
        fund(b, 100)

        perkService.activate(a, roomId, PERK_NIGHT1_KNIFE_IMMUNITY)
        perkService.activate(b, roomId, PERK_NIGHT1_POISON_IMMUNITY)

        assertThat(activeCodes(roomId, a)).containsExactly(PERK_NIGHT1_KNIFE_IMMUNITY)
        assertThat(activeCodes(roomId, b)).containsExactly(PERK_NIGHT1_POISON_IMMUNITY)
    }

    @Test
    fun `a wolf holder of each first-night perk is voided at the deal`() {
        ensureFirstNightPerks()
        val users = listOf(newUser("w1"), newUser("w2"), newUser("w3"))
        val roomId = newRoom(users[0])
        users.drop(1).forEach { join(roomId, it) }
        users.forEach { fund(it, 100) }
        listOf(PERK_NIGHT1_IMMUNITY, PERK_NIGHT1_KNIFE_IMMUNITY, PERK_NIGHT1_POISON_IMMUNITY)
            .forEachIndexed { i, code -> perkService.activate(users[i], roomId, code) }

        val gameId = 999_800 + seq
        perkService.onGameStart(
            roomId, gameId,
            users.mapIndexed { i, u -> GamePlayer(gameId = gameId, userId = u, seatIndex = i, role = PlayerRole.WEREWOLF) },
        )

        assertThat(perkActivationRepository.findByGameId(gameId).map { it.status })
            .containsExactly(PerkActivationStatus.VOID, PerkActivationStatus.VOID, PerkActivationStatus.VOID)
    }

    @Test
    fun `onGameStart VOIDs a WHITE_WOLF_KING holder like any wolf`() {
        ensurePerk()
        val host = newUser("k")
        val roomId = newRoom(host)
        fund(host, 100)
        perkService.activate(host, roomId, PERK_NIGHT1_IMMUNITY)

        val gameId = 999_500 + seq
        perkService.onGameStart(
            roomId, gameId,
            listOf(GamePlayer(gameId = gameId, userId = host, seatIndex = 0, role = PlayerRole.WHITE_WOLF_KING)),
        )

        assertThat(perkActivationRepository.findByGameId(gameId).single().status).isEqualTo(PerkActivationStatus.VOID)
    }

    @Test
    fun `non-wolf holder stays ACTIVE mid-game, trigger marks triggeredAt, settlement consumes without refund`() {
        ensurePerk()
        val host = newUser("h")
        val roomId = newRoom(host)
        fund(host, 100)
        perkService.activate(host, roomId, PERK_NIGHT1_IMMUNITY)

        val gameId = 998_000 + seq
        perkService.onGameStart(
            roomId, gameId,
            listOf(GamePlayer(gameId = gameId, userId = host, seatIndex = 0, role = PlayerRole.SEER)),
        )
        assertThat(perkService.night1Immunity(gameId).knife).containsExactly(host)

        // Decisive save on night 1: trigger is recorded, status stays ACTIVE
        // (still in the immune set so kill-list re-computations stay consistent).
        perkService.markNight1Triggered(gameId, setOf(host))
        val triggered = perkActivationRepository.findByGameId(gameId).single()
        assertThat(triggered.status).isEqualTo(PerkActivationStatus.ACTIVE)
        assertThat(triggered.triggeredAt).isNotNull()
        assertThat(perkService.night1Immunity(gameId).knife).containsExactly(host)

        // Game-end settlement: triggered → CONSUMED, credits kept, no refund row.
        perkSettlementService.settleForGame(gameId, cancelled = false)
        val settled = perkActivationRepository.findByGameId(gameId).single()
        assertThat(settled.status).isEqualTo(PerkActivationStatus.CONSUMED)
        assertThat(settled.settledAt).isNotNull()
        assertThat(walletService.balance(host)).isEqualTo(70)
        assertThat(
            creditTransactionRepository.findTop20ByUserIdOrderByCreatedAtDesc(host)
                .filter { it.type == CreditTxType.REFUND },
        ).isEmpty()
        // Still reported immune after settlement (CONSUMED stays in the set).
        assertThat(perkService.night1Immunity(gameId).knife).containsExactly(host)
    }

    @Test
    fun `onGameStart never resurrects a withdrawn activation`() {
        ensurePerk()
        val host = newUser("h")
        val roomId = newRoom(host)
        fund(host, 100)
        perkService.activate(host, roomId, PERK_NIGHT1_IMMUNITY)
        val activationId = perkActivationRepository
            .findByRoomIdAndStatus(roomId, PerkActivationStatus.ACTIVE)
            .single().id ?: error("activation not persisted")

        // Withdraw refunds and terminates the row (models the audit race:
        // a withdraw committing between onGameStart's read and its commit).
        perkService.withdraw(host, roomId, PERK_NIGHT1_IMMUNITY)
        assertThat(walletService.balance(host)).isEqualTo(100)

        val gameId = 997_000 + seq
        perkService.onGameStart(
            roomId, gameId,
            listOf(GamePlayer(gameId = gameId, userId = host, seatIndex = 0, role = PlayerRole.SEER)),
        )

        // The conditional bind must not touch the REFUNDED row.
        val row = perkActivationRepository.findById(activationId).orElseThrow()
        assertThat(row.status).isEqualTo(PerkActivationStatus.REFUNDED)
        assertThat(row.gameId).isNull()
        assertThat(walletService.balance(host)).isEqualTo(100)

        // Nothing got bound, so game-end settlement finds nothing to refund.
        perkSettlementService.settleForGame(gameId, cancelled = false)
        assertThat(walletService.balance(host)).isEqualTo(100)
        assertThat(
            creditTransactionRepository.findTop20ByUserIdOrderByCreatedAtDesc(host)
                .filter { it.type == CreditTxType.REFUND },
        ).hasSize(1) // only the withdraw refund — never a second one
    }

    @Test
    fun `withdraw after game start is rejected - stays ACTIVE and bound, no refund`() {
        ensurePerk()
        val host = newUser("h")
        val roomId = newRoom(host)
        fund(host, 100)
        perkService.activate(host, roomId, PERK_NIGHT1_IMMUNITY)

        val gameId = 996_000 + seq
        perkService.onGameStart(
            roomId, gameId,
            listOf(GamePlayer(gameId = gameId, userId = host, seatIndex = 0, role = PlayerRole.SEER)),
        )
        // GameService.startGame flips the room out of WAITING in the same tx.
        val room = roomRepository.findById(roomId).orElseThrow()
        room.status = RoomStatus.IN_GAME
        roomRepository.save(room)

        assertThatThrownBy { perkService.withdraw(host, roomId, PERK_NIGHT1_IMMUNITY) }
            .isInstanceOf(RoomNotOpenException::class.java)

        val row = perkActivationRepository.findByGameId(gameId).single()
        assertThat(row.status).isEqualTo(PerkActivationStatus.ACTIVE)
        assertThat(row.gameId).isEqualTo(gameId)
        assertThat(walletService.balance(host)).isEqualTo(70) // still charged
        assertThat(
            creditTransactionRepository.findTop20ByUserIdOrderByCreatedAtDesc(host)
                .filter { it.type == CreditTxType.REFUND },
        ).isEmpty()
    }

    @Test
    fun `refundActiveForUser never touches a game-bound activation`() {
        ensurePerk()
        val host = newUser("h")
        val roomId = newRoom(host)
        fund(host, 100)
        perkService.activate(host, roomId, PERK_NIGHT1_IMMUNITY)

        val gameId = 994_000 + seq
        perkService.onGameStart(
            roomId, gameId,
            listOf(GamePlayer(gameId = gameId, userId = host, seatIndex = 0, role = PlayerRole.SEER)),
        )

        // Models the kick/sweep refund path firing after a concurrent game
        // start bound the row (both read the room as WAITING before the start
        // committed): bound rows belong to game-end settlement — a mid-game
        // refund here would both strip the paid immunity from the kill
        // computation and race the settle paths.
        perkService.refundActiveForUser(roomId, host)

        val row = perkActivationRepository.findByGameId(gameId).single()
        assertThat(row.status).isEqualTo(PerkActivationStatus.ACTIVE)
        assertThat(row.gameId).isEqualTo(gameId)
        assertThat(walletService.balance(host)).isEqualTo(70) // still charged
        assertThat(
            creditTransactionRepository.findTop20ByUserIdOrderByCreatedAtDesc(host)
                .filter { it.type == CreditTxType.REFUND },
        ).isEmpty()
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

        perkService.refundActiveForUser(roomId, a)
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
        perkService.refundActiveForUser(roomId, a)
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
        perkService.activate(host, roomId, PERK_NIGHT1_IMMUNITY)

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
    fun `concurrent activations - exactly one wins, loser is not charged`() {
        ensurePerk()
        val a = newUser("a")
        val b = newUser("b")
        val roomId = newRoom(a)
        join(roomId, b)
        fund(a, 100)
        fund(b, 100)

        val pool = Executors.newFixedThreadPool(2)
        val start = CountDownLatch(1)
        val wins = AtomicInteger(0)
        val rejections = AtomicInteger(0)
        listOf(a, b).forEach { userId ->
            pool.submit {
                start.await()
                try {
                    perkService.activate(userId, roomId, PERK_NIGHT1_IMMUNITY)
                    wins.incrementAndGet()
                } catch (e: PerkTakenException) {
                    rejections.incrementAndGet()
                }
            }
        }
        start.countDown()
        pool.shutdown()
        assertThat(pool.awaitTermination(20, TimeUnit.SECONDS)).isTrue()

        assertThat(wins.get()).isEqualTo(1)
        assertThat(rejections.get()).isEqualTo(1)
        assertThat(perkActivationRepository.findByRoomIdAndStatus(roomId, PerkActivationStatus.ACTIVE)).hasSize(1)
        // Exactly one wallet was debited
        assertThat(walletService.balance(a) + walletService.balance(b)).isEqualTo(170)
    }

    @Test
    fun `wolf-dealt role-pick WOLF is not voided and is marked triggered`() {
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
        assertThat(rows.getValue(PERK_NIGHT1_IMMUNITY).status).isEqualTo(PerkActivationStatus.VOID)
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
        assertThat(perkService.myRolePick(gameId, a)).isEqualTo(mapOf("choice" to "GOD", "tookEffect" to false, "price" to 20))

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
    fun `catalog lists the first-night perks in a fixed order`() {
        ensureFirstNightPerks()
        assertThat(
            perkService.catalog().map { it["perkCode"] as String }
                .filter { it in NIGHT1_PERK_CODES || it == PERK_NIGHT1_CHECK_IMMUNITY },
        ).containsExactly(
            PERK_NIGHT1_IMMUNITY, PERK_NIGHT1_KNIFE_IMMUNITY, PERK_NIGHT1_POISON_IMMUNITY, PERK_NIGHT1_CHECK_IMMUNITY,
        )
    }

    @Test
    fun `check immunity is held together with knife immunity`() {
        ensureFirstNightPerks()
        val host = newUser("h")
        val roomId = newRoom(host)
        fund(host, 100)
        perkService.activate(host, roomId, PERK_NIGHT1_KNIFE_IMMUNITY)
        perkService.activate(host, roomId, PERK_NIGHT1_CHECK_IMMUNITY)
        assertThat(activeCodes(roomId, host)).containsExactlyInAnyOrder(PERK_NIGHT1_KNIFE_IMMUNITY, PERK_NIGHT1_CHECK_IMMUNITY)
        assertThat(walletService.balance(host)).isEqualTo(50)
    }

    @Test
    fun `check immunity is one per room`() {
        ensureFirstNightPerks()
        val a = newUser("a"); val b = newUser("b")
        val roomId = newRoom(a); join(roomId, b)
        fund(a, 100); fund(b, 100)
        perkService.activate(a, roomId, PERK_NIGHT1_CHECK_IMMUNITY)
        assertThatThrownBy { perkService.activate(b, roomId, PERK_NIGHT1_CHECK_IMMUNITY) }
            .isInstanceOf(PerkTakenException::class.java)
    }

    private fun dealCheck(holderRole: PlayerRole, otherRoles: List<PlayerRole>): PerkActivation {
        ensureFirstNightPerks()
        val host = newUser("h")
        val roomId = newRoom(host)
        fund(host, 100)
        perkService.activate(host, roomId, PERK_NIGHT1_CHECK_IMMUNITY)
        val gameId = 8_000_000 + (System.nanoTime() % 1_000_000).toInt()
        val players = listOf(GamePlayer(gameId = gameId, userId = host, seatIndex = 0, role = holderRole)) +
            otherRoles.mapIndexed { i, r -> GamePlayer(gameId = gameId, userId = newUser("o"), seatIndex = i + 1, role = r) }
        perkService.onGameStart(roomId, gameId, players)
        return perkActivationRepository.findByGameId(gameId).single()
    }

    @Test
    fun `onGameStart stamps check immunity when another player is the seer`() {
        val v = dealCheck(PlayerRole.VILLAGER, listOf(PlayerRole.SEER, PlayerRole.WEREWOLF))
        assertThat(v.triggeredAt).isNotNull()
        assertThat(v.status).isEqualTo(PerkActivationStatus.ACTIVE)
        val w = dealCheck(PlayerRole.WEREWOLF, listOf(PlayerRole.SEER))
        assertThat(w.triggeredAt).isNotNull()
        assertThat(w.status).isEqualTo(PerkActivationStatus.ACTIVE)
    }

    @Test
    fun `onGameStart does not stamp check immunity without another seer`() {
        assertThat(dealCheck(PlayerRole.VILLAGER, listOf(PlayerRole.WITCH)).triggeredAt).isNull()
        assertThat(dealCheck(PlayerRole.SEER, listOf(PlayerRole.VILLAGER)).triggeredAt).isNull()
    }

    @Test
    fun `night1CheckImmune lists a bound holder of any role, and not a holder who withdrew before the game`() {
        val wolf = dealCheck(PlayerRole.WEREWOLF, listOf(PlayerRole.SEER))
        val gid = wolf.gameId ?: error("not bound")
        assertThat(perkService.night1CheckImmune(gid)).containsExactly(wolf.userId)

        ensureFirstNightPerks()
        val host = newUser("h")
        val roomId = newRoom(host)
        fund(host, 100)
        perkService.activate(host, roomId, PERK_NIGHT1_CHECK_IMMUNITY)
        perkService.withdraw(host, roomId, PERK_NIGHT1_CHECK_IMMUNITY)
        val gid2 = 8_500_000 + (System.nanoTime() % 1_000_000).toInt()
        perkService.onGameStart(roomId, gid2, listOf(GamePlayer(gameId = gid2, userId = host, seatIndex = 0, role = PlayerRole.WEREWOLF)))
        assertThat(perkService.night1CheckImmune(gid2)).isEmpty()
    }

    @Test
    fun `generic activate and withdraw reject a role-pick code`() {
        ensureRolePickPerks()
        val a = newUser("a")
        val roomId = newRoom(a)
        fund(a, 100)
        assertThatThrownBy { perkService.activate(a, roomId, "ROLE_PICK_WOLF") }
            .isInstanceOf(PerkNotFoundException::class.java)
        assertThatThrownBy { perkService.withdraw(a, roomId, "ROLE_PICK_WOLF") }
            .isInstanceOf(PerkNotFoundException::class.java)
        assertThat(walletService.balance(a)).isEqualTo(100)
    }

    @Test
    fun `room DTO omits role picks`() {
        ensurePerk(); ensureRolePickPerks()
        val a = newUser("a")
        val b = newUser("b")
        val roomId = newRoom(a)
        join(roomId, b)
        pick(roomId, b, "ROLE_PICK_WOLF")
        pick(roomId, a, PERK_NIGHT1_IMMUNITY)

        assertThat(roomService.getRoom(roomId).perkActivations.map { it.perkCode })
            .containsExactly(PERK_NIGHT1_IMMUNITY)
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

        assertThat(perkService.myRolePick(gameId, a))
            .isEqualTo(mapOf("choice" to "GOD", "tookEffect" to true, "price" to 20))
        assertThat(perkService.myRolePick(gameId, b)).isNull()
    }
}
