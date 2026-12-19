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
import kotlin.random.Random

/** First-night immunity perk (免死): on night 1 neither the wolf attack nor the witch poison kills the holder. */
const val PERK_NIGHT1_IMMUNITY = "NIGHT1_IMMUNITY"

/** Night-1 knife-only immunity (免刀) and poison-only immunity (免毒). */
const val PERK_NIGHT1_KNIFE_IMMUNITY = "NIGHT1_KNIFE_IMMUNITY"
const val PERK_NIGHT1_POISON_IMMUNITY = "NIGHT1_POISON_IMMUNITY"
/** 首夜免查: the night-1 seer check on the holder shows "cannot check". Own group: not in [NIGHT1_PERK_CODES]. */
const val PERK_NIGHT1_CHECK_IMMUNITY = "NIGHT1_CHECK_IMMUNITY"
val NIGHT1_PERK_CODES = setOf(PERK_NIGHT1_IMMUNITY, PERK_NIGHT1_KNIFE_IMMUNITY, PERK_NIGHT1_POISON_IMMUNITY)
/**
 * Cards a player keeps until one saves them (bought once, chosen per game). Strongest first: the client's default.
 * 本局VIP (owner 2026-12-20) is last: never drawn, and used up by any game it was chosen for that ends normally.
 */
val KEPT_PERK_CODES = listOf(PERK_NIGHT1_IMMUNITY, PERK_NIGHT1_KNIFE_IMMUNITY, PERK_NIGHT1_POISON_IMMUNITY, PERK_NIGHT1_CHECK_IMMUNITY, PERK_VOTE_INSIGHT)

/**
 * The one role each card can never help on night 1 (owner 2026-12-19): 狼美人 cannot be knifed
 * (WerewolfHandler), the witch cannot poison herself (WitchHandler), the seer cannot check himself
 * (SeerHandler). Such a holder stays out of the draw. 免死 has none: half of it still helps.
 */
private val USELESS_CARD_ROLE = mapOf(
    PERK_NIGHT1_KNIFE_IMMUNITY to PlayerRole.WOLF_BEAUTY,
    PERK_NIGHT1_POISON_IMMUNITY to PlayerRole.WITCH,
    PERK_NIGHT1_CHECK_IMMUNITY to PlayerRole.SEER,
)

fun cardUseless(code: String, role: PlayerRole): Boolean = USELESS_CARD_ROLE[code] == role

/** [owned]: OWNED cards per kind. [chosen]: the kinds chosen for the asked room. */
data class PerkInventory(val owned: Map<String, Int>, val chosen: List<String>)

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

/** Not sold or shown in the room perk panel: role-pick cards (RolePickService has its own panel). */
fun isRoomHiddenPerk(code: String): Boolean = isRolePickCode(code)

/**
 * Perk cards and their lifecycle. A card (one of [KEPT_PERK_CODES]) is bought
 * once as an OWNED row, chosen for a room before the game (ACTIVE), bound at
 * the start, where several holders of one kind are drawn down to one (the
 * others VOID), and settled at game end by PerkSettlementService: CONSUMED if
 * it saved its holder, else RETURNED plus a new OWNED row. No card path pays
 * coins back. Role picks keep their coin refunds ([refundActivation]).
 */
@Service
class PerkService(
    private val perkRepository: PerkRepository,
    private val perkActivationRepository: PerkActivationRepository,
    private val roomRepository: RoomRepository,
    private val roomPlayerRepository: RoomPlayerRepository,
    private val walletService: WalletService,
) {
    private val log = LoggerFactory.getLogger(PerkService::class.java)

    @Transactional(readOnly = true)
    fun catalog() = perkRepository.findByActiveTrue()
        .filterNot { isRoomHiddenPerk(it.perkCode) }
        // Fixed card order 免死, 免刀, 免毒, 免查 (the DB returns rows in no set order); other codes go last.
        .sortedBy { KEPT_PERK_CODES.indexOf(it.perkCode).takeIf { i -> i >= 0 } ?: Int.MAX_VALUE }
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

    /** Caller's own activation history: the most recent 50 (account page), or every row of [gameId] (result page). */
    @Transactional(readOnly = true)
    fun myActivations(userId: String, gameId: Int? = null): List<Map<String, Any?>> {
        val names = perkRepository.findAll().associate { it.perkCode to it.name }
        val rows = if (gameId == null) perkActivationRepository.findTop50ByUserIdOrderByCreatedAtDesc(userId)
            else perkActivationRepository.findByUserIdAndGameIdOrderByCreatedAtDesc(userId, gameId)
        return rows.map {
            mapOf(
                "perkCode" to it.perkCode,
                "perkName" to (names[it.perkCode] ?: it.perkCode),
                "status" to shownStatus(it).name,
                "pricePaid" to it.pricePaid,
                "roomId" to it.roomId,
                "gameId" to it.gameId,
                "createdAt" to it.createdAt.toString(),
                "settledAt" to it.settledAt?.toString(),
            )
        }
    }

    /** A card that lost the draw shows as in use until its game ends (no hint that another player holds
     *  that card), then as returned. It stays VOID in the table so a replay never counts it. */
    private fun shownStatus(a: PerkActivation) = when {
        a.status != PerkActivationStatus.VOID -> a.status
        a.settledAt == null -> PerkActivationStatus.ACTIVE
        else -> PerkActivationStatus.RETURNED
    }

    /**
     * Buy one card: the payment and the OWNED row are one transaction. Cards already owned are kept.
     * The same [requestId] again is answered as that buy, before any room check or charge ([cardBoughtWith]);
     * two sends of one id at the same moment are stopped by the unique index (PerkController catches it).
     */
    @Transactional
    fun buy(userId: String, roomId: Int, perkCode: String, requestId: String) {
        if (perkCode !in KEPT_PERK_CODES) throw PerkNotFoundException("Unknown perk: $perkCode")
        if (requestId.length !in 1..64) throw PerkRequestInvalidException("requestId must be 1-64 characters")
        // The resend of a buy that went through is answered as that buy, whatever the room is now.
        cardBoughtWith(userId, requestId)?.let { bought ->
            if (bought != perkCode) throw PerkRequestInvalidException("requestId was used for $bought")
            return
        }
        openRoomFor(userId, roomId, lock = false)
        val perk = perkRepository.findById(perkCode).orElse(null)?.takeIf { it.active }
            ?: throw PerkNotFoundException("Unknown perk: $perkCode")
        val card = perkActivationRepository.save(
            PerkActivation(roomId = null, userId = userId, perkCode = perkCode, pricePaid = perk.priceCredits,
                status = PerkActivationStatus.OWNED, requestId = requestId),
        )
        walletService.debit(userId, perk.priceCredits, CreditTxType.PERK_SPEND, perkActivationId = card.id, note = perkCode)
            ?: throw InsufficientCreditsException("Insufficient credits")
        log.info("[perk] buy room={} user={} perk={} price={}", roomId, userId, perkCode, perk.priceCredits)
    }

    /** The card this player already bought with [requestId] (the retry of a buy whose answer was lost), or null. */
    @Transactional(readOnly = true)
    fun cardBoughtWith(userId: String, requestId: String): String? =
        perkActivationRepository.findFirstByUserIdAndRequestId(userId, requestId)?.perkCode

    /**
     * Replace the caller's choice for [roomId] with [perkCodes] (empty = no card): the cards chosen
     * before go back to OWNED, then one OWNED card of each kind is chosen. At most one first-night card.
     * The room lock serializes two choices by one player.
     */
    @Transactional
    fun choose(userId: String, roomId: Int, perkCodes: List<String>) {
        val codes = perkCodes.distinct()
        if (codes.any { it !in KEPT_PERK_CODES }) throw PerkNotFoundException("Unknown perk: $codes")
        if (codes.count { it in NIGHT1_PERK_CODES } > 1) throw PerkChoiceException("One first-night card per game")
        openRoomFor(userId, roomId, lock = true)
        chosenRows(userId, roomId).forEach { perkActivationRepository.returnIfUnbound(it.id ?: error("card has no id")) }
        val owned = perkActivationRepository.findByUserIdAndStatus(userId, PerkActivationStatus.OWNED)
        codes.forEach { code ->
            val taken = owned.filter { it.perkCode == code }
                .any { perkActivationRepository.chooseIfOwned(it.id ?: error("card has no id"), userId, roomId) == 1 }
            if (!taken) throw PerkNotOwnedException("No $code card to choose")
        }
        log.info("[perk] choose room={} user={} perks={}", roomId, userId, codes)
    }

    @Transactional(readOnly = true)
    fun inventory(userId: String, roomId: Int?): PerkInventory = PerkInventory(
        owned = perkActivationRepository.findByUserIdAndStatus(userId, PerkActivationStatus.OWNED)
            .groupingBy { it.perkCode }.eachCount(),
        chosen = roomId?.let { chosenRows(userId, it).map { a -> a.perkCode } } ?: emptyList(),
    )

    private fun chosenRows(userId: String, roomId: Int) =
        perkActivationRepository.findByRoomIdAndStatus(roomId, PerkActivationStatus.ACTIVE)
            .filter { it.userId == userId && it.gameId == null && it.perkCode in KEPT_PERK_CODES }

    private fun openRoomFor(userId: String, roomId: Int, lock: Boolean) {
        val room = (if (lock) roomRepository.findByIdForUpdate(roomId) else roomRepository.findById(roomId)).orElse(null)
            ?: throw RoomNotFoundException("Room not found")
        if (room.status != RoomStatus.WAITING)
            throw RoomNotOpenException("Perks can only be bought or chosen before the game starts")
        if (room.config?.perksAllowed == false)
            throw PerksDisabledException("Perks are disabled in this room")
        if (roomPlayerRepository.findByRoomIdAndUserId(roomId, userId).isEmpty)
            throw PlayerNotInRoomException("Player not in room")
    }

    /**
     * Bind every live activation in [roomId] to the started game. A card that can
     * never help its holder's role ([cardUseless]) becomes VOID, even when it is the
     * only one. Where several other players chose the same card, one is drawn
     * ([random]) and the others become VOID: they protect no one and settlement
     * gives them back at game end. 本局VIP cards are not drawn: each is marked as in effect.
     * Wolves keep their cards. A role pick that missed is refunded here, at the deal.
     *
     * Race-proof: every step is a conditional bulk UPDATE (no entity
     * mutation + save). A row a concurrent leave put back (a card to OWNED,
     * a role pick to REFUNDED) between a read here and this transaction's
     * commit stays as the leave left it — a stale full-row UPDATE would
     * resurrect it to ACTIVE/bound and game-end settlement would give it
     * back a second time (a duplicate card or a double credit).
     */
    @Transactional
    fun onGameStart(roomId: Int, gameId: Int, players: List<GamePlayer>, random: Random = Random.Default) {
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
        // 本局VIP: every holder keeps it, and it takes effect for the whole game now (used up if the game ends normally).
        perkActivationRepository.findByGameId(gameId)
            .filter { it.perkCode == PERK_VOTE_INSIGHT && it.status == PerkActivationStatus.ACTIVE }
            .map { it.userId }.takeIf { it.isNotEmpty() }
            ?.let { perkActivationRepository.markTriggered(gameId, PERK_VOTE_INSIGHT, it) }
        val roleOf = players.associate { it.userId to it.role }
        perkActivationRepository.findByGameId(gameId)
            .filter { it.status == PerkActivationStatus.ACTIVE && it.perkCode in KEPT_PERK_CODES && it.perkCode != PERK_VOTE_INSIGHT }
            .groupBy { it.perkCode }.values
            .forEach { holders ->
                val (useless, inDraw) = holders.partition { a -> roleOf[a.userId]?.let { cardUseless(a.perkCode, it) } == true }
                (useless + inDraw.shuffled(random).drop(1)).forEach { lost ->
                    perkActivationRepository.voidIfActive(lost.id ?: error("card has no id"))
                    log.info("[perk] draw lost game={} user={} perk={} useless={}", gameId, lost.userId, lost.perkCode, lost in useless)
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

    /** Users whose night-1 seer check is blocked: ACTIVE 首夜免查 rows bound to [gameId] (any role; a card put back before the game is OWNED, unbound). */
    @Transactional(readOnly = true)
    fun night1CheckImmune(gameId: Int): Set<String> =
        perkActivationRepository.findByGameId(gameId)
            .filter { it.perkCode == PERK_NIGHT1_CHECK_IMMUNITY && it.status == PerkActivationStatus.ACTIVE }
            .mapTo(mutableSetOf()) { it.userId }

    /** The night-1 seer check on [userId] was blocked: their 免查 is used up at game end. Idempotent, ACTIVE only. */
    @Transactional
    fun markCheckImmunityTriggered(gameId: Int, userId: String) {
        perkActivationRepository.markTriggered(gameId, PERK_NIGHT1_CHECK_IMMUNITY, listOf(userId))
    }

    /** Idempotent: only flips triggered_at from NULL, only for ACTIVE holders. */
    @Transactional
    fun markNight1Triggered(gameId: Int, userIds: Set<String>) {
        if (userIds.isEmpty()) return
        NIGHT1_PERK_CODES.forEach { perkActivationRepository.markTriggered(gameId, it, userIds) }
    }

    /**
     * The player leaves [roomId] before its game (leave, kick, stale-room sweep): a chosen card goes
     * back to OWNED, a role pick is refunded. Game-bound rows are excluded: they belong to game-end
     * settlement. The in-memory gameId filter only saves work; the real gate is the conditional
     * UPDATE — a game start that binds the row after this read wins (audit #6).
     */
    @Transactional
    fun releaseForUser(roomId: Int, userId: String) {
        perkActivationRepository.findByRoomIdAndStatus(roomId, PerkActivationStatus.ACTIVE)
            .filter { it.userId == userId && it.gameId == null }
            .forEach {
                if (it.perkCode in KEPT_PERK_CODES) perkActivationRepository.returnIfUnbound(it.id ?: error("card has no id"))
                else refundActivation(it)
            }
    }

    /** Pre-game refund of a role pick (kick, sweep, role-pick change): only an unbound card. */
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

    /**
     * The caller's own role-pick row for [gameId] (any status), or null. Owner-only data.
     * noSeats: no [dealt] role is in the card's camp (the host took it off the board), so there was no draw.
     */
    @Transactional(readOnly = true)
    fun myRolePick(gameId: Int, userId: String, dealt: Collection<PlayerRole>): Map<String, Any>? {
        val a = perkActivationRepository.findByGameId(gameId)
            .firstOrNull { it.userId == userId && isRolePickCode(it.perkCode) } ?: return null
        val choice = RolePickChoice.fromPerkCode(a.perkCode) ?: return null
        return mapOf(
            "choice" to choice.name, "tookEffect" to (a.triggeredAt != null),
            "noSeats" to dealt.none { choice.matches(it) }, "price" to a.pricePaid,
        )
    }
}

class PerkNotFoundException(message: String) : RuntimeException(message)
class PerkNotOwnedException(message: String) : RuntimeException(message)
class PerkChoiceException(message: String) : RuntimeException(message)
/** A buy with no usable request id, or a used id sent for another card. */
class PerkRequestInvalidException(message: String) : RuntimeException(message)
class PerksDisabledException(message: String) : RuntimeException(message)
class InsufficientCreditsException(message: String) : RuntimeException(message)
