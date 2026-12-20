package com.werewolf.integration

import com.werewolf.model.*
import com.werewolf.repository.*
import com.werewolf.service.GameNotesService
import com.werewolf.service.InsufficientCreditsException
import com.werewolf.service.NoteRejectedException
import com.werewolf.service.PERK_VOTE_INSIGHT
import com.werewolf.service.PerkService
import com.werewolf.service.PerkSettlementService
import com.werewolf.service.PerksDisabledException
import com.werewolf.service.ReviewForbiddenException
import com.werewolf.service.VoteInsightService
import com.werewolf.service.WalletService
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles

/** 本局VIP (VOTE_INSIGHT, bought in-game, public votes only) and the private notes, on the Hibernate-made test schema; the V50 index is added only by the Postgres tests. */
@SpringBootTest
@ActiveProfiles("test")
class VoteInsightServiceIntegrationTest {

    @Autowired lateinit var insight: VoteInsightService
    @Autowired lateinit var notes: GameNotesService
    @Autowired lateinit var perkService: PerkService
    @Autowired lateinit var roomService: com.werewolf.service.RoomService
    @Autowired lateinit var settlement: PerkSettlementService
    @Autowired lateinit var walletService: WalletService
    @Autowired lateinit var perkRepository: PerkRepository
    @Autowired lateinit var perkActivationRepository: PerkActivationRepository
    @Autowired lateinit var userRepository: UserRepository
    @Autowired lateinit var roomRepository: RoomRepository
    @Autowired lateinit var gameRepository: GameRepository
    @Autowired lateinit var gamePlayerRepository: GamePlayerRepository
    @Autowired lateinit var voteRepository: VoteRepository
    @Autowired lateinit var sheriffElectionRepository: SheriffElectionRepository
    @Autowired lateinit var roomPlayerRepository: RoomPlayerRepository
    @Autowired lateinit var jdbc: org.springframework.jdbc.core.JdbcTemplate
    @Autowired lateinit var ledger: CreditTransactionRepository
    @Autowired lateinit var actionLog: com.werewolf.service.ActionLogService

    private var original: Perk? = null
    private var price = 0
    private lateinit var me: String
    private lateinit var a: String
    private lateinit var b: String
    private var gameId = 0

    /** The DB is shared with other specs: seed the perk if absent, read the price, restore after. */
    @BeforeEach
    fun setUp() {
        original = perkRepository.findById(PERK_VOTE_INSIGHT).orElse(null)
        price = (original ?: perkRepository.save(Perk(PERK_VOTE_INSIGHT, "本局VIP", "test", 150))).priceCredits
        me = user("me"); a = user("a"); b = user("b")
        gameId = game(perksAllowed = true)
    }

    @AfterEach
    fun tearDown() {
        // The DB is shared: remove only this test's own rows, and the perk only if nothing else uses it.
        ledger.deleteAll(ledger.findAll().filter { it.userId == me })
        perkActivationRepository.deleteAll(perkActivationRepository.findAll().filter { it.userId == me })
        if (original == null && perkActivationRepository.findAll().none { it.perkCode == PERK_VOTE_INSIGHT })
            perkRepository.deleteById(PERK_VOTE_INSIGHT)
    }

    private fun user(prefix: String): String {
        val id = "guest:vi-$prefix-${System.nanoTime()}"
        userRepository.save(User(userId = id, nickname = prefix))
        return id
    }

    private fun game(perksAllowed: Boolean, dayNumber: Int = 2, phase: GamePhase = GamePhase.DAY_DISCUSSION): Int {
        val roomId = roomRepository.save(
            Room(roomCode = (100..999).random().toString(), hostUserId = me, totalPlayers = 6,
                config = GameConfig(perksAllowed = perksAllowed)),
        ).roomId ?: error("room not persisted")
        val id = gameRepository.save(Game(roomId = roomId, hostUserId = me, phase = phase, dayNumber = dayNumber))
            .gameId ?: error("game not persisted")
        listOf(me, a, b).forEachIndexed { i, u ->
            gamePlayerRepository.save(GamePlayer(gameId = id, userId = u, seatIndex = i, role = PlayerRole.VILLAGER))
        }
        return id
    }

    private fun vote(voter: String, target: String?, day: Int, context: VoteContext = VoteContext.ELIMINATION, game: Int = gameId) =
        voteRepository.save(Vote(gameId = game, voteContext = context, dayNumber = day, voterUserId = voter, targetUserId = target))

    private fun election(subPhase: ElectionSubPhase, game: Int = gameId) =
        sheriffElectionRepository.save(SheriffElection(gameId = game, subPhase = subPhase))

    private fun setDay(day: Int) {
        val g = gameRepository.findById(gameId).orElseThrow()
        g.dayNumber = day
        gameRepository.save(g)
    }

    /** A note written today, as the client sends it: with the day it was written on. */
    private fun note(target: String, text: String, day: Int = gameRepository.findById(gameId).orElseThrow().dayNumber) =
        notes.save(gameId, me, target, text, day)

    private fun fund(amount: Int) = walletService.credit(me, amount, CreditTxType.GAME_REWARD, note = "test-seed")

    @Test
    fun `before paying the view has the price and no votes`() {
        vote(a, me, day = 1)

        val view = insight.view(gameId, me)

        assertThat(view.available).isTrue()
        assertThat(view.unlocked).isFalse()
        assertThat(view.price).isEqualTo(price)
        assertThat(view.votes).isNull()
    }

    @Test
    fun `the locked view counts the public vote rounds and still carries no votes`() {
        election(ElectionSubPhase.RESULT)
        vote(b, me, day = 1, context = VoteContext.SHERIFF_ELECTION)
        vote(a, me, day = 1)
        vote(b, a, day = 1)
        vote(a, me, day = 2) // today's vote: not public, not counted

        val view = insight.view(gameId, me)

        assertThat(view.rounds).isEqualTo(2) // the sheriff election and the day-1 exile vote
        assertThat(view.votes).isNull()
    }

    @Test
    fun `unlock charges once and shows who voted for me on earlier days only`() {
        fund(price + 10)
        vote(a, me, day = 1)
        vote(b, a, day = 1)
        vote(a, me, day = 2) // today's vote: not public yet

        insight.unlock(gameId, me)
        insight.unlock(gameId, me) // second tap: no second charge

        assertThat(walletService.balance(me)).isEqualTo(10)
        val votes = insight.view(gameId, me).votes ?: error("votes missing")
        assertThat(votes[a]).containsExactly(com.werewolf.service.InsightVote(VoteContext.ELIMINATION, 1, me, true))
        assertThat(votes[b]).containsExactly(com.werewolf.service.InsightVote(VoteContext.ELIMINATION, 1, a, false))
    }

    @Test
    fun `a game that ended in the middle of a vote still hides that day's votes`() {
        // Guards the rule against an "ended game shows everything" exception coming back.
        fund(price)
        insight.unlock(gameId, me)
        vote(a, me, day = 2) // cast today, never revealed
        val g = gameRepository.findById(gameId).orElseThrow()
        g.endedAt = java.time.LocalDateTime.now()
        gameRepository.save(g)

        assertThat(insight.view(gameId, me).votes).isEmpty()
    }

    @Test
    fun `sheriff votes show once the election result was shown, with who each player voted for`() {
        fund(price)
        insight.unlock(gameId, me)
        election(ElectionSubPhase.RESULT)
        vote(a, b, day = 1, context = VoteContext.SHERIFF_ELECTION)
        vote(b, null, day = 1, context = VoteContext.SHERIFF_ELECTION) // abstained

        val votes = insight.view(gameId, me).votes ?: error("votes missing")
        assertThat(votes[a]).containsExactly(com.werewolf.service.InsightVote(VoteContext.SHERIFF_ELECTION, 1, b, false))
        assertThat(votes[b]).containsExactly(com.werewolf.service.InsightVote(VoteContext.SHERIFF_ELECTION, 1, null, false))
    }

    @Test
    fun `a player's votes come oldest first - sheriff election, then each day`() {
        fund(price)
        insight.unlock(gameId, me)
        setDay(3)
        vote(a, me, day = 2)
        vote(a, b, day = 1)
        election(ElectionSubPhase.RESULT)
        vote(a, me, day = 1, context = VoteContext.SHERIFF_ELECTION)

        val path = insight.view(gameId, me).votes?.get(a) ?: error("votes missing")
        assertThat(path.map { Triple(it.context, it.dayNumber, it.targetUserId) }).containsExactly(
            Triple(VoteContext.SHERIFF_ELECTION, 1, me), Triple(VoteContext.ELIMINATION, 1, b), Triple(VoteContext.ELIMINATION, 2, me),
        )
    }

    @Test
    fun `allies - who voted the same way most often, and an abstention matches no one`() {
        val c = user("c")
        gamePlayerRepository.save(GamePlayer(gameId = gameId, userId = c, seatIndex = 3, role = PlayerRole.VILLAGER))
        fund(price)
        insight.unlock(gameId, me)
        setDay(3)
        // day 1: a, b -> me; c -> a.   day 2: a, b -> c; c abstains; I vote c too.
        vote(a, me, day = 1); vote(b, me, day = 1); vote(c, a, day = 1)
        vote(a, c, day = 2); vote(b, c, day = 2); vote(c, null, day = 2); vote(me, c, day = 2)

        val allies = insight.view(gameId, me).allies ?: error("allies missing")
        assertThat(allies[a]).containsExactly(
            com.werewolf.service.InsightAlly(b, 2), com.werewolf.service.InsightAlly(me, 1),
        )
        assertThat(allies[c]).isNull() // never voted with anyone
        assertThat(allies).doesNotContainKey(me)
    }

    @Test
    fun `threats - who voted to exile me, most first, and a sheriff vote for me is not a threat`() {
        fund(price)
        insight.unlock(gameId, me)
        setDay(4)
        election(ElectionSubPhase.RESULT)
        vote(a, me, day = 1, context = VoteContext.SHERIFF_ELECTION)
        vote(b, me, day = 1); vote(b, me, day = 2); vote(a, me, day = 3)

        assertThat(insight.view(gameId, me).threats).containsExactly(
            com.werewolf.service.InsightThreat(b, 2), com.werewolf.service.InsightThreat(a, 1),
        )
    }

    @Test
    fun `the locked view carries no votes, allies or threats`() {
        vote(a, me, day = 1); vote(b, me, day = 1)

        val view = insight.view(gameId, me)

        assertThat(view.votes).isNull()
        assertThat(view.allies).isNull()
        assertThat(view.threats).isNull()
    }

    @Test
    fun `sheriff votes stay hidden while the election runs`() {
        val running = game(perksAllowed = true, dayNumber = 1, phase = GamePhase.SHERIFF_ELECTION)
        election(ElectionSubPhase.VOTING, running)
        fund(price)
        insight.unlock(running, me)
        vote(b, me, day = 1, context = VoteContext.SHERIFF_ELECTION, game = running)

        assertThat(insight.view(running, me).votes).isEmpty()
    }

    @Test
    fun `an election cut short in its vote never shows its votes, even in the day phase`() {
        // e.g. a wolf self-destructs during VOTING: the game moves on, the cast votes stay in the table
        election(ElectionSubPhase.VOTING)
        fund(price)
        insight.unlock(gameId, me)
        vote(b, me, day = 1, context = VoteContext.SHERIFF_ELECTION)

        assertThat(insight.view(gameId, me).votes).isEmpty()
    }

    @Test
    fun `the room perk buy sells 本局VIP as a card, not as this game's VIP`() {
        val roomId = roomRepository.save(
            Room(roomCode = (100..999).random().toString(), hostUserId = me, totalPlayers = 6, config = GameConfig()),
        ).roomId ?: error("room not persisted")
        roomPlayerRepository.save(RoomPlayer(roomId = roomId, userId = me, host = true))
        fund(price)

        perkService.buy(me, roomId, PERK_VOTE_INSIGHT, java.util.UUID.randomUUID().toString())

        assertThat(walletService.balance(me)).isEqualTo(0)
        assertThat(perkService.inventory(me, null).owned).isEqualTo(mapOf(PERK_VOTE_INSIGHT to 1))
        assertThat(insight.view(gameId, me).unlocked).isFalse() // a card is not chosen for any game yet
        assertThat(insight.isVip(gameRepository.findById(gameId).orElseThrow(), me)).isFalse()
    }

    /** The real path: buy a 本局VIP card in this game's room, choose it, and start the game. */
    private fun cardVip() {
        val roomId = gameRepository.findById(gameId).orElseThrow().roomId
        roomPlayerRepository.save(RoomPlayer(roomId = roomId, userId = me, host = true))
        fund(price)
        perkService.buy(me, roomId, PERK_VOTE_INSIGHT, java.util.UUID.randomUUID().toString())
        perkService.choose(me, roomId, listOf(PERK_VOTE_INSIGHT))
        perkService.onGameStart(roomId, gameId, gamePlayerRepository.findByGameId(gameId))
    }

    @Test
    fun `a 本局VIP card makes its holder this game's VIP with no payment in the game`() {
        cardVip()
        assertThat(walletService.balance(me)).isEqualTo(0)

        assertThat(insight.isVip(gameRepository.findById(gameId).orElseThrow(), me)).isTrue()
        assertThat(insight.view(gameId, me).unlocked).isTrue()
        insight.unlock(gameId, me) // already a VIP: no charge, no refusal for too few coins
        assertThat(walletService.balance(me)).isEqualTo(0)
    }

    @Test
    fun `a cancelled game gives a 本局VIP card back as a card, and an in-game purchase its coins`() {
        cardVip()
        val other = game(perksAllowed = true)
        fund(price)
        insight.unlock(other, me)
        assertThat(walletService.balance(me)).isEqualTo(0)

        settlement.settleForGame(gameId, cancelled = true)
        settlement.settleForGame(other, cancelled = true)

        assertThat(perkService.inventory(me, null).owned).isEqualTo(mapOf(PERK_VOTE_INSIGHT to 1))
        assertThat(walletService.balance(me)).isEqualTo(price) // only the in-game purchase is paid back
    }

    @Test
    fun `nothing is readable before the payment - a failed unlock leaves no row at any moment`() {
        fund(price - 1)
        runCatching { insight.unlock(gameId, me) }

        assertThat(perkActivationRepository.findByGameId(gameId)).isEmpty()
    }

    /**
     * The double-charge guard is a Postgres partial index that only V50 creates, and the test schema
     * is made by Hibernate. On Postgres (CI) this runs V50's own index statement; on H2 the tests skip.
     */
    private fun withProductionIndex() {
        val postgres = jdbc.execute(org.springframework.jdbc.core.ConnectionCallback { it.metaData.databaseProductName }) == "PostgreSQL"
        org.junit.jupiter.api.Assumptions.assumeTrue(postgres, "needs Postgres: partial unique index")
        val v50 = javaClass.getResource("/db/migration/V50__vote_insight_perk.sql")?.readText() ?: error("V50 not on the classpath")
        // the two guards of the purchase: one payment and one purchase row per player and game
        listOf("ux_one_vote_insight_per_player", "ux_one_vote_insight_spend")
            .forEach { index -> jdbc.execute(v50.split(";").single { index in it }) }
    }

    /** What a process that died right after the payment leaves behind: the ledger row, and no purchase row. */
    private fun payOnly(game: Int = gameId) {
        walletService.debit(me, price, CreditTxType.PERK_SPEND, game, note = PERK_VOTE_INSIGHT) ?: error("not funded")
    }

    @Test
    fun `the process died after the payment - the next view writes the purchase row and unlocks, with no second charge`() {
        fund(price)
        vote(a, me, day = 1)
        payOnly()
        assertThat(perkActivationRepository.findByGameId(gameId)).isEmpty()

        val view = insight.view(gameId, me)

        assertThat(view.unlocked).isTrue()
        assertThat(view.votes?.get(a)).hasSize(1)
        assertThat(walletService.balance(me)).isEqualTo(0)
        val row = perkActivationRepository.findByGameId(gameId).single()
        assertThat(row.pricePaid).isEqualTo(price)
        insight.unlock(gameId, me) // and a tap on unlock charges nothing more
        assertThat(walletService.balance(me)).isEqualTo(0)
    }

    @Test
    fun `VIP is the same fact as unlocked - paid, unpaid, refunded, row lost`() {
        val g = { id: Int -> gameRepository.findById(id).orElseThrow() }
        assertThat(insight.isVip(g(gameId), me)).isFalse().isEqualTo(insight.view(gameId, me).unlocked)

        fund(price * 3)
        insight.unlock(gameId, me)
        assertThat(insight.isVip(g(gameId), me)).isTrue().isEqualTo(insight.view(gameId, me).unlocked)
        assertThat(insight.isVip(g(gameId), a)).isFalse() // only the buyer

        settlement.settleForGame(gameId, cancelled = true)
        assertThat(insight.isVip(g(gameId), me)).isFalse().isEqualTo(insight.view(gameId, me).unlocked)

        // Paid, purchase row lost: a VIP, and the check writes nothing (it runs inside game actions).
        val lost = game(perksAllowed = true)
        payOnly(lost)
        assertThat(insight.isVip(g(lost), me)).isTrue()
        assertThat(perkActivationRepository.findByGameId(lost)).isEmpty()
    }

    @Test
    fun `the payment's ledger row points at the purchase row`() {
        fund(price)
        insight.unlock(gameId, me)

        val row = perkActivationRepository.findByGameId(gameId).single()
        val spend = ledger.findFirstByUserIdAndGameIdAndTypeAndNote(me, gameId, CreditTxType.PERK_SPEND, PERK_VOTE_INSIGHT)
        assertThat(spend?.perkActivationId).isEqualTo(row.id)
    }

    @Test
    fun `a cancelled game pays back a payment whose purchase row was never written`() {
        fund(price)
        payOnly()

        settlement.settleForGame(gameId, cancelled = true)

        assertThat(walletService.balance(me)).isEqualTo(price)
        assertThat(perkActivationRepository.findByGameId(gameId).single().status).isEqualTo(PerkActivationStatus.REFUNDED)
    }

    @Test
    fun `Postgres - a second live purchase row for the same player and game is refused as a data integrity violation`() {
        withProductionIndex()
        fun row() = PerkActivation(roomId = gameRepository.findById(gameId).orElseThrow().roomId, gameId = gameId,
            userId = me, perkCode = PERK_VOTE_INSIGHT, pricePaid = price)
        perkActivationRepository.save(row())

        // The exact exception type VoteInsightService.unlock catches to refund the twin.
        assertThatThrownBy { perkActivationRepository.save(row()) }
            .isInstanceOf(org.springframework.dao.DataIntegrityViolationException::class.java)
        // Another player in the same game is not affected.
        perkActivationRepository.save(PerkActivation(roomId = gameRepository.findById(gameId).orElseThrow().roomId,
            gameId = gameId, userId = a, perkCode = PERK_VOTE_INSIGHT, pricePaid = price))
        perkActivationRepository.deleteAll(perkActivationRepository.findByGameId(gameId))
    }

    @Test
    fun `Postgres - two unlocks at the same moment charge once`() {
        withProductionIndex()
        fund(price * 2)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
        val start = java.util.concurrent.CountDownLatch(1)
        val results = (1..2).map { pool.submit<Result<Unit>> { start.await(); runCatching { insight.unlock(gameId, me) } } }
        start.countDown()
        results.forEach { assertThat(it.get(20, java.util.concurrent.TimeUnit.SECONDS).isSuccess).isTrue() }
        pool.shutdown()

        assertThat(walletService.balance(me)).isEqualTo(price)
        assertThat(perkActivationRepository.findByGameId(gameId).filter { it.userId == me }).hasSize(1)
        assertThat(insight.view(gameId, me).unlocked).isTrue()
    }

    @Test
    fun `too few credits - no charge and still locked`() {
        fund(price - 1)

        assertThatThrownBy { insight.unlock(gameId, me) }.isInstanceOf(InsufficientCreditsException::class.java)

        assertThat(walletService.balance(me)).isEqualTo(price - 1)
        assertThat(insight.view(gameId, me).unlocked).isFalse()
    }

    @Test
    fun `after a top-up the next unlock charges and unlocks`() {
        fund(price - 1)
        vote(a, me, day = 1)
        assertThatThrownBy { insight.unlock(gameId, me) }.isInstanceOf(InsufficientCreditsException::class.java)

        // The player left for Stripe and came back: the purchase is in the wallet in the database.
        walletService.credit(me, 165, CreditTxType.PURCHASE, note = "test-topup")
        insight.unlock(gameId, me)

        val view = insight.view(gameId, me)
        assertThat(view.unlocked).isTrue()
        assertThat(view.votes?.get(a)).hasSize(1)
        assertThat(walletService.balance(me)).isEqualTo(price - 1 + 165 - price)
    }

    @Test
    fun `a buyer keeps the view when the perk is switched off after the purchase`() {
        fund(price)
        vote(a, me, day = 1)
        insight.unlock(gameId, me)
        val perk = perkRepository.findById(PERK_VOTE_INSIGHT).orElseThrow()
        perkRepository.save(Perk(perk.perkCode, perk.name, perk.description, perk.priceCredits, active = false))
        try {
            val view = insight.view(gameId, me)
            assertThat(view.unlocked).isTrue()
            assertThat(view.votes?.get(a)).hasSize(1)
            assertThat(insight.view(gameId, a).available).isFalse() // not a buyer: nothing to sell
        } finally {
            perkRepository.save(perk)
        }
    }

    @Test
    fun `unlock on a finished game is refused and charges nothing`() {
        fund(price)
        val g = gameRepository.findById(gameId).orElseThrow()
        g.endedAt = java.time.LocalDateTime.now()
        gameRepository.save(g)

        assertThatThrownBy { insight.unlock(gameId, me) }.isInstanceOf(com.werewolf.service.RoomNotOpenException::class.java)

        assertThat(walletService.balance(me)).isEqualTo(price)
        assertThat(insight.view(gameId, me).unlocked).isFalse()
    }

    @Test
    fun `a tied sheriff election shows its votes like a finished one`() {
        fund(price)
        insight.unlock(gameId, me)
        election(ElectionSubPhase.TIED) // the tied tally is on every player's screen
        vote(a, me, day = 1, context = VoteContext.SHERIFF_ELECTION)

        assertThat(insight.view(gameId, me).votes?.get(a)).hasSize(1)
    }

    /** A round that a re-vote followed: its rows are deleted, only its log entry keeps the ballots. */
    private fun firstRound(context: VoteContext, day: Int, vararg ballots: Pair<String, String?>) {
        val votes = ballots.map { (v, t) -> Vote(gameId = gameId, voteContext = context, dayNumber = day, voterUserId = v, targetUserId = t) }
        if (context == VoteContext.ELIMINATION) actionLog.recordVoteResult(gameId, day, votes, emptyMap(), null, null, revote = true)
        else actionLog.recordSheriffResult(gameId, day, null, votes, emptyMap(), revote = true)
    }

    @Test
    fun `a tied exile day shows both rounds, each marked with its round`() {
        fund(price)
        insight.unlock(gameId, me) // today is day 2
        firstRound(VoteContext.ELIMINATION, 1, a to me, b to a)
        vote(a, b, day = 1); vote(b, me, day = 1) // the re-vote
        firstRound(VoteContext.ELIMINATION, 2, a to me) // today's first round: not public yet

        val view = insight.view(gameId, me)
        val votes = view.votes ?: error("votes missing")
        assertThat(votes[a]).containsExactly(
            com.werewolf.service.InsightVote(VoteContext.ELIMINATION, 1, me, true, round = 1),
            com.werewolf.service.InsightVote(VoteContext.ELIMINATION, 1, b, false, round = 2),
        )
        assertThat(votes[b]).containsExactly(
            com.werewolf.service.InsightVote(VoteContext.ELIMINATION, 1, a, false, round = 1),
            com.werewolf.service.InsightVote(VoteContext.ELIMINATION, 1, me, true, round = 2),
        )
        assertThat(view.rounds).isEqualTo(2)
        assertThat(view.threats).containsExactly(
            com.werewolf.service.InsightThreat(a, 1), com.werewolf.service.InsightThreat(b, 1),
        )
    }

    @Test
    fun `a tied sheriff election shows both rounds once its result was shown`() {
        fund(price)
        insight.unlock(gameId, me)
        val e = election(ElectionSubPhase.VOTING) // round 2 is running
        firstRound(VoteContext.SHERIFF_ELECTION, 1, a to me, b to null)
        vote(a, me, day = 1, context = VoteContext.SHERIFF_ELECTION)
        assertThat(insight.view(gameId, me).votes).isEmpty()

        e.subPhase = ElectionSubPhase.RESULT
        sheriffElectionRepository.save(e)
        vote(b, me, day = 1, context = VoteContext.SHERIFF_ELECTION)

        val votes = insight.view(gameId, me).votes ?: error("votes missing")
        assertThat(votes[a]).containsExactly(
            com.werewolf.service.InsightVote(VoteContext.SHERIFF_ELECTION, 1, me, true, round = 1),
            com.werewolf.service.InsightVote(VoteContext.SHERIFF_ELECTION, 1, me, true, round = 2),
        )
        assertThat(votes[b]).containsExactly(
            com.werewolf.service.InsightVote(VoteContext.SHERIFF_ELECTION, 1, null, false, round = 1),
            com.werewolf.service.InsightVote(VoteContext.SHERIFF_ELECTION, 1, me, true, round = 2),
        )
    }

    @Test
    fun `the room view never lists a 本局VIP holder, and choose with no card is refused`() {
        fund(price)
        insight.unlock(gameId, me)
        val roomId = gameRepository.findById(gameId).orElseThrow().roomId
        roomPlayerRepository.save(RoomPlayer(roomId = roomId, userId = me, host = true))

        assertThat(roomService.getRoom(roomId).toString()).doesNotContain(PERK_VOTE_INSIGHT)
        assertThatThrownBy { perkService.choose(me, roomId, listOf(PERK_VOTE_INSIGHT)) }
            .isInstanceOf(com.werewolf.service.PerkNotOwnedException::class.java)
        assertThat(insight.view(gameId, me).unlocked).isTrue()
    }

    @Test
    fun `a purchase refunded with a cancelled game no longer unlocks`() {
        fund(price)
        insight.unlock(gameId, me)
        settlement.settleForGame(gameId, cancelled = true)

        assertThat(insight.view(gameId, me).unlocked).isFalse()
        assertThat(insight.view(gameId, me).votes).isNull()
    }

    @Test
    fun `threats stop at three and allies at two, ties in seat order`() {
        val more = listOf("c", "d", "e").mapIndexed { i, p ->
            user(p).also { gamePlayerRepository.save(GamePlayer(gameId = gameId, userId = it, seatIndex = 3 + i, role = PlayerRole.VILLAGER)) }
        }
        fund(price)
        insight.unlock(gameId, me)
        // seats: a=1, b=2, c=3, d=4, e=5; everyone votes for me on day 1
        (listOf(a, b) + more).reversed().forEach { vote(it, me, day = 1) }

        val view = insight.view(gameId, me)
        assertThat(view.threats?.map { it.userId }).containsExactly(a, b, more[0])
        assertThat(view.allies?.get(more[2])?.map { it.userId }).containsExactly(a, b)
    }

    @Test
    fun `a room with perks off has no vote insight`() {
        val off = game(perksAllowed = false)
        fund(price)

        assertThat(insight.view(off, me).available).isFalse()
        assertThatThrownBy { insight.unlock(off, me) }.isInstanceOf(PerksDisabledException::class.java)
        assertThat(walletService.balance(me)).isEqualTo(price)
    }

    @Test
    fun `a user outside the game is refused`() {
        val stranger = user("x")
        assertThatThrownBy { insight.view(gameId, stranger) }.isInstanceOf(ReviewForbiddenException::class.java)
        assertThatThrownBy { notes.list(gameId, stranger) }.isInstanceOf(ReviewForbiddenException::class.java)
    }

    @Test
    fun `settlement keeps the credits on a finished game and refunds a cancelled one`() {
        fund(price * 2)
        insight.unlock(gameId, me)
        settlement.settleForGame(gameId, cancelled = false)
        assertThat(walletService.balance(me)).isEqualTo(price)
        assertThat(insight.view(gameId, me).unlocked).isTrue() // still readable after settlement

        val cancelled = game(perksAllowed = true)
        insight.unlock(cancelled, me)
        settlement.settleForGame(cancelled, cancelled = true)
        assertThat(walletService.balance(me)).isEqualTo(price)
    }

    @Test
    fun `本局VIP is in the room catalog`() {
        assertThat(perkService.catalog().map { it["perkCode"] }).contains(PERK_VOTE_INSIGHT)
    }

    @Test
    fun `notes are kept per target and day, and an earlier day stays as written`() {
        note(a, "day two note")
        val g = gameRepository.findById(gameId).orElseThrow()
        g.dayNumber = 3
        gameRepository.save(g)
        note(a, "day three note")
        note(b, "about b")

        assertThat(notes.list(gameId, me).map { Triple(it.targetUserId, it.dayNumber, it.text) }).containsExactlyInAnyOrder(
            Triple(a, 2, "day two note"), Triple(a, 3, "day three note"), Triple(b, 3, "about b"),
        )
        assertThat(notes.list(gameId, a)).isEmpty() // private to the author
    }

    @Test
    fun `a note on myself, on a stranger or too long is rejected, and blank text removes it`() {
        assertThatThrownBy { note(me, "x") }.isInstanceOf(NoteRejectedException::class.java)
        assertThatThrownBy { note(user("x"), "x") }.isInstanceOf(NoteRejectedException::class.java)
        assertThatThrownBy { note(a, "x".repeat(201)) }.isInstanceOf(NoteRejectedException::class.java)
        note(a, "x".repeat(200)) // exactly the limit is taken
        assertThat(notes.list(gameId, me).single().text).hasSize(200)

        note(a, "keep")
        note(a, " ")
        assertThat(notes.list(gameId, me)).isEmpty()
    }

    @Test
    fun `a save sent as the day ended and received in the night after is stored under the day it was written on`() {
        note(a, "written on day two")
        val g = gameRepository.findById(gameId).orElseThrow()
        g.dayNumber = 3 // the night began: the day number went up
        g.phase = GamePhase.NIGHT
        gameRepository.save(g)

        note(a, "written on day two, last words", day = 2) // the late save of the view that was torn down

        assertThat(notes.list(gameId, me).map { it.dayNumber to it.text }).containsExactly(2 to "written on day two, last words")
    }

    @Test
    fun `a save for any other day is rejected - an earlier day cannot be rewritten later`() {
        setDay(3) // day three, daytime
        assertThatThrownBy { note(a, "rewriting yesterday", day = 2) }.isInstanceOf(NoteRejectedException::class.java)
        assertThatThrownBy { note(a, "from the future", day = 4) }.isInstanceOf(NoteRejectedException::class.java)

        val g = gameRepository.findById(gameId).orElseThrow()
        g.phase = GamePhase.NIGHT
        gameRepository.save(g)
        assertThatThrownBy { note(a, "two days late", day = 1) }.isInstanceOf(NoteRejectedException::class.java)
    }

    @Test
    fun `two notes saved at the same moment are both kept`() {
        val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
        val start = java.util.concurrent.CountDownLatch(1)
        val jobs = listOf(a to "about a", b to "about b").map { (target, text) ->
            pool.submit { start.await(); note(target, text) }
        }
        start.countDown()
        jobs.forEach { it.get(20, java.util.concurrent.TimeUnit.SECONDS) }
        pool.shutdown()

        assertThat(notes.list(gameId, me).map { it.targetUserId to it.text })
            .containsExactlyInAnyOrder(a to "about a", b to "about b")
    }
}
