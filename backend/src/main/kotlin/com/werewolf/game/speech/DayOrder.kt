package com.werewolf.game.speech

import com.werewolf.model.GamePlayer

/** Which way the speeches go round the seats, as the seat grid shows them: LEFT = seat numbers going down, RIGHT = going up. */
enum class OrderSide { LEFT, RIGHT }

/**
 * How the day order is chosen today:
 * - DEAD: two orders, from the two living seats beside last night's dead (死左 / 死右);
 * - SHERIFF: two orders, from the two living seats beside the sheriff (警左 / 警右);
 * - PICK_DEAD: one of last night's dead is tapped first, then 死左 / 死右 beside that one;
 * - PICK_PLAYER: a living player is tapped, who speaks first, then the side.
 */
enum class OrderKind { DEAD, SHERIFF, PICK_DEAD, PICK_PLAYER }

/** One order that may be chosen. [anchorUserId] is the seat to tap first (PICK kinds), else null. */
data class OrderOption(val side: OrderSide, val anchorUserId: String?, val order: List<String>)

/** [lastNightDead] in seat order; [options] left before right. */
data class DayOrderChoice(val kind: OrderKind, val lastNightDead: List<String>, val options: List<OrderOption>)

/**
 * The orders that may be chosen today, from [lastNightDead] and the living sheriff ([sheriffId], null
 * when nobody alive holds the badge):
 *
 * | Last night              | Sheriff alive | No sheriff                          |
 * |-------------------------|---------------|-------------------------------------|
 * | one death               | DEAD          | DEAD                                |
 * | several, side by side   | SHERIFF       | DEAD, from the two ends of the block |
 * | several, apart          | SHERIFF       | PICK_DEAD                           |
 * | no death                | SHERIFF       | PICK_PLAYER                         |
 *
 * Two dead are side by side when no living player sits between them: the last seat and seat 1 are,
 * and so are two with only earlier-dead seats between them. An order starts at the first living seat
 * beside its anchor and goes once round the living; a living sheriff is taken out and speaks last.
 */
fun dayOrderChoice(players: List<GamePlayer>, sheriffId: String?, lastNightDead: Set<String>): DayOrderChoice {
    val ring = players.sortedBy { it.seatIndex }
    val living = ring.filter { it.alive }.map { it.userId }
    val dead = ring.filter { !it.alive && it.userId in lastNightDead }.map { it.userId }

    /** The first living seat to one [side] of [userId], who may be dead or alive. */
    fun beside(userId: String, side: OrderSide): String? {
        val at = ring.indexOfFirst { it.userId == userId }
        val step = if (side == OrderSide.RIGHT) 1 else -1
        return (1 until ring.size).map { ring[Math.floorMod(at + it * step, ring.size)] }.firstOrNull { it.alive }?.userId
    }

    fun run(start: String, side: OrderSide): List<String> {
        val seats = if (side == OrderSide.RIGHT) living else living.reversed()
        val i = seats.indexOf(start)
        val round = seats.drop(i) + seats.take(i)
        return if (sheriffId != null) round - sheriffId + sheriffId else round
    }

    /** 左 and 右 beside [anchor]; [tap] when the chooser has to tap that seat first. */
    fun besideOptions(anchor: String, tap: Boolean) = OrderSide.entries.mapNotNull { side ->
        beside(anchor, side)?.let { OrderOption(side, anchor.takeIf { tap }, run(it, side)) }
    }

    // One block = the dead who share the same living neighbour on each side.
    val blocks = dead.groupBy { beside(it, OrderSide.LEFT) to beside(it, OrderSide.RIGHT) }.values
    return when {
        sheriffId != null && dead.size != 1 -> DayOrderChoice(OrderKind.SHERIFF, dead, besideOptions(sheriffId, tap = false))
        blocks.size == 1 -> DayOrderChoice(OrderKind.DEAD, dead, besideOptions(dead.first(), tap = false))
        blocks.isEmpty() -> DayOrderChoice(
            OrderKind.PICK_PLAYER, dead,
            living.flatMap { p -> OrderSide.entries.map { OrderOption(it, p, run(p, it)) } },
        )
        else -> DayOrderChoice(OrderKind.PICK_DEAD, dead, dead.flatMap { besideOptions(it, tap = true) })
    }
}
