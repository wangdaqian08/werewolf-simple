package com.werewolf.unit.model

import com.werewolf.model.LearnedSkill
import com.werewolf.model.PlayerRole
import com.werewolf.model.RolePickChoice
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class PlayerRoleTest {

    @Test
    fun `only WEREWOLF, the two wolf kings, MECHANICAL_WOLF, GARGOYLE and WOLF_BEAUTY are in the wolf camp`() {
        assertThat(PlayerRole.entries.filter { it.isWolf })
            .containsExactlyInAnyOrder(
                PlayerRole.WEREWOLF, PlayerRole.WHITE_WOLF_KING, PlayerRole.BLACK_WOLF_KING, PlayerRole.MECHANICAL_WOLF, PlayerRole.GARGOYLE,
                PlayerRole.WOLF_BEAUTY,
            )
    }

    @Test
    fun `WOLF_BEAUTY is a pack wolf with no god, shot or learned skill`() {
        val r = PlayerRole.WOLF_BEAUTY
        assertThat(r.isWolf).isTrue()
        assertThat(r.isPackWolf).isTrue()
        assertThat(r.isGod).isFalse()
        assertThat(r.shootsOnDeath).isFalse()
        assertThat(r.learnedSkill).isEqualTo(LearnedSkill.NONE)
    }

    @Test
    fun `only HUNTER and BLACK_WOLF_KING shoot on death`() {
        assertThat(PlayerRole.entries.filter { it.shootsOnDeath })
            .containsExactlyInAnyOrder(PlayerRole.HUNTER, PlayerRole.BLACK_WOLF_KING)
    }

    @Test
    fun `BLACK_WOLF_KING is not a god`() {
        assertThat(PlayerRole.BLACK_WOLF_KING.isGod).isFalse()
    }

    @Test
    fun `the gods are SEER, WITCH, HUNTER, GUARD, IDIOT, MEDIUM, KNIGHT and GRAVEKEEPER - the villager is not a god`() {
        assertThat(PlayerRole.entries.filter { it.isGod })
            .containsExactlyInAnyOrder(PlayerRole.SEER, PlayerRole.WITCH, PlayerRole.HUNTER, PlayerRole.GUARD, PlayerRole.IDIOT, PlayerRole.MEDIUM, PlayerRole.KNIGHT, PlayerRole.GRAVEKEEPER)
    }

    @Test
    fun `KNIGHT is a god with no learned skill`() {
        val knight = PlayerRole.KNIGHT
        assertThat(knight.isGod).isTrue()
        assertThat(knight.isWolf).isFalse()
        assertThat(knight.isPackWolf).isFalse()
        assertThat(knight.shootsOnDeath).isFalse()
        assertThat(knight.learnedSkill).isEqualTo(LearnedSkill.NONE)
    }

    @Test
    fun `GRAVEKEEPER is a god with no learned skill`() {
        val gravekeeper = PlayerRole.GRAVEKEEPER
        assertThat(gravekeeper.isGod).isTrue()
        assertThat(gravekeeper.isWolf).isFalse()
        assertThat(gravekeeper.isPackWolf).isFalse()
        assertThat(gravekeeper.shootsOnDeath).isFalse()
        assertThat(gravekeeper.learnedSkill).isEqualTo(LearnedSkill.NONE)
    }

    @Test
    fun `G1 - GARGOYLE is a wolf but not a pack wolf, with no learned skill`() {
        val gargoyle = PlayerRole.GARGOYLE
        assertThat(gargoyle.isWolf).isTrue()
        assertThat(gargoyle.isPackWolf).isFalse()
        assertThat(gargoyle.isGod).isFalse()
        assertThat(gargoyle.shootsOnDeath).isFalse()
        assertThat(gargoyle.learnedSkill).isEqualTo(LearnedSkill.NONE)
    }

    @Test
    fun `isPackWolf excludes the mechanical wolf and the gargoyle`() {
        assertThat(PlayerRole.entries.filter { it.isPackWolf })
            .containsExactlyInAnyOrder(PlayerRole.WEREWOLF, PlayerRole.WHITE_WOLF_KING, PlayerRole.BLACK_WOLF_KING, PlayerRole.WOLF_BEAUTY)
    }

    @Test
    fun `learnedSkill table`() {
        assertThat(PlayerRole.MEDIUM.learnedSkill).isEqualTo(LearnedSkill.CHECK_ROLE)
        assertThat(PlayerRole.SEER.learnedSkill).isEqualTo(LearnedSkill.CHECK_ALIGNMENT)
        assertThat(PlayerRole.WITCH.learnedSkill).isEqualTo(LearnedSkill.POISON)
        assertThat(PlayerRole.GUARD.learnedSkill).isEqualTo(LearnedSkill.PROTECT)
        assertThat(PlayerRole.HUNTER.learnedSkill).isEqualTo(LearnedSkill.SHOOT)
        assertThat(PlayerRole.BLACK_WOLF_KING.learnedSkill).isEqualTo(LearnedSkill.SHOOT)
        listOf(PlayerRole.VILLAGER, PlayerRole.IDIOT, PlayerRole.WEREWOLF, PlayerRole.WHITE_WOLF_KING, PlayerRole.MECHANICAL_WOLF)
            .forEach { assertThat(it.learnedSkill).isEqualTo(LearnedSkill.NONE) }
    }

    @Test
    fun `MIXED_BLOOD is a plain villager-side role with its own camp for the role-pick card`() {
        val r = PlayerRole.MIXED_BLOOD
        assertThat(r.isWolf).isFalse()
        assertThat(r.isGod).isFalse()
        assertThat(r.isPackWolf).isFalse()
        assertThat(r.learnedSkill).isEqualTo(LearnedSkill.NONE)
        assertThat(RolePickChoice.campOf(r)).isEqualTo(RolePickChoice.MIXED_BLOOD)
        assertThat(RolePickChoice.VILLAGER.matches(r)).isFalse()
        assertThat(RolePickChoice.MIXED_BLOOD.matches(r)).isTrue()
        assertThat(RolePickChoice.fromPerkCode("ROLE_PICK_MIXED_BLOOD")).isEqualTo(RolePickChoice.MIXED_BLOOD)
    }
}
