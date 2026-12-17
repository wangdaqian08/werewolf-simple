package com.werewolf.unit.service

import com.werewolf.model.CreditTxType
import com.werewolf.model.Game
import com.werewolf.model.Perk
import com.werewolf.model.PerkActivation
import com.werewolf.repository.GamePlayerRepository
import com.werewolf.repository.GameRepository
import com.werewolf.repository.PerkActivationRepository
import com.werewolf.repository.PerkRepository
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
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.dao.QueryTimeoutException
import java.util.Optional

/** The unlock pays first: when the purchase row cannot be written, the payment must come back. */
class VoteInsightUnlockRefundTest {

    private val gameId = 7
    private val user = "u1"
    private val wallet: WalletService = mock {
        on { debit(any(), any(), any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull()) } doReturn 0
    }

    private lateinit var activations: PerkActivationRepository

    /** [twinExists]: after the failed write, does the player hold a purchase (made by a parallel request)? */
    private fun service(saveFailure: Throwable?, twinExists: Boolean = false): VoteInsightService {
        val twin = PerkActivation(id = 9, roomId = 1, gameId = gameId, userId = user, perkCode = PERK_VOTE_INSIGHT, pricePaid = 150)
        activations = mock {
            on { findByGameId(gameId) } doReturnConsecutively listOf(emptyList(), if (twinExists) listOf(twin) else emptyList())
            if (saveFailure != null) on { save(any<PerkActivation>()) } doThrow saveFailure
            else on { save(any<PerkActivation>()) } doReturn twin
        }
        val games: GameRepository = mock {
            on { findById(gameId) } doReturn Optional.of(Game(gameId = gameId, roomId = 1, hostUserId = user))
        }
        val players: GamePlayerRepository = mock { on { existsByGameIdAndUserId(gameId, user) } doReturn true }
        val perks: PerkRepository = mock {
            on { findById(PERK_VOTE_INSIGHT) } doReturn Optional.of(Perk(PERK_VOTE_INSIGHT, "n", "d", 150))
        }
        return VoteInsightService(perks, activations, games, players, mock(), mock(), mock(), wallet)
    }

    private fun verifyPaidBack() =
        verify(wallet).credit(eq(user), eq(150), eq(CreditTxType.REFUND), eq(gameId), anyOrNull(), anyOrNull(), anyOrNull())

    @Test
    fun `a database failure while writing the purchase pays the credits back and reports the error`() {
        assertThatThrownBy { service(QueryTimeoutException("db down")).unlock(gameId, user) }
            .isInstanceOf(QueryTimeoutException::class.java)
        verifyPaidBack()
    }

    @Test
    fun `a parallel twin purchase is paid back without an error`() {
        assertThatCode { service(DataIntegrityViolationException("twin"), twinExists = true).unlock(gameId, user) }
            .doesNotThrowAnyException()
        verifyPaidBack()
    }

    @Test
    fun `a constraint failure that is not a twin purchase is paid back and reported`() {
        assertThatThrownBy { service(DataIntegrityViolationException("another constraint")).unlock(gameId, user) }
            .isInstanceOf(DataIntegrityViolationException::class.java)
        verifyPaidBack()
    }

    @Test
    fun `the payment comes before the purchase row`() {
        service(saveFailure = null).unlock(gameId, user)

        val order = org.mockito.kotlin.inOrder(wallet, activations)
        order.verify(wallet).debit(any(), any(), any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())
        order.verify(activations).save(any<PerkActivation>())
    }

    @Test
    fun `a refused payment writes no purchase row`() {
        org.mockito.kotlin.whenever(wallet.debit(any(), any(), any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())).thenReturn(null)

        assertThatThrownBy { service(saveFailure = null).unlock(gameId, user) }
            .isInstanceOf(com.werewolf.service.InsufficientCreditsException::class.java)
        org.mockito.kotlin.verify(activations, org.mockito.kotlin.never()).save(any<PerkActivation>())
    }
}
