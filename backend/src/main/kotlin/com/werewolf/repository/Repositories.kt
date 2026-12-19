package com.werewolf.repository

import com.werewolf.model.*
import jakarta.persistence.LockModeType
import org.springframework.data.domain.Pageable
import org.springframework.data.domain.Slice
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDateTime
import java.util.*

interface UserRepository : JpaRepository<User, String> {
    /** Admin player search: nickname substring, case-insensitive. */
    fun findTop20ByNicknameContainingIgnoreCaseOrderByNicknameAsc(nickname: String): List<User>

    /** Forget a Stripe customer id the current Stripe key does not know; only if it is still the stored one. */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("UPDATE User u SET u.stripeCustomerId = NULL WHERE u.userId = :userId AND u.stripeCustomerId = :customerId")
    fun clearStripeCustomerId(userId: String, customerId: String): Int
}

interface RoomRepository : JpaRepository<Room, Int> {
    fun findByRoomCode(roomCode: String): Optional<Room>

    /** All rooms ever created under [roomCode] — codes recycle, so finished
     *  rooms accumulate per code. Used by the e2e TestSupport cleanup. */
    fun findAllByRoomCode(roomCode: String): List<Room>

    /**
     * Resolve the room currently "using" [code]. Room codes are reusable: once a
     * room's game has ended, its code is free to recycle (see [findActiveByRoomCode]
     * usage in RoomService.generateCode). A code is considered in use only while a
     * room is still WAITING or has a game that has not ended — finished/closed rooms
     * holding a recycled code are ignored. At most one such room exists per code.
     */
    @Query(
        """
        SELECT r FROM Room r
        WHERE r.roomCode = :code
          AND (r.status = com.werewolf.model.RoomStatus.WAITING
               OR EXISTS (SELECT g FROM Game g WHERE g.roomId = r.roomId AND g.endedAt IS NULL))
        """,
    )
    fun findActiveByRoomCode(code: String): Optional<Room>

    /**
     * Rooms the user belongs to that are still active (WAITING or with a live
     * game) — used by the lobby's quick-rejoin lookup so a player who closed the
     * app can jump straight back in. Most-recent room first.
     */
    @Query(
        """
        SELECT r FROM Room r
        WHERE EXISTS (SELECT rp FROM RoomPlayer rp WHERE rp.roomId = r.roomId AND rp.userId = :userId)
          AND (r.status = com.werewolf.model.RoomStatus.WAITING
               OR EXISTS (SELECT g FROM Game g WHERE g.roomId = r.roomId AND g.endedAt IS NULL))
        ORDER BY r.roomId DESC
        """,
    )
    fun findActiveRoomsForUser(userId: String): List<Room>

    /**
     * WAITING rooms idle since before [cutoff]: created before it, and no game
     * still running or ended after it (a restart-cancelled game puts its room
     * back to WAITING — that room waits from the cancel, not from creation).
     */
    @Query(
        """
        SELECT r FROM Room r
        WHERE r.status = com.werewolf.model.RoomStatus.WAITING
          AND r.createdAt < :cutoff
          AND NOT EXISTS (SELECT g FROM Game g WHERE g.roomId = r.roomId
                          AND (g.endedAt IS NULL OR g.endedAt >= :cutoff))
        """,
    )
    fun findWaitingIdleSince(cutoff: java.time.LocalDateTime): List<Room>

    /**
     * Pessimistic lock on the room row — serializes perk activations per room
     * so the FCFS "one activation per perk per room" rule holds under
     * concurrency on both Postgres and H2 (tests have no partial unique index).
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT r FROM Room r WHERE r.roomId = :roomId")
    fun findByIdForUpdate(roomId: Int): Optional<Room>
}

interface RoomPlayerRepository : JpaRepository<RoomPlayer, Int> {
    fun findByRoomId(roomId: Int): List<RoomPlayer>
    fun findByRoomIdAndUserId(roomId: Int, userId: String): Optional<RoomPlayer>
    fun existsByRoomIdAndUserId(roomId: Int, userId: String): Boolean
    fun existsByRoomIdAndSeatIndex(roomId: Int, seatIndex: Int): Boolean

    fun existsByRoomIdAndUserIdAndRolePickIsNull(roomId: Int, userId: String): Boolean

    @Modifying
    @Query("UPDATE RoomPlayer rp SET rp.status = :status WHERE rp.roomId = :roomId AND rp.userId = :userId")
    fun updateStatus(roomId: Int, userId: String, status: ReadyStatus): Int

    @Modifying
    @Query("UPDATE RoomPlayer rp SET rp.status = com.werewolf.model.ReadyStatus.READY WHERE rp.roomId = :roomId AND rp.userId = :userId AND rp.seatIndex IS NOT NULL")
    fun setReadyIfSeated(roomId: Int, userId: String): Int

    @Modifying
    @Query("UPDATE RoomPlayer rp SET rp.seatIndex = :seatIndex WHERE rp.roomId = :roomId AND rp.userId = :userId")
    fun updateSeatIndex(roomId: Int, userId: String, seatIndex: Int): Int

    fun deleteByRoomId(roomId: Int): Long
}

interface GameRepository : JpaRepository<Game, Int> {
    /** Row lock that serializes actions on one game (e.g. HUNTER_PASS racing VOTING_CONTINUE). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT g FROM Game g WHERE g.gameId = :gameId")
    fun findByIdForUpdate(gameId: Int): Optional<Game>
    fun findByRoomIdAndEndedAtIsNull(roomId: Int): Optional<Game>
    fun findByEndedAtIsNull(): List<Game>
    fun findByRoomId(roomId: Int): List<Game>
}

interface GamePlayerRepository : JpaRepository<GamePlayer, Int> {
    fun findByGameId(gameId: Int): List<GamePlayer>
    fun findByGameIdAndUserId(gameId: Int, userId: String): Optional<GamePlayer>
    fun existsByGameIdAndUserId(gameId: Int, userId: String): Boolean
    fun deleteByGameIdIn(gameIds: Collection<Int>): Long

    /** One row per user with a positive 戰績分: their total, and when the last game that added to it ended. */
    @Query("select new com.werewolf.service.ScoreRow(gp.userId, sum(gp.scoreEarned), max(g.endedAt)) " +
        "from GamePlayer gp, Game g where gp.gameId = g.gameId and gp.scoreEarned > 0 group by gp.userId")
    fun findScoreRows(): List<com.werewolf.service.ScoreRow>

    @Query("select coalesce(sum(gp.scoreEarned), 0) from GamePlayer gp where gp.userId = :userId")
    fun sumScore(@Param("userId") userId: String): Long

    /** One row per ranked player (>= 5 counted games) other than [userId]: games and wins. */
    @Query("select new com.werewolf.service.RankedRecord(gp.userId, count(gp), " +
        "sum(case when ((gp.wolfSide = true or (gp.wolfSide is null and gp.role in :wolves)) and g.winner = :wolfWin) or ((gp.wolfSide = false or (gp.wolfSide is null and gp.role not in :wolves)) and g.winner = :goodWin) then 1 else 0 end)) " +
        "from GamePlayer gp, Game g where gp.gameId = g.gameId and g.endedAt is not null and g.winner is not null " +
        "and gp.userId <> :userId group by gp.userId having count(gp) >= 5")
    fun findRankedRecords(
        @Param("userId") userId: String, @Param("wolves") wolves: Collection<PlayerRole>,
        @Param("wolfWin") wolfWin: WinnerSide, @Param("goodWin") goodWin: WinnerSide,
    ): List<com.werewolf.service.RankedRecord>

    /** Counted games only: ended with a winner (cancelled and running games excluded). */
    @Query("select new com.werewolf.service.FinishedResult(g.gameId, gp.role, g.winner, g.endedAt, gp.wolfSide) " +
        "from GamePlayer gp, Game g where gp.gameId = g.gameId and gp.userId = :userId " +
        "and g.endedAt is not null and g.winner is not null")
    fun findFinishedResultsFor(@Param("userId") userId: String): List<com.werewolf.service.FinishedResult>
}

interface NightPhaseRepository : JpaRepository<NightPhase, Int> {
    /** Sub-phase only: a full-row save from the night loop would overwrite an action committed meanwhile. */
    @Transactional
    @Modifying
    @Query("UPDATE NightPhase n SET n.subPhase = :subPhase WHERE n.gameId = :gameId AND n.dayNumber = :dayNumber")
    fun updateSubPhase(gameId: Int, dayNumber: Int, subPhase: NightSubPhase): Int
    fun findByGameIdAndDayNumber(gameId: Int, dayNumber: Int): Optional<NightPhase>
    fun findByGameId(gameId: Int): List<NightPhase>
    fun deleteByGameIdIn(gameIds: Collection<Int>): Long
}

interface SheriffElectionRepository : JpaRepository<SheriffElection, Int> {
    fun findByGameId(gameId: Int): Optional<SheriffElection>
    fun findByGameIdIn(gameIds: Collection<Int>): List<SheriffElection>
    fun deleteByGameIdIn(gameIds: Collection<Int>): Long
}

interface SheriffCandidateRepository : JpaRepository<SheriffCandidate, Int> {
    fun findByElectionId(electionId: Int): List<SheriffCandidate>
    fun deleteByElectionIdIn(electionIds: Collection<Int>): Long
}

interface VoteRepository : JpaRepository<Vote, Int> {
    fun findByGameIdAndVoteContext(gameId: Int, voteContext: VoteContext): List<Vote>

    fun findByGameIdAndVoteContextAndDayNumber(
        gameId: Int,
        voteContext: VoteContext,
        dayNumber: Int,
    ): List<Vote>

    fun findByGameIdAndVoteContextAndDayNumberAndVoterUserId(
        gameId: Int,
        voteContext: VoteContext,
        dayNumber: Int,
        voterUserId: String,
    ): Optional<Vote>

    fun deleteByGameIdIn(gameIds: Collection<Int>): Long
}

interface EliminationHistoryRepository : JpaRepository<EliminationHistory, Int> {
    fun findByGameId(gameId: Int): List<EliminationHistory>
    fun findByGameIdAndDayNumber(gameId: Int, dayNumber: Int): Optional<EliminationHistory>
    fun deleteByGameIdIn(gameIds: Collection<Int>): Long
}

interface GameEventRepository : JpaRepository<GameEvent, Int> {
    fun findByGameIdOrderByCreatedAtAscIdAsc(gameId: Int): List<GameEvent>
    fun deleteByGameIdIn(gameIds: Collection<Int>): Long
}

interface WalletRepository : JpaRepository<Wallet, String> {
    /**
     * Atomic conditional debit — 0 rows updated means insufficient funds.
     * Doing the balance check inside the UPDATE makes concurrent spends safe
     * without row locks (double-spend protection).
     */
    @Modifying(flushAutomatically = true)
    @Query("UPDATE Wallet w SET w.balance = w.balance - :amount WHERE w.userId = :userId AND w.balance >= :amount")
    fun tryDebit(userId: String, amount: Int): Int

    @Modifying(flushAutomatically = true)
    @Query("UPDATE Wallet w SET w.balance = w.balance - :amount WHERE w.userId = :userId")
    fun forceDebit(userId: String, amount: Int): Int

    @Modifying(flushAutomatically = true)
    @Query("UPDATE Wallet w SET w.balance = w.balance + :amount WHERE w.userId = :userId")
    fun credit(userId: String, amount: Int): Int

    /**
     * Scalar read straight from the DB — bypasses any stale Wallet instance in
     * the persistence context, so it sees the result of tryDebit/credit above.
     */
    @Query("SELECT w.balance FROM Wallet w WHERE w.userId = :userId")
    fun getBalance(userId: String): Int?
}

interface CreditTransactionRepository : JpaRepository<CreditTransaction, Int> {
    /** When [userId] spent credits after [after], leaving out role-pick charges returned in full. */
    @Query(
        """
        SELECT t.createdAt FROM CreditTransaction t
        WHERE t.userId = :userId AND t.type = com.werewolf.model.CreditTxType.PERK_SPEND AND t.createdAt > :after
          AND NOT EXISTS (SELECT r.id FROM CreditTransaction r
                          WHERE r.type = com.werewolf.model.CreditTxType.REFUND AND r.userId = t.userId
                            AND r.perkActivationId = t.perkActivationId)
        """,
    )
    fun unreturnedSpendTimesSince(userId: String, after: LocalDateTime): List<LocalDateTime>
    fun findTop20ByUserIdOrderByCreatedAtDesc(userId: String): List<CreditTransaction>

    /** The payment of an in-game purchase: its ledger row carries the game and, as note, the perk code. */
    fun findFirstByUserIdAndGameIdAndTypeAndNote(userId: String, gameId: Int, type: CreditTxType, note: String): CreditTransaction?
    fun findByGameIdAndTypeAndNote(gameId: Int, type: CreditTxType, note: String): List<CreditTransaction>
    fun findByGameIdAndType(gameId: Int, type: CreditTxType): List<CreditTransaction>

    fun deleteByGameIdIn(gameIds: Collection<Int>): Long
    fun deleteByPerkActivationIdIn(perkActivationIds: Collection<Int>): Long
}

interface PerkRepository : JpaRepository<Perk, String> {
    fun findByActiveTrue(): List<Perk>
}

interface PerkActivationRepository : JpaRepository<PerkActivation, Int> {
    fun findByRoomIdAndStatus(roomId: Int, status: PerkActivationStatus): List<PerkActivation>
    fun findByGameId(gameId: Int): List<PerkActivation>
    /** Chosen, never bound, and chosen (or, for a role pick, bought) before [before]: the room never started. */
    @Query(
        "SELECT a FROM PerkActivation a WHERE a.status = com.werewolf.model.PerkActivationStatus.ACTIVE " +
            "AND a.gameId IS NULL AND COALESCE(a.chosenAt, a.createdAt) < :before",
    )
    fun findStaleUnbound(before: java.time.LocalDateTime): List<PerkActivation>

    /** Idempotent trigger mark: only flips NULL → now, only for live holders. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        "UPDATE PerkActivation a SET a.triggeredAt = CURRENT_TIMESTAMP " +
            "WHERE a.gameId = :gameId AND a.perkCode = :perkCode AND a.userId IN :userIds " +
            "AND a.status = com.werewolf.model.PerkActivationStatus.ACTIVE AND a.triggeredAt IS NULL",
    )
    fun markTriggered(gameId: Int, perkCode: String, userIds: Collection<String>): Int

    /**
     * Exactly-once settlement transition (same spirit as
     * PaymentOrderRepository.markCompletedIfCreated): 0 rows = already
     * settled — callers must gate any wallet credit on the return value.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        "UPDATE PerkActivation a SET a.status = :newStatus, a.settledAt = CURRENT_TIMESTAMP " +
            "WHERE a.id = :id AND a.status IN (com.werewolf.model.PerkActivationStatus.ACTIVE, com.werewolf.model.PerkActivationStatus.VOID)",
    )
    fun settleIfLive(id: Int, newStatus: PerkActivationStatus): Int

    /** Exactly-once settlement of a card that lost the draw: it stays VOID (so a replay never counts it as
     *  protecting anyone) and gets its settledAt. 0 = already settled. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        "UPDATE PerkActivation a SET a.settledAt = CURRENT_TIMESTAMP " +
            "WHERE a.id = :id AND a.status = com.werewolf.model.PerkActivationStatus.VOID AND a.settledAt IS NULL",
    )
    fun settleVoidIfLive(id: Int): Int

    /** Pre-game refund gate: only a still-ACTIVE row no game has bound. 0 = the game start bound it
     *  first (the card is in use) or it is already settled — callers must gate the credit on it. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        "UPDATE PerkActivation a SET a.status = com.werewolf.model.PerkActivationStatus.REFUNDED, a.settledAt = CURRENT_TIMESTAMP " +
            "WHERE a.id = :id AND a.status = com.werewolf.model.PerkActivationStatus.ACTIVE AND a.gameId IS NULL",
    )
    fun refundIfUnbound(id: Int): Int

    /** Race-proof game binding: only never-bound, still-ACTIVE rows. A row a concurrent leave
     *  put back (OWNED card, REFUNDED role pick) stays as it is (no resurrection). */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        "UPDATE PerkActivation a SET a.gameId = :gameId " +
            "WHERE a.roomId = :roomId AND a.status = com.werewolf.model.PerkActivationStatus.ACTIVE " +
            "AND a.gameId IS NULL",
    )
    fun bindToGame(roomId: Int, gameId: Int): Int

    /** A player's cards in one status (OWNED = the cards they can choose). */
    fun findByUserIdAndStatus(userId: String, status: PerkActivationStatus): List<PerkActivation>

    /** Choose an OWNED card for [roomId]. 0 = it is no longer owned (chosen or used by a parallel call). */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        "UPDATE PerkActivation a SET a.status = com.werewolf.model.PerkActivationStatus.ACTIVE, " +
            "a.roomId = :roomId, a.chosenAt = CURRENT_TIMESTAMP " +
            "WHERE a.id = :id AND a.userId = :userId AND a.status = com.werewolf.model.PerkActivationStatus.OWNED",
    )
    fun chooseIfOwned(id: Int, userId: String, roomId: Int): Int

    /** Put a chosen card back before any game bound it (same gate as [refundIfUnbound]). */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        "UPDATE PerkActivation a SET a.status = com.werewolf.model.PerkActivationStatus.OWNED, " +
            "a.roomId = NULL, a.chosenAt = NULL " +
            "WHERE a.id = :id AND a.status = com.werewolf.model.PerkActivationStatus.ACTIVE AND a.gameId IS NULL",
    )
    fun returnIfUnbound(id: Int): Int

    /** A bound card that lost the draw: VOID, so it protects no one and settlement gives it back. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        "UPDATE PerkActivation a SET a.status = com.werewolf.model.PerkActivationStatus.VOID " +
            "WHERE a.id = :id AND a.status = com.werewolf.model.PerkActivationStatus.ACTIVE",
    )
    fun voidIfActive(id: Int): Int

    /** Self-heal: live activations bound to already-ended games. */
    @Query(
        "SELECT a FROM PerkActivation a, Game g WHERE a.gameId = g.gameId AND g.endedAt IS NOT NULL " +
            "AND a.status IN (com.werewolf.model.PerkActivationStatus.ACTIVE, com.werewolf.model.PerkActivationStatus.VOID) " +
            "AND a.settledAt IS NULL",
    )
    fun findUnsettledForEndedGames(): List<PerkActivation>

    fun findTop50ByUserIdOrderByCreatedAtDesc(userId: String): List<PerkActivation>
    fun findByUserIdAndGameIdOrderByCreatedAtDesc(userId: String, gameId: Int): List<PerkActivation>
    fun findFirstByUserIdAndRequestId(userId: String, requestId: String): PerkActivation?

    fun findByRoomId(roomId: Int): List<PerkActivation>
    fun deleteByRoomId(roomId: Int): Long
}

interface ProductRepository : JpaRepository<Product, Int> {
    fun findByActiveTrueOrderBySortOrderAsc(): List<Product>
    fun findByProductKeyAndActiveTrue(productKey: String): Optional<Product>
}

interface PaymentOrderRepository : JpaRepository<PaymentOrder, Int> {
    /** The account is locked while a self refund created at Stripe is not yet confirmed (succeeded or failed). */
    fun existsByUserIdAndSelfRefundIdIsNotNullAndSelfRefundSettledAtIsNull(userId: String): Boolean
    fun countByUserIdAndSelfRefundIdIsNotNullAndSelfRefundRequestedAtAfter(userId: String, after: LocalDateTime): Long
    fun findByStripeSessionId(stripeSessionId: String): Optional<PaymentOrder>
    fun findByOrderNo(orderNo: String): Optional<PaymentOrder>
    fun findFirstByStripeChargeId(stripeChargeId: String): Optional<PaymentOrder>
    fun findFirstByStripePaymentIntentId(stripePaymentIntentId: String): Optional<PaymentOrder>

    /**
     * Conditional CREATED → COMPLETED transition; 0 rows updated means the
     * order was already fulfilled (or expired) — webhook fulfillment idempotency.
     */
    @Modifying
    @Query(
        "UPDATE PaymentOrder o SET o.status = com.werewolf.model.PaymentOrderStatus.COMPLETED " +
            "WHERE o.id = :orderId AND o.status = com.werewolf.model.PaymentOrderStatus.CREATED",
    )
    fun markCompletedIfCreated(orderId: Int): Int

    /**
     * Conditional CREATED → [newStatus] (EXPIRED / FAILED); 0 rows = the order already left CREATED.
     * Clears the persistence context so a stale loaded copy cannot flush CREATED back.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        "UPDATE PaymentOrder o SET o.status = :newStatus " +
            "WHERE o.id = :orderId AND o.status = com.werewolf.model.PaymentOrderStatus.CREATED",
    )
    fun markStatusIfCreated(orderId: Int, newStatus: PaymentOrderStatus): Int

    fun findFirstByUserIdAndProductIdAndStatusAndSessionExpiresAtAfterOrderByCreatedAtDesc(
        userId: String,
        productId: Int,
        status: PaymentOrderStatus,
        now: LocalDateTime,
    ): Optional<PaymentOrder>

    fun findByUserIdAndStatusAndStripeSessionIdIsNotNull(userId: String, status: PaymentOrderStatus): List<PaymentOrder>

    fun findByStatusAndCreatedAtBefore(status: PaymentOrderStatus, cutoff: LocalDateTime): List<PaymentOrder>

    fun findByStatusAndReceiptUrlIsNull(status: PaymentOrderStatus): List<PaymentOrder>

    fun findByStatus(status: PaymentOrderStatus): List<PaymentOrder>

    @Query(
        "SELECT o FROM PaymentOrder o WHERE o.updatedAt >= :since AND " +
            "(o.status = com.werewolf.model.PaymentOrderStatus.REFUNDED OR o.creditsReversed = true)",
    )
    fun findReversedUpdatedSince(since: LocalDateTime): List<PaymentOrder>

    fun findByUserIdOrderByCreatedAtDescIdDesc(userId: String, pageable: Pageable): Slice<PaymentOrder>

    fun findByUserIdAndStatusInOrderByCreatedAtDescIdDesc(
        userId: String, statuses: Collection<PaymentOrderStatus>, pageable: Pageable,
    ): Slice<PaymentOrder>
}

interface PaymentEventRepository : JpaRepository<PaymentEvent, String> {
    /**
     * Insert the event's RECEIVED row (attempts 0) unless it exists: 1 = first delivery,
     * 0 = re-delivery. ON CONFLICT DO NOTHING for the same reason as
     * GameSettlementRepository.tryInsert — no exception, no poisoned tx; a concurrent
     * duplicate waits for the first insert instead of failing.
     */
    @Modifying(flushAutomatically = true)
    @Query(
        value = "INSERT INTO payment_events (stripe_event_id, event_type, object_id, received_at, status, attempts) " +
            "VALUES (:eventId, :eventType, :objectId, CURRENT_TIMESTAMP, 'RECEIVED', 0) ON CONFLICT DO NOTHING",
        nativeQuery = true,
    )
    fun tryInsert(eventId: String, eventType: String, objectId: String?): Int
}

interface GameSettlementRepository : JpaRepository<GameSettlement, Int> {
    /**
     * Insert-first idempotency guard: 1 = this caller owns the settlement,
     * 0 = already settled. ON CONFLICT DO NOTHING instead of catching a
     * duplicate-key exception because a failed INSERT poisons the surrounding
     * Postgres transaction — and settle() runs inside the game-over tx.
     * Works on H2 too (tests run MODE=PostgreSQL).
     */
    @Modifying(flushAutomatically = true)
    @Query(
        value = "INSERT INTO game_settlements (game_id, settled_at) VALUES (:gameId, CURRENT_TIMESTAMP) ON CONFLICT DO NOTHING",
        nativeQuery = true,
    )
    fun tryInsert(gameId: Int): Int

    fun deleteByGameIdIn(gameIds: Collection<Int>): Long
}
