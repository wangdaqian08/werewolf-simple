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

    private fun service(saveFailure: Throwable): VoteInsightService {
        val activations: PerkActivationRepository = mock {
            on { findByGameId(gameId) } doReturn emptyList()
            on { save(any<PerkActivation>()) } doThrow saveFailure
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
        assertThatCode { service(DataIntegrityViolationException("twin")).unlock(gameId, user) }.doesNotThrowAnyException()
        verifyPaidBack()
    }
}
