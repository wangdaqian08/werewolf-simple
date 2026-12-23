package com.werewolf.unit.game

import com.werewolf.game.speech.DayOrderChoice
import com.werewolf.game.speech.OrderKind
import com.werewolf.game.speech.OrderSide
import com.werewolf.game.speech.dayOrderChoice
import com.werewolf.model.GamePlayer
import com.werewolf.model.PlayerRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Which day speech orders may be chosen, from last night's dead and the living sheriff.
 * The owner's table of 2026-12-23: 12 seats, the sheriff is seat 5 where a test has one.
 * Left = seat numbers going down, right = going up (the seat grid on screen).
 */
class DayOrderTest {

    private fun choice(lastNight: Set<Int> = emptySet(), sheriff: Int? = null, earlierDead: Set<Int> = emptySet(), seats: Int = 12): DayOrderChoice {
        val players = (1..seats).map { seat ->
            GamePlayer(gameId = 1, userId = "u$seat", seatIndex = seat, role = PlayerRole.VILLAGER)
                .also { it.alive = seat !in lastNight && seat !in earlierDead }
        }
        return dayOrderChoice(players, sheriff?.let { "u$it" }, lastNight.map { "u$it" }.toSet())
    }

    /** "LEFT" or "LEFT@9" (the seat to tap first) → the order as seats. */
    private fun DayOrderChoice.asSeats() = options.associate { o ->
        (o.side.name + (o.anchorUserId?.let { "@" + it.drop(1) } ?: "")) to o.order.map { it.drop(1).toInt() }
    }

    @Test
    fun `one death - 死左 and 死右 from the two seats beside the dead, with or without a sheriff`() {
        val noSheriff = choice(lastNight = setOf(10))
        assertThat(noSheriff.kind).isEqualTo(OrderKind.DEAD)
        assertThat(noSheriff.lastNightDead).containsExactly("u10")
        assertThat(noSheriff.asSeats()).containsExactlyEntriesOf(mapOf(
            "LEFT" to listOf(9, 8, 7, 6, 5, 4, 3, 2, 1, 12, 11),
            "RIGHT" to listOf(11, 12, 1, 2, 3, 4, 5, 6, 7, 8, 9),
        ))

        val withSheriff = choice(lastNight = setOf(10), sheriff = 5)
        assertThat(withSheriff.kind).isEqualTo(OrderKind.DEAD)
        assertThat(withSheriff.asSeats()).containsExactlyEntriesOf(mapOf(
            "LEFT" to listOf(9, 8, 7, 6, 4, 3, 2, 1, 12, 11, 5),
            "RIGHT" to listOf(11, 12, 1, 2, 3, 4, 6, 7, 8, 9, 5),
        ))
    }

    @Test
    fun `sheriff - two deaths side by side give 警左 and 警右, not 死左 and 死右`() {
        val c = choice(lastNight = setOf(10, 11), sheriff = 5)
        assertThat(c.kind).isEqualTo(OrderKind.SHERIFF)
        assertThat(c.lastNightDead).containsExactly("u10", "u11")
        assertThat(c.asSeats()).containsExactlyEntriesOf(mapOf(
            "LEFT" to listOf(4, 3, 2, 1, 12, 9, 8, 7, 6, 5),
            "RIGHT" to listOf(6, 7, 8, 9, 12, 1, 2, 3, 4, 5),
        ))
    }

    @Test
    fun `sheriff - deaths apart and a night with no death give 警左 and 警右`() {
        val apart = choice(lastNight = setOf(9, 11), sheriff = 5)
        assertThat(apart.kind).isEqualTo(OrderKind.SHERIFF)
        assertThat(apart.asSeats()["LEFT"]).startsWith(4, 3, 2).endsWith(5)
        assertThat(apart.asSeats()["RIGHT"]).startsWith(6, 7, 8).endsWith(5)

        val none = choice(sheriff = 5)
        assertThat(none.kind).isEqualTo(OrderKind.SHERIFF)
        assertThat(none.lastNightDead).isEmpty()
        assertThat(none.asSeats()).containsExactlyEntriesOf(mapOf(
            "LEFT" to listOf(4, 3, 2, 1, 12, 11, 10, 9, 8, 7, 6, 5),
            "RIGHT" to listOf(6, 7, 8, 9, 10, 11, 12, 1, 2, 3, 4, 5),
        ))
    }

    @Test
    fun `no sheriff - deaths side by side give 死左 and 死右 from the two ends of the block`() {
        val c = choice(lastNight = setOf(10, 11))
        assertThat(c.kind).isEqualTo(OrderKind.DEAD)
        assertThat(c.asSeats()).containsExactlyEntriesOf(mapOf(
            "LEFT" to listOf(9, 8, 7, 6, 5, 4, 3, 2, 1, 12),
            "RIGHT" to listOf(12, 1, 2, 3, 4, 5, 6, 7, 8, 9),
        ))
    }

    @Test
    fun `no sheriff - side by side also across the last seat and seat 1, and across a seat that went out earlier`() {
        val wrap = choice(lastNight = setOf(12, 1))
        assertThat(wrap.kind).isEqualTo(OrderKind.DEAD)
        assertThat(wrap.asSeats()["LEFT"]).startsWith(11, 10, 9)
        assertThat(wrap.asSeats()["RIGHT"]).startsWith(2, 3, 4)

        // 9 and 11 died last night, 10 went out on an earlier day: nobody living sits between them.
        val gap = choice(lastNight = setOf(9, 11), earlierDead = setOf(10))
        assertThat(gap.kind).isEqualTo(OrderKind.DEAD)
        assertThat(gap.lastNightDead).containsExactly("u9", "u11")
        assertThat(gap.asSeats()["LEFT"]).startsWith(8, 7, 6)
        assertThat(gap.asSeats()["RIGHT"]).startsWith(12, 1, 2)
    }

    @Test
    fun `no sheriff - deaths apart - tap one of last night's dead, then 死左 or 死右 beside that one`() {
        val c = choice(lastNight = setOf(9, 11))
        assertThat(c.kind).isEqualTo(OrderKind.PICK_DEAD)
        assertThat(c.asSeats()).containsExactlyEntriesOf(mapOf(
            "LEFT@9" to listOf(8, 7, 6, 5, 4, 3, 2, 1, 12, 10),
            "RIGHT@9" to listOf(10, 12, 1, 2, 3, 4, 5, 6, 7, 8),
            "LEFT@11" to listOf(10, 8, 7, 6, 5, 4, 3, 2, 1, 12),
            "RIGHT@11" to listOf(12, 1, 2, 3, 4, 5, 6, 7, 8, 10),
        ))
    }

    @Test
    fun `no sheriff - no death - tap any living player, who speaks first, then the side`() {
        val c = choice(earlierDead = setOf(4), seats = 6)
        assertThat(c.kind).isEqualTo(OrderKind.PICK_PLAYER)
        assertThat(c.options).hasSize(10) // five living seats, two sides each
        assertThat(c.asSeats()["LEFT@3"]).containsExactly(3, 2, 1, 6, 5)
        assertThat(c.asSeats()["RIGHT@3"]).containsExactly(3, 5, 6, 1, 2)
        assertThat(c.asSeats()).doesNotContainKey("LEFT@4")
    }

    @Test
    fun `a seat that went out earlier is skipped and is never one of last night's dead`() {
        val c = choice(lastNight = setOf(3), earlierDead = setOf(2, 4), sheriff = 5)
        assertThat(c.kind).isEqualTo(OrderKind.DEAD)
        assertThat(c.lastNightDead).containsExactly("u3")
        // Left of 3 the first living seat is 1; right of it the first living seat is the sheriff, who speaks last.
        assertThat(c.asSeats()["LEFT"]).startsWith(1, 12, 11).endsWith(6, 5)
        assertThat(c.asSeats()["RIGHT"]).startsWith(6, 7, 8).endsWith(1, 5)
    }

    @Test
    fun `left comes before right in every pair of options`() {
        assertThat(choice(lastNight = setOf(10)).options.map { it.side }).containsExactly(OrderSide.LEFT, OrderSide.RIGHT)
        assertThat(choice(lastNight = setOf(9, 11)).options.map { it.side })
            .containsExactly(OrderSide.LEFT, OrderSide.RIGHT, OrderSide.LEFT, OrderSide.RIGHT)
    }
}
