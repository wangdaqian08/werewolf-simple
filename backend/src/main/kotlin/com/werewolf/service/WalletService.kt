package com.werewolf.service

import com.werewolf.model.CreditTransaction
import com.werewolf.model.CreditTxType
import com.werewolf.model.Wallet
import com.werewolf.repository.CreditTransactionRepository
import com.werewolf.repository.WalletRepository
import org.springframework.beans.factory.annotation.Value
import org.springframework.core.retry.RetryException
import org.springframework.core.retry.RetryPolicy
import org.springframework.core.retry.RetryTemplate
import org.springframework.dao.DuplicateKeyException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import java.time.Duration

/**
 * Single entry point for all credit balance changes. Every debit/credit is an
 * atomic conditional UPDATE (no read-modify-write) paired with a ledger row in
 * credit_transactions carrying the post-change balance.
 */
@Service
class WalletService(
    private val walletRepository: WalletRepository,
    private val creditTransactionRepository: CreditTransactionRepository,
    private val jdbc: JdbcClient,
    txManager: PlatformTransactionManager,
    @Value("\${werewolf.wallet.create-max-retries}") createMaxRetries: Long,
    @Value("\${werewolf.wallet.create-retry-delay-ms}") createRetryDelayMs: Long,
) {
    // Own short transaction: a duplicate-key failure rolls back only this INSERT, never the
    // caller's transaction (a failed statement poisons it — audit #9).
    private val createTx = TransactionTemplate(txManager).apply {
        propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
    }
    private val createRetry = RetryTemplate(
        RetryPolicy.builder()
            .includes(DuplicateKeyException::class.java)
            .maxRetries(createMaxRetries)
            .delay(Duration.ofMillis(createRetryDelayMs))
            .build(),
    )

    fun getOrCreate(userId: String): Wallet {
        if (!walletRepository.existsById(userId)) ensureCreated(userId)
        return walletRepository.findById(userId).orElseThrow { IllegalStateException("wallet missing for $userId") }
    }

    /**
     * Inserts the empty wallet in its own transaction. Another session creating it at the same
     * time makes the INSERT fail with a duplicate key; the retry then finds that committed row.
     * Only the empty-wallet INSERT is retried, never a balance change, so nothing is credited twice.
     */
    private fun ensureCreated(userId: String) {
        try {
            createRetry.execute {
                if (!walletRepository.existsById(userId)) {
                    createTx.executeWithoutResult {
                        jdbc.sql("INSERT INTO wallets (user_id, balance, updated_at) VALUES (:id, 0, CURRENT_TIMESTAMP)")
                            .param("id", userId)
                            .update()
                    }
                }
            }
        } catch (e: RetryException) {
            throw e.cause ?: e // callers keep seeing the original DB exception
        }
    }

    /**
     * Debit [amount] credits (amount > 0). Returns the new balance, or null if
     * the wallet has insufficient funds — nothing is written in that case.
     */
    @Transactional(propagation = Propagation.REQUIRED)
    fun debit(
        userId: String,
        amount: Int,
        type: CreditTxType,
        gameId: Int? = null,
        perkActivationId: Int? = null,
        paymentOrderId: Int? = null,
        note: String? = null,
    ): Int? {
        require(amount > 0) { "debit amount must be > 0, got $amount" }
        getOrCreate(userId)
        if (walletRepository.tryDebit(userId, amount) == 0) return null
        return record(userId, -amount, type, gameId, perkActivationId, paymentOrderId, note)
    }

    @Transactional(propagation = Propagation.REQUIRED)
    fun forceDebit(userId: String, amount: Int, type: CreditTxType, paymentOrderId: Int, note: String): Int {
        require(amount > 0) { "debit amount must be > 0, got $amount" }
        getOrCreate(userId)
        walletRepository.forceDebit(userId, amount)
        return record(userId, -amount, type, null, null, paymentOrderId, note)
    }

    /** Credit [amount] credits (amount > 0). Returns the new balance. */
    @Transactional(propagation = Propagation.REQUIRED)
    fun credit(
        userId: String,
        amount: Int,
        type: CreditTxType,
        gameId: Int? = null,
        perkActivationId: Int? = null,
        paymentOrderId: Int? = null,
        note: String? = null,
    ): Int {
        require(amount > 0) { "credit amount must be > 0, got $amount" }
        getOrCreate(userId)
        walletRepository.credit(userId, amount)
        return record(userId, amount, type, gameId, perkActivationId, paymentOrderId, note)
    }

    @Transactional(readOnly = true)
    fun balance(userId: String): Int = walletRepository.getBalance(userId) ?: 0

    private fun record(
        userId: String,
        signedAmount: Int,
        type: CreditTxType,
        gameId: Int?,
        perkActivationId: Int?,
        paymentOrderId: Int?,
        note: String?,
    ): Int {
        val balanceAfter = walletRepository.getBalance(userId)
            ?: error("wallet missing for $userId after balance update")
        creditTransactionRepository.save(
            CreditTransaction(
                userId = userId,
                type = type,
                amount = signedAmount,
                balanceAfter = balanceAfter,
                gameId = gameId,
                perkActivationId = perkActivationId,
                paymentOrderId = paymentOrderId,
                note = note,
            ),
        )
        return balanceAfter
    }
}
