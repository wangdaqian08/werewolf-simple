package com.werewolf.unit.service

import com.werewolf.model.PlayerRole
import com.werewolf.service.KEPT_PERK_CODES
import com.werewolf.service.PERK_NIGHT1_CHECK_IMMUNITY
import com.werewolf.service.PERK_NIGHT1_IMMUNITY
import com.werewolf.service.PERK_NIGHT1_KNIFE_IMMUNITY
import com.werewolf.service.PERK_NIGHT1_POISON_IMMUNITY
import com.werewolf.service.PERK_VOTE_INSIGHT
import com.werewolf.service.cardUseless
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Guard: every role is classified for every kept card. A new role in [PlayerRole] or a new code in
 * [KEPT_PERK_CODES] fails this test until it is added below (decide whether each card can ever help
 * each role on night 1).
 */
class CardUselessTest {

    /** Role → the cards that can never help it, so it stays out of the draw (owner 2026-12-19). */
    private val expected: Map<PlayerRole, Set<String>> = mapOf(
        PlayerRole.WEREWOLF to emptySet(),
        PlayerRole.VILLAGER to emptySet(),
        PlayerRole.SEER to setOf(PERK_NIGHT1_CHECK_IMMUNITY), // cannot check himself
        PlayerRole.WITCH to setOf(PERK_NIGHT1_POISON_IMMUNITY), // cannot poison herself
        PlayerRole.HUNTER to emptySet(),
        PlayerRole.GUARD to emptySet(),
        PlayerRole.IDIOT to emptySet(),
        PlayerRole.WHITE_WOLF_KING to emptySet(),
        PlayerRole.BLACK_WOLF_KING to emptySet(),
        PlayerRole.MECHANICAL_WOLF to emptySet(),
        PlayerRole.MEDIUM to emptySet(),
        PlayerRole.KNIGHT to emptySet(),
        PlayerRole.GRAVEKEEPER to emptySet(),
        PlayerRole.GARGOYLE to emptySet(),
        PlayerRole.WOLF_BEAUTY to setOf(PERK_NIGHT1_KNIFE_IMMUNITY), // cannot be knifed
        PlayerRole.MIXED_BLOOD to emptySet(),
    )

    @Test
    fun `every kept card was classified for every role`() {
        // A new card fails here: decide for each role in [expected] whether it can ever help, then add it.
        assertThat(KEPT_PERK_CODES).containsExactlyInAnyOrder(
            PERK_NIGHT1_IMMUNITY, PERK_NIGHT1_KNIFE_IMMUNITY, PERK_NIGHT1_POISON_IMMUNITY, PERK_NIGHT1_CHECK_IMMUNITY,
            PERK_VOTE_INSIGHT, // 本局VIP helps every role (owner 2026-12-20): never drawn, never VOID
        )
    }

    @Test
    fun `every role is classified for every kept card`() {
        assertThat(expected.keys).containsExactlyInAnyOrderElementsOf(PlayerRole.entries)
        PlayerRole.entries.forEach { role ->
            KEPT_PERK_CODES.forEach { code ->
                assertThat(cardUseless(code, role)).`as`("$code for $role").isEqualTo(code in expected.getValue(role))
            }
        }
    }
}
