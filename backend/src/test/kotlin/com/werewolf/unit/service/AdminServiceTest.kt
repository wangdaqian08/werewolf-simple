package com.werewolf.unit.service

import com.werewolf.config.AdminProperties
import com.werewolf.model.User
import com.werewolf.repository.UserRepository
import com.werewolf.service.AdminPinLockedException
import com.werewolf.service.AdminPinNotConfiguredException
import com.werewolf.service.AdminService
import com.werewolf.service.WalletService
import com.werewolf.service.WrongAdminPinException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Duration
import java.time.Instant
import java.util.Optional

class AdminServiceTest {

    private val admin = "google:admin"
    private fun props(pin: String = "1234", userIds: List<String> = listOf(admin)) =
        AdminProperties(pin = pin, userIds = userIds, maxGrant = 100, maxWrongPins = 5, pinLockoutMinutes = 15)

    @Test
    fun `a guest id can never be configured as admin, because anyone can log in as any guest`() {
        for (guest in listOf("guest:ray", "GUEST:Ray")) {
            assertThrows(IllegalArgumentException::class.java) {
                AdminService(props(userIds = listOf(admin, guest)), mock<UserRepository>(), mock<WalletService>())
            }
        }
    }

    @Test
    fun `only the configured ids are admin, and none configured means nobody is`() {
        val service = AdminService(props(), mock<UserRepository>(), mock<WalletService>())
        assertTrue(service.isAdmin(admin))
        assertFalse(service.isAdmin("guest:ray"))
        assertFalse(AdminService(props(userIds = emptyList()), mock<UserRepository>(), mock<WalletService>()).isAdmin(admin))
    }

    @Test
    fun `ADMIN_USER_IDS binds as a trimmed comma list, and blank as no admin`() {
        fun bind(ids: String): List<String> = Binder(
            MapConfigurationPropertySource(
                mapOf(
                    "werewolf.admin.pin" to "", "werewolf.admin.user-ids" to ids, "werewolf.admin.max-grant" to "100",
                    "werewolf.admin.max-wrong-pins" to "5", "werewolf.admin.pin-lockout-minutes" to "15",
                ),
            ),
        ).bind("werewolf.admin", AdminProperties::class.java).get().userIds
        assertEquals(emptyList<String>(), bind(""))
        assertEquals(listOf("google:1", "wechat:2"), bind("google:1, wechat:2"))
    }

    @Test
    fun `with no ADMIN_PIN set, every grant is refused, even an empty PIN`() {
        val wallet = mock<WalletService>()
        val service = AdminService(props(pin = ""), mock<UserRepository>(), wallet)

        assertThrows(AdminPinNotConfiguredException::class.java) {
            service.grant(admin, "guest:alice", 10, "")
        }
        verify(wallet, never()).credit(any(), any(), any(), any(), any(), any(), any())
    }

    @Test
    fun `five wrong PINs lock grants for 15 minutes, even with the right PIN`() {
        val users = mock<UserRepository>()
        whenever(users.findById("guest:alice")).thenReturn(Optional.of(User(userId = "guest:alice", nickname = "alice")))
        val wallet = mock<WalletService>()
        val service = AdminService(props(), users, wallet)
        var now = Instant.parse("2026-11-02T10:00:00Z")
        service.clock = { now }

        repeat(5) {
            assertThrows(WrongAdminPinException::class.java) { service.grant(admin, "guest:alice", 10, "0000") }
        }
        assertThrows(AdminPinLockedException::class.java) { service.grant(admin, "guest:alice", 10, "1234") }
        verify(wallet, never()).credit(any(), any(), any(), any(), any(), any(), any())

        now = now.plus(Duration.ofMinutes(15))
        service.grant(admin, "guest:alice", 10, "1234")
        verify(wallet).credit(anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())
    }
}
