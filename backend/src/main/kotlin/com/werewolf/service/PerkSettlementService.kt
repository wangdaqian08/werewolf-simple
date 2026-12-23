package com.werewolf.service

import com.werewolf.model.CreditTxType
import com.werewolf.model.PerkActivation
import com.werewolf.model.PerkActivationStatus
import com.werewolf.repository.PerkActivationRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * Settles every perk activation bound to a finished game, exactly once each:
 * took effect → CONSUMED (credits kept). Did not take effect (untriggered
 * ACTIVE, VOID after a lost draw, cancelled game): a card ([KEPT_PERK_CODES], not a 本局VIP
 * bought during the game) → RETURNED + a new OWNED row (no coins); anything else → REFUNDED + wallet
 * credit + REFUND ledger row. settleIfLive's conditional UPDATE is the
 * idempotency gate (same pattern as PaymentOrderRepository.markCompletedIfCreated):
 * 0 rows updated = already settled, so no wallet write. Safe to call
 * repeatedly and concurrently.
 */
@Service
class PerkSettlementService(
    private val perkActivationRepository: PerkActivationRepository,
    private val walletService: WalletService,
    private val voteInsightService: VoteInsightService,
) {
    private val log = LoggerFactory.getLogger(PerkSettlementService::class.java)

    @Transactional
    fun settleForGame(gameId: Int, cancelled: Boolean) {
        // A 本局VIP payment whose purchase row was lost gets its row first, so it is settled like the others.
        voteInsightService.recordPaidPurchases(gameId)
        perkActivationRepository.findByGameId(gameId)
            .filter { it.status == PerkActivationStatus.ACTIVE || (it.status == PerkActivationStatus.VOID && it.settledAt == null) }
            .forEach { settleOne(it, cancelled) }
    }

    private fun settleOne(activation: PerkActivation, cancelled: Boolean) {
        val id = activation.id ?: error("activation has no id")
        val consumed = !cancelled && tookEffect(activation)
        // A 本局VIP bought during the game is not a card: its coins come back, like before cards existed.
        val kept = activation.perkCode in KEPT_PERK_CODES &&
            !(activation.perkCode == PERK_VOTE_INSIGHT && voteInsightService.paidInGame(activation.gameId, activation.userId))
        val newStatus = when {
            consumed -> PerkActivationStatus.CONSUMED
            kept -> PerkActivationStatus.RETURNED
            else -> PerkActivationStatus.REFUNDED
        }
        // Exactly-once gate: settleIfLive only flips rows still ACTIVE/VOID. A VOID card (lost the draw)
        // stays VOID, so the game review never counts it as protecting anyone; it only gets settledAt.
        // NOTE: the gate clears the persistence context — `activation` is detached
        // after this line; only plain fields may be read from it.
        val void = activation.status == PerkActivationStatus.VOID && kept
        val gate = if (void) perkActivationRepository.settleVoidIfLive(id) else perkActivationRepository.settleIfLive(id, newStatus)
        if (gate == 0) return
        if (!consumed && kept) {
            // Price 0: the card was paid once, by the row settled above.
            perkActivationRepository.save(
                PerkActivation(roomId = null, userId = activation.userId, perkCode = activation.perkCode, pricePaid = 0,
                    status = PerkActivationStatus.OWNED),
            )
        } else if (!consumed) {
            walletService.credit(
                activation.userId, activation.pricePaid, CreditTxType.REFUND,
                perkActivationId = id, note = activation.perkCode,
            )
        }
        log.info(
            "[perk-settle] game={} user={} perk={} -> {} cancelled={} refund={}",
            activation.gameId, activation.userId, activation.perkCode, newStatus,
            cancelled, if (consumed || kept) 0 else activation.pricePaid,
        )
    }

    /** Generic verdict per perk type; unknown perks fail safe to refund. */
    private fun tookEffect(a: PerkActivation): Boolean =
        (a.perkCode in NIGHT1_PERK_CODES || a.perkCode == PERK_NIGHT1_CHECK_IMMUNITY || isRolePickCode(a.perkCode) ||
            a.perkCode == PERK_VOTE_INSIGHT) &&
            a.status == PerkActivationStatus.ACTIVE && a.triggeredAt != null
}
