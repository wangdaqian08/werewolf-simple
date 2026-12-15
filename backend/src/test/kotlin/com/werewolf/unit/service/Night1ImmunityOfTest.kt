package com.werewolf.unit.service

import com.werewolf.model.PerkActivation
import com.werewolf.service.PERK_NIGHT1_IMMUNITY
import com.werewolf.service.PERK_NIGHT1_KNIFE_IMMUNITY
import com.werewolf.service.PERK_NIGHT1_POISON_IMMUNITY
import com.werewolf.service.night1ImmunityOf
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class Night1ImmunityOfTest {

    private fun row(user: String, code: String) =
        PerkActivation(roomId = 1, userId = user, perkCode = code, pricePaid = 10)

    @Test
    fun `each code maps to its own sets and a role-pick code is ignored`() {
        val r = night1ImmunityOf(
            listOf(
                row("both", PERK_NIGHT1_IMMUNITY),
                row("knife", PERK_NIGHT1_KNIFE_IMMUNITY),
                row("poison", PERK_NIGHT1_POISON_IMMUNITY),
                row("pick", "ROLE_PICK_WOLF"),
            ),
        )
        assertThat(r.knife).containsExactlyInAnyOrder("both", "knife")
        assertThat(r.poison).containsExactlyInAnyOrder("both", "poison")
    }
}
