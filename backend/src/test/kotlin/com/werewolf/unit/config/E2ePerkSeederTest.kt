package com.werewolf.unit.config

import com.werewolf.config.E2ePerkSeeder
import com.werewolf.model.Perk
import com.werewolf.repository.PerkRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argThat
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.springframework.boot.DefaultApplicationArguments

class E2ePerkSeederTest {

    @Test
    fun `inserts only the missing catalog rows, with the production prices (V19, V36, V45, V48, V49, V50)`() {
        val repo = mock<PerkRepository> {
            on { existsById(any()) } doReturn false
            on { existsById("ROLE_PICK_GOD") } doReturn true
        }

        E2ePerkSeeder(repo).run(DefaultApplicationArguments())

        val saved = argumentCaptor<Perk>()
        verify(repo, times(8)).save(saved.capture())
        assertThat(saved.allValues.associate { it.perkCode to it.priceCredits }).isEqualTo(
            mapOf("NIGHT1_IMMUNITY" to 50, "NIGHT1_KNIFE_IMMUNITY" to 30, "NIGHT1_POISON_IMMUNITY" to 20, "VOTE_INSIGHT" to 150, "ROLE_PICK_WOLF" to 30, "ROLE_PICK_VILLAGER" to 10, "ROLE_PICK_MIXED_BLOOD" to 30, "NIGHT1_CHECK_IMMUNITY" to 20),
        )
        verify(repo, never()).save(argThat { perkCode == "ROLE_PICK_GOD" })
    }

    @Test
    fun `VOTE_INSIGHT is named 本局VIP, with the same name and description as V55`() {
        val vip = E2ePerkSeeder.CATALOG.single { it.perkCode == "VOTE_INSIGHT" }
        val v55 = org.springframework.core.io.ClassPathResource("db/migration/V55__vip_perk_name.sql")
            .getContentAsString(Charsets.UTF_8)

        assertThat(vip.name).isEqualTo("本局VIP")
        assertThat(vip.description).contains("对局倾向").contains("超长发言时长")
        assertThat(v55).contains("'${vip.name}'").contains("'${vip.description}'")
    }
}
