package com.werewolf.unit.service

import com.werewolf.model.CreditTransaction
import com.werewolf.model.CreditTxType
import com.werewolf.model.Game
import com.werewolf.model.Perk
import com.werewolf.model.PerkActivation
import com.werewolf.repository.CreditTransactionRepository
import com.werewolf.repository.GamePlayerRepository
import com.werewolf.repository.GameRepository
import com.werewolf.repository.PerkActivationRepository
import com.werewolf.repository.PerkRepository
import com.werewolf.service.InsufficientCreditsException
import com.werewolf.service.PERK_VOTE_INSIGHT
import com.werewolf.service.VoteInsightService
import com.werewolf.service.WalletService
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doReturnConsecutively
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.dao.QueryTimeoutException
import java.util.Optional

/**
 * The purchase of 本局VIP, step by step. The payment (wallet debit + its ledger row, one
 * database transaction inside WalletService) is the purchase. The perk_activations row is
 * written after it and can always be written again from the ledger, so nothing is ever paid back
 * here and nothing is lost when a step fails.
 */
class VoteInsightUnlockRefundTest {

    private val gameId = 7
    private val user = "u1"
    private val spend = CreditTransaction(
        id = 3, userId = user, type = CreditTxType.PERK_SPEND, amount = -150, balanceAfter = 0,
        gameId = gameId, note = PERK_VOTE_INSIGHT,
    )
    private val wallet: WalletService = mock {
        on { debit(any(), any(), any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull()) } doReturn 0
    }
    // no ledger row before the payment, the spend row after it
    private val ledger: CreditTransactionRepository = mock {
        on { findFirstByUserIdAndGameIdAndTypeAndNote(user, gameId, CreditTxType.PERK_SPEND, PERK_VOTE_INSIGHT) } doReturnConsecutively
            listOf(null, spend)
    }
    private val row = PerkActivation(id = 9, roomId = 1, gameId = gameId, userId = user, perkCode = PERK_VOTE_INSIGHT, pricePaid = 150)
    private val activations: PerkActivationRepository = mock {
        on { findByGameId(gameId) } doReturn emptyList()
        on { save(any<PerkActivation>()) } doReturn row
    }

    private fun service(): VoteInsightService {
        val games: GameRepository = mock {
            on { findById(gameId) } doReturn Optional.of(Game(gameId = gameId, roomId = 1, hostUserId = user))
        }
        val players: GamePlayerRepository = mock { on { existsByGameIdAndUserId(gameId, user) } doReturn true }
        val perks: PerkRepository = mock {
            on { findById(PERK_VOTE_INSIGHT) } doReturn Optional.of(Perk(PERK_VOTE_INSIGHT, "n", "d", 150))
        }
        return VoteInsightService(
            perks, activations, games, players, mock(), mock(), mock(), wallet, ledger, mock(),
            mock(defaultAnswer = org.mockito.Mockito.RETURNS_DEEP_STUBS),
        )
    }

    private fun verifyNothingPaidBack() =
        verify(wallet, never()).credit(any(), any(), any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())

    @Test
    fun `the payment comes before the purchase row`() {
        service().unlock(gameId, user)

        val order = inOrder(wallet, activations)
        order.verify(wallet).debit(any(), any(), any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())
        order.verify(activations).save(any<PerkActivation>())
    }

    @Test
    fun `a refused payment writes no purchase row`() {
        whenever(wallet.debit(any(), any(), any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())).thenReturn(null)
        whenever(ledger.findFirstByUserIdAndGameIdAndTypeAndNote(any(), any(), any(), any())).thenReturn(null)

        assertThatThrownBy { service().unlock(gameId, user) }.isInstanceOf(InsufficientCreditsException::class.java)
        verify(activations, never()).save(any<PerkActivation>())
    }

    @Test
    fun `a parallel twin payment is refused by the ledger - no charge, no error, nothing paid back`() {
        // ux_one_vote_insight_spend refuses the second ledger row; WalletService.debit rolls its debit back
        whenever(wallet.debit(any(), any(), any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull()))
            .thenThrow(DataIntegrityViolationException("twin payment"))

        assertThatCode { service().unlock(gameId, user) }.doesNotThrowAnyException()
        verifyNothingPaidBack()
    }

    @Test
    fun `the purchase row cannot be written after the payment - the error is reported and the payment stands`() {
        whenever(activations.save(any<PerkActivation>())).doThrow(QueryTimeoutException("db down"))

        assertThatThrownBy { service().unlock(gameId, user) }.isInstanceOf(QueryTimeoutException::class.java)
        verifyNothingPaidBack() // the ledger row is the purchase: the next view writes the row from it
    }

    @Test
    fun `a twin purchase row is not an error`() {
        whenever(activations.save(any<PerkActivation>())).doThrow(DataIntegrityViolationException("row exists"))
        // no row at the three looks before the write; the parallel request's row at the look after it
        whenever(activations.findByGameId(gameId)).thenReturn(emptyList(), emptyList(), emptyList(), listOf(row))

        assertThatCode { service().unlock(gameId, user) }.doesNotThrowAnyException()
        verifyNothingPaidBack()
    }
}
