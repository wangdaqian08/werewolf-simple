package com.werewolf.service

import com.werewolf.dto.HelpPerk
import com.werewolf.model.*
import com.werewolf.repository.PerkActivationRepository
import com.werewolf.repository.PerkRepository
import com.werewolf.repository.RoomPlayerRepository
import com.werewolf.repository.RoomRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/** First-night immunity perk (免死): on night 1 neither the wolf attack nor the witch poison kills the holder. */
const val PERK_NIGHT1_IMMUNITY = "NIGHT1_IMMUNITY"

/** Night-1 knife-only immunity (免刀) and poison-only immunity (免毒). */
const val PERK_NIGHT1_KNIFE_IMMUNITY = "NIGHT1_KNIFE_IMMUNITY"
const val PERK_NIGHT1_POISON_IMMUNITY = "NIGHT1_POISON_IMMUNITY"
/** 首夜免查: the night-1 seer check on the holder shows "cannot check". Own group: not in [NIGHT1_PERK_CODES]. */
const val PERK_NIGHT1_CHECK_IMMUNITY = "NIGHT1_CHECK_IMMUNITY"
val NIGHT1_PERK_CODES = setOf(PERK_NIGHT1_IMMUNITY, PERK_NIGHT1_KNIFE_IMMUNITY, PERK_NIGHT1_POISON_IMMUNITY)

/** Night-1 immune users per attack kind: [knife] blocks the wolf attack, [poison] blocks witch poison. */
data class Night1Immunity(val knife: Set<String> = emptySet(), val poison: Set<String> = emptySet())

/** 免死 covers both kinds, 免刀 the knife, 免毒 the poison; other codes are ignored. Callers filter rows first. */
fun night1ImmunityOf(rows: List<PerkActivation>): Night1Immunity {
    fun users(vararg codes: String) = rows.filter { it.perkCode in codes }.mapTo(mutableSetOf()) { it.userId }
    return Night1Immunity(
        knife = users(PERK_NIGHT1_IMMUNITY, PERK_NIGHT1_KNIFE_IMMUNITY),
        poison = users(PERK_NIGHT1_IMMUNITY, PERK_NIGHT1_POISON_IMMUNITY),
    )
}

/** Role-pick cards are private: never listed in catalog, DTOs or broadcasts. */
fun isRolePickCode(code: String): Boolean = code.startsWith("ROLE_PICK_")

/** Not sold or shown in the room: role-pick cards (RolePickService) and 投票记录 (VoteInsightService). */
fun isRoomHiddenPerk(code: String): Boolean = isRolePickCode(code) || code == PERK_VOTE_INSIGHT

/**
 * Perk purchase/lifecycle. Activation is charge-at-click and strictly
 * first-come-first-served: the pessimistic room lock serializes concurrent
 * activations, so at most one player per room holds a given perk (the
 * Postgres partial unique index ux_one_active_perk_per_room is the prod
 * backstop). Rejection is synchronous — there is no pending state.
 *
 * Lifecycle: ACTIVE for the whole game (with [markNight1Triggered] recording
 * whether the perk actually took effect) | VOID = bound but inapplicable
 * (holder dealt a wolf role) — refunded by settlement at game end | terminal
 * CONSUMED/REFUNDED set only by PerkSettlementService at game end, except the
 * pre-game REFUNDED paths (withdraw / kick / sweep of never-started rooms).
 */
@Service
class PerkService(
    private val perkRepository: PerkRepository,
    private val perkActivationRepository: PerkActivationRepository,
    private val roomRepository: RoomRepository,
    private val roomPlayerRepository: RoomPlayerRepository,
    private val walletService: WalletService,
    private val stompPublisher: StompPublisher,
) {
    private val log = LoggerFactory.getLogger(PerkService::class.java)

    @Transactional(readOnly = true)
    fun catalog() = perkRepository.findByActiveTrue()
        .filterNot { isRoomHiddenPerk(it.perkCode) }
        // Fixed card order 免死, 免刀, 免毒, 免查 (the DB returns rows in no set order); other codes go last.
        .sortedBy { (NIGHT1_PERK_CODES + PERK_NIGHT1_CHECK_IMMUNITY).indexOf(it.perkCode).takeIf { i -> i >= 0 } ?: Int.MAX_VALUE }
        .map {
        mapOf(
            "perkCode" to it.perkCode,
            "name" to it.name,
            "description" to it.description,
            "priceCredits" to it.priceCredits,
        )
    }

    /** Public price list for the help page: unlike [catalog], role-pick cards are included. */
    @Transactional(readOnly = true)
    fun priceList() = perkRepository.findByActiveTrue().map { HelpPerk(it.perkCode, it.name, it.priceCredits) }

    /** Caller's own activation history (most recent 50) for the account page. */
    @Transactional(readOnly = true)
    fun myActivations(userId: String): List<Map<String, Any?>> {
        val names = perkRepository.findAll().associate { it.perkCode to it.name }
        return perkActivationRepository.findTop50ByUserIdOrderByCreatedAtDesc(userId).map {
            mapOf(
                "perkCode" to it.perkCode,
                "perkName" to (names[it.perkCode] ?: it.perkCode),
                "status" to it.status.name,
                "pricePaid" to it.pricePaid,
                "roomId" to it.roomId,
                "gameId" to it.gameId,
                "createdAt" to it.createdAt.toString(),
                "settledAt" to it.settledAt?.toString(),
            )
        }
    }

    @Transactional
    fun activate(userId: String, roomId: Int, perkCode: String) {
        // Pessimistic lock serializes all perk activations for this room —
        // the FCFS check below is race-free even on H2 (no partial index).
        if (isRoomHiddenPerk(perkCode)) throw PerkNotFoundException("Unknown perk: $perkCode")
        val room = roomRepository.findByIdForUpdate(roomId).orElse(null)
            ?: throw RoomNotFoundException("Room not found")
        if (room.status != RoomStatus.WAITING)
            throw RoomNotOpenException("Perks can only be activated before the game starts")
        if (room.config?.perksAllowed == false)
            throw PerksDisabledException("Perks are disabled in this room")
        if (roomPlayerRepository.findByRoomIdAndUserId(roomId, userId).isEmpty)
            throw PlayerNotInRoomException("Player not in room")

        val perk = perkRepository.findById(perkCode).orElse(null)?.takeIf { it.active }
            ?: throw PerkNotFoundException("Unknown perk: $perkCode")

        val existing = perkActivationRepository.findByRoomIdAndStatus(roomId, PerkActivationStatus.ACTIVE)
        if (existing.any { it.perkCode == perkCode })
            throw PerkTakenException("Perk already taken by another player")
        // One first-night perk per player: buying another switches. Read before refundActivation clears the context.
        // A failed debit below rolls this refund back (same transaction).
        if (perkCode in NIGHT1_PERK_CODES) {
            existing.firstOrNull { it.userId == userId && it.perkCode in NIGHT1_PERK_CODES }?.let { refundActivation(it) }
        }

        val activation = perkActivationRepository.save(
            PerkActivation(roomId = roomId, userId = userId, perkCode = perkCode, pricePaid = perk.priceCredits),
        )
        walletService.debit(
            userId, perk.priceCredits, CreditTxType.PERK_SPEND,
            perkActivationId = activation.id, note = perkCode,
        ) ?: throw InsufficientCreditsException("Insufficient credits")

        log.info("[perk] activate room={} user={} perk={} price={}", roomId, userId, perkCode, perk.priceCredits)
        broadcastPerkUpdate(roomId)
    }

    @Transactional
    fun withdraw(userId: String, roomId: Int, perkCode: String) {
        if (isRoomHiddenPerk(perkCode)) throw PerkNotFoundException("Unknown perk: $perkCode")
        val room = roomRepository.findByIdForUpdate(roomId).orElse(null)
            ?: throw RoomNotFoundException("Room not found")
        if (room.status != RoomStatus.WAITING)
            throw RoomNotOpenException("Perks can only be withdrawn before the game starts")

        val activation = perkActivationRepository
            .findByRoomIdAndStatus(roomId, PerkActivationStatus.ACTIVE)
            .firstOrNull { it.userId == userId && it.perkCode == perkCode }
            ?: throw PerkNotFoundException("No active perk to withdraw")

        refundActivation(activation)
        broadcastPerkUpdate(roomId)
    }

    /**
     * Bind every live activation in [roomId] to the started game; activations
     * held by a player dealt a wolf role are VOIDED — bound but inapplicable.
     * The VOID refund happens at game end via PerkSettlementService (refunding
     * now would leak the wolf identity via the balance change; at game end roles
     * are public). A role pick that missed is refunded here, at the deal.
     *
     * Race-proof: both steps are conditional bulk UPDATEs (no entity
     * mutation + save). A row refunded by a concurrent withdraw between a
     * read here and this transaction's commit stays REFUNDED — a stale
     * full-row UPDATE would resurrect it to ACTIVE/bound and game-end
     * settlement would refund it a second time (double credit).
     */
    @Transactional
    fun onGameStart(roomId: Int, gameId: Int, players: List<GamePlayer>) {
        // Idempotent: startGame already bound via bindForDeal; direct callers bind here.
        perkActivationRepository.bindToGame(roomId, gameId)
        if (perkActivationRepository.findByGameId(gameId).isEmpty()) return
        // Role picks that came true are marked now so settlement CONSUMES them.
        RolePickChoice.entries.mapNotNull { choice -> choice.perkCode?.let { choice to it } }.forEach { (choice, code) ->
            val winners = players.filter { choice.matches(it.role) }.map { it.userId }
            if (winners.isNotEmpty()) perkActivationRepository.markTriggered(gameId, code, winners)
        }
        // A role pick that missed is refunded now, so its holder sees at once that it cost nothing.
        // Safe for privacy: only the holder sees their balance. markTriggered cleared the context: fresh read.
        perkActivationRepository.findByGameId(gameId)
            .filter { isRolePickCode(it.perkCode) && it.status == PerkActivationStatus.ACTIVE && it.triggeredAt == null }
            .forEach { refundBound(it) }
        // 免查 is never VOID (wolves keep it): it counts when another player holds the seer role.
        if (players.any { it.role == PlayerRole.SEER }) {
            perkActivationRepository.markTriggered(
                gameId, PERK_NIGHT1_CHECK_IMMUNITY, players.filter { it.role != PlayerRole.SEER }.map { it.userId },
            )
        }
        val wolfUserIds = players.filter { it.role.isWolf }.map { it.userId }
        if (wolfUserIds.isEmpty()) return
        if (NIGHT1_PERK_CODES.sumOf { perkActivationRepository.voidWolfHolders(gameId, it, wolfUserIds) } > 0) {
            perkActivationRepository.findByGameId(gameId)
                .filter { it.status == PerkActivationStatus.VOID }
                .forEach {
                    log.info("[perk] void (wolf role) game={} user={} perk={}", gameId, it.userId, it.perkCode)
                }
        }
    }

    /**
     * Binds the room's live activations to [gameId] and returns the role picks that were bound:
     * the deal must use only these. The bind and a pre-game refund (refundIfUnbound) race on the
     * same row with the same WHERE (ACTIVE, unbound), so exactly one of them wins (audit #6).
     */
    @Transactional
    fun bindForDeal(roomId: Int, gameId: Int): Map<String, RolePickChoice> {
        perkActivationRepository.bindToGame(roomId, gameId)
        return perkActivationRepository.findByGameId(gameId)
            .filter { it.status == PerkActivationStatus.ACTIVE && isRolePickCode(it.perkCode) }
            .mapNotNull { a -> RolePickChoice.fromPerkCode(a.perkCode)?.let { a.userId to it } }
            .toMap()
    }

    /**
     * Users holding live first-night immunity for [gameId]. Includes CONSUMED
     * so re-computations of the night-1 kill list (host reveal, state polls)
     * stay consistent after settlement marks the activation CONSUMED at game end.
     */
    @Transactional(readOnly = true)
    fun night1Immunity(gameId: Int): Night1Immunity =
        night1ImmunityOf(
            perkActivationRepository.findByGameId(gameId)
                .filter { it.status == PerkActivationStatus.ACTIVE || it.status == PerkActivationStatus.CONSUMED },
        )

    /** Users whose night-1 seer check is blocked: ACTIVE 首夜免查 rows bound to [gameId] (any role; a withdrawn holder is REFUNDED, unbound). */
    @Transactional(readOnly = true)
    fun night1CheckImmune(gameId: Int): Set<String> =
        perkActivationRepository.findByGameId(gameId)
            .filter { it.perkCode == PERK_NIGHT1_CHECK_IMMUNITY && it.status == PerkActivationStatus.ACTIVE }
            .mapTo(mutableSetOf()) { it.userId }

    /** Idempotent: only flips triggered_at from NULL, only for ACTIVE holders. */
    @Transactional
    fun markNight1Triggered(gameId: Int, userIds: Set<String>) {
        if (userIds.isEmpty()) return
        NIGHT1_PERK_CODES.forEach { perkActivationRepository.markTriggered(gameId, it, userIds) }
    }

    /**
     * Refund all of [userId]'s live UNBOUND activations in [roomId] (kick /
     * sweep). Game-bound rows are excluded: they belong to game-end
     * settlement. The in-memory gameId filter only saves work; kick and sweep
     * do not lock the room, so the real gate is refundIfUnbound — a game start
     * that binds the row after this read wins and no refund is paid (audit #6).
     */
    @Transactional
    fun refundActiveForUser(roomId: Int, userId: String) {
        perkActivationRepository.findByRoomIdAndStatus(roomId, PerkActivationStatus.ACTIVE)
            .filter { it.userId == userId && it.gameId == null }
            .forEach { refundActivation(it) }
    }

    /** Pre-game refund (withdraw, kick, sweep, role-pick change): only an unbound card. */
    internal fun refundActivation(activation: PerkActivation) =
        refund(activation) { perkActivationRepository.refundIfUnbound(it) }

    /** Refund of a card already bound to a game (a role pick that missed at the deal). */
    private fun refundBound(activation: PerkActivation) =
        refund(activation) { perkActivationRepository.settleIfLive(it, PerkActivationStatus.REFUNDED) }

    /**
     * Exactly-once: the wallet credit is gated on [gate]'s conditional
     * UPDATE (same pattern as PerkSettlementService) — 0 rows = a concurrent
     * refund/settle/bind won, so no credit.
     * NOTE: the gate clears the persistence context — [activation] is
     * detached after it; only plain fields may be read from it.
     */
    private fun refund(activation: PerkActivation, gate: (Int) -> Int) {
        val id = activation.id ?: error("activation has no id")
        if (gate(id) == 0) return
        walletService.credit(
            activation.userId, activation.pricePaid, CreditTxType.REFUND,
            perkActivationId = id, note = activation.perkCode,
        )
        log.info("[perk] refund room={} user={} perk={} amount={}",
            activation.roomId, activation.userId, activation.perkCode, activation.pricePaid)
    }

    /** ACTIVE unbound role-pick cards in the room: userId -> choice. */
    @Transactional(readOnly = true)
    fun liveRolePicks(roomId: Int): Map<String, RolePickChoice> =
        perkActivationRepository.findByRoomIdAndStatus(roomId, PerkActivationStatus.ACTIVE)
            .filter { it.gameId == null && isRolePickCode(it.perkCode) }
            .mapNotNull { a -> RolePickChoice.fromPerkCode(a.perkCode)?.let { a.userId to it } }
            .toMap()

    /** The caller's own role-pick row for [gameId] (any status), or null. Owner-only data. */
    @Transactional(readOnly = true)
    fun myRolePick(gameId: Int, userId: String): Map<String, Any>? {
        val a = perkActivationRepository.findByGameId(gameId)
            .firstOrNull { it.userId == userId && isRolePickCode(it.perkCode) } ?: return null
        val choice = RolePickChoice.fromPerkCode(a.perkCode) ?: return null
        return mapOf("choice" to choice.name, "tookEffect" to (a.triggeredAt != null), "price" to a.pricePaid)
    }

    private fun broadcastPerkUpdate(roomId: Int) {
        val perkNames = perkRepository.findAll().associate { it.perkCode to it.name }
        val activations = perkActivationRepository
            .findByRoomIdAndStatus(roomId, PerkActivationStatus.ACTIVE)
            .filterNot { isRoomHiddenPerk(it.perkCode) }
            .map {
                mapOf(
                    "userId" to it.userId,
                    "perkCode" to it.perkCode,
                    "perkName" to (perkNames[it.perkCode] ?: it.perkCode),
                )
            }
        stompPublisher.broadcastRoomAfterCommit(
            roomId,
            mapOf("type" to "PERK_UPDATE", "payload" to mapOf("perkActivations" to activations)),
        )
    }
}

class PerkNotFoundException(message: String) : RuntimeException(message)
class PerkTakenException(message: String) : RuntimeException(message)
class PerksDisabledException(message: String) : RuntimeException(message)
class InsufficientCreditsException(message: String) : RuntimeException(message)
