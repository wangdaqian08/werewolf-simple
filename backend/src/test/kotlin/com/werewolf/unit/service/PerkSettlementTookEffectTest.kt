package com.werewolf.unit.service

import com.werewolf.model.PerkActivation
import com.werewolf.model.PerkActivationStatus
import com.werewolf.model.RolePickChoice
import com.werewolf.repository.PerkActivationRepository
import com.werewolf.service.NIGHT1_PERK_CODES
import com.werewolf.service.PERK_NIGHT1_CHECK_IMMUNITY
import com.werewolf.service.PerkSettlementService
import com.werewolf.service.WalletService
import com.werewolf.service.isRolePickCode
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import java.time.LocalDateTime

/**
 * Audit #16: every role-pick card counts as "took effect" once triggered,
 * including a card added later. The four current codes already pass on main;
 * [FUTURE_CARD] is the code that would fall into `else -> false` there.
 */
class PerkSettlementTookEffectTest {

    private val gameId = 7
    private val repo: PerkActivationRepository = mock()
    private val wallet: WalletService = mock()
    private val service = PerkSettlementService(repo, wallet, mock())

    private fun settledStatus(code: String, triggered: Boolean = true): PerkActivationStatus {
        val a = PerkActivation(
            id = 1, roomId = 1, gameId = gameId, userId = "u1", perkCode = code,
            status = PerkActivationStatus.ACTIVE, pricePaid = 10, triggeredAt = if (triggered) LocalDateTime.now() else null,
        )
        whenever(repo.findByGameId(gameId)).thenReturn(listOf(a))
        whenever(repo.settleIfLive(any(), any())).thenReturn(1)
        service.settleForGame(gameId, cancelled = false)
        val captor = argumentCaptor<PerkActivationStatus>()
        verify(repo).settleIfLive(eq(1), captor.capture())
        clearInvocations(repo)
        return captor.firstValue
    }

    @Test
    fun `every triggered role-pick card and night-1 immunity is consumed`() {
        val codes = RolePickChoice.entries.mapNotNull { it.perkCode } + FUTURE_CARD
        assertThat(codes).allMatch { isRolePickCode(it) }
        (codes + NIGHT1_PERK_CODES + PERK_NIGHT1_CHECK_IMMUNITY).forEach { code ->
            assertThat(settledStatus(code)).describedAs(code).isEqualTo(PerkActivationStatus.CONSUMED)
        }
    }

    @Test
    fun `vote insight is consumed - it is marked used when bought`() {
        assertThat(settledStatus(com.werewolf.service.PERK_VOTE_INSIGHT)).isEqualTo(PerkActivationStatus.CONSUMED)
    }

    @Test
    fun `untriggered role-pick card is refunded`() {
        (RolePickChoice.entries.mapNotNull { it.perkCode } + FUTURE_CARD).forEach { code ->
            assertThat(settledStatus(code, triggered = false)).describedAs(code).isEqualTo(PerkActivationStatus.REFUNDED)
        }
    }

    @Test
    fun `untriggered cards are returned, not refunded`() {
        (NIGHT1_PERK_CODES + PERK_NIGHT1_CHECK_IMMUNITY).forEach { code ->
            assertThat(settledStatus(code, triggered = false)).describedAs(code).isEqualTo(PerkActivationStatus.RETURNED)
        }
        verify(wallet, never()).credit(any(), any(), any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `unknown perk code is refunded`() {
        assertThat(settledStatus("SOME_UNKNOWN_PERK")).isEqualTo(PerkActivationStatus.REFUNDED)
    }

    private companion object {
        const val FUTURE_CARD = "ROLE_PICK_FUTURE_CARD"
    }
}
