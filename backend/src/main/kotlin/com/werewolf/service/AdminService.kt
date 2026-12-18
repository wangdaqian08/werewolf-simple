package com.werewolf.service

import com.werewolf.config.AdminProperties
import com.werewolf.model.CreditTxType
import com.werewolf.repository.UserRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant

data class AdminPlayer(val userId: String, val nickname: String, val balance: Int)

class NotAdminException : RuntimeException("Admin only")
class AdminPinNotConfiguredException : RuntimeException("Admin PIN is not configured")
class WrongAdminPinException : RuntimeException("Wrong PIN")
class AdminPinLockedException : RuntimeException("Too many wrong PINs, try again later")
class InvalidGrantAmountException(max: Int) : RuntimeException("Amount must be between 1 and $max")
class PlayerNotFoundException : RuntimeException("Player not found")

/**
 * Admin credit grants: only the ids in werewolf.admin.user-ids, confirmed with
 * the 4-digit PIN from ADMIN_PIN, to players that already exist in the users
 * table. A grant is at most werewolf.admin.max-grant; there is no daily or
 * balance cap.
 */
@Service
class AdminService(
    private val adminProperties: AdminProperties,
    private val userRepository: UserRepository,
    private val walletService: WalletService,
) {
    internal var clock: () -> Instant = Instant::now // tests move time forward
    // shortcut: in-memory, so a restart resets it and it is per instance; fine while prod runs one backend.
    private var wrongPins = 0
    private var lockedUntil: Instant = Instant.EPOCH

    init {
        // Anyone can log in as any guest by typing its nickname, so a guest admin has no protection.
        require(adminProperties.userIds.none { it.startsWith("guest:", ignoreCase = true) }) {
            "werewolf.admin.user-ids must not contain guest ids: ${adminProperties.userIds}"
        }
    }

    fun isAdmin(userId: String): Boolean = userId in adminProperties.userIds

    val maxGrant: Int get() = adminProperties.maxGrant

    @Transactional(readOnly = true)
    fun searchPlayers(adminId: String, query: String): List<AdminPlayer> {
        requireAdmin(adminId)
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        return userRepository.findTop20ByNicknameContainingIgnoreCaseOrderByNicknameAsc(q)
            .map { AdminPlayer(it.userId, it.nickname, walletService.balance(it.userId)) }
    }

    /** Credits [amount] to [targetUserId] and returns the player's new balance. */
    @Transactional
    fun grant(adminId: String, targetUserId: String, amount: Int, pin: String): AdminPlayer {
        requireAdmin(adminId)
        val expected = adminProperties.pin
        if (expected.isBlank()) throw AdminPinNotConfiguredException()
        checkPin(pin, expected)
        if (amount !in 1..adminProperties.maxGrant) throw InvalidGrantAmountException(adminProperties.maxGrant)
        val player = userRepository.findById(targetUserId).orElseThrow { PlayerNotFoundException() }
        val balance = walletService.credit(targetUserId, amount, CreditTxType.ADMIN_GRANT, note = adminId)
        return AdminPlayer(player.userId, player.nickname, balance)
    }

    @Synchronized
    private fun checkPin(pin: String, expected: String) {
        if (clock().isBefore(lockedUntil)) throw AdminPinLockedException()
        // Constant-time compare so response timing does not leak PIN digits.
        if (MessageDigest.isEqual(pin.toByteArray(), expected.toByteArray())) {
            wrongPins = 0
            return
        }
        if (++wrongPins >= adminProperties.maxWrongPins) {
            wrongPins = 0
            lockedUntil = clock().plus(Duration.ofMinutes(adminProperties.pinLockoutMinutes))
        }
        throw WrongAdminPinException()
    }

    private fun requireAdmin(userId: String) {
        if (!isAdmin(userId)) throw NotAdminException()
    }
}
