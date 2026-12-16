package com.werewolf.unit.service

import com.werewolf.service.Night1Immunity
import com.werewolf.dto.*
import com.werewolf.model.*
import com.werewolf.service.PlayerReviewBuilder
import com.werewolf.service.RewardBreakdown
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import tools.jackson.module.kotlin.jacksonObjectMapper

/**
 * One player's replay (玩家视角复盘). Same board as [GameReviewBuilderTest], seats 1-9:
 * w1, w2 (狼人), king (白狼王), seer, witch, guard, hunter, idiot, v (村民).
 */
class PlayerReviewBuilderTest {

    private val gameId = 1
    private val mapper = jacksonObjectMapper()

    private val roster = listOf(
        "w1" to PlayerRole.WEREWOLF, "w2" to PlayerRole.WEREWOLF, "king" to PlayerRole.WHITE_WOLF_KING,
        "seer" to PlayerRole.SEER, "witch" to PlayerRole.WITCH, "guard" to PlayerRole.GUARD,
        "hunter" to PlayerRole.HUNTER, "idiot" to PlayerRole.IDIOT, "v" to PlayerRole.VILLAGER,
    )

    /** [diedDay]: userId → day of death (a night-N kill and a day-N exile are both day N). */
    private fun board(diedDay: Map<String, Int> = emptyMap()) =
        roster.mapIndexed { i, (id, role) ->
            GamePlayer(gameId = gameId, userId = id, seatIndex = i + 1, role = role).also { p ->
                diedDay[id]?.let { p.alive = false; p.diedDay = it }
            }
        }

    /** Default role and camp null: the seat the viewer never worked out. */
    private fun seat(id: String, role: PlayerRole? = null, camp: KnownCamp? = null) =
        board().first { it.userId == id }.let { PlayerSeat(id, "N-$id", it.seatIndex, role, camp) }

    private fun night(day: Int, block: NightPhase.() -> Unit = {}) =
        NightPhase(gameId = gameId, dayNumber = day).also { it.subPhase = NightSubPhase.COMPLETE; it.block() }

    private fun event(type: String, payload: Map<String, Any?>) =
        GameEvent(gameId = gameId, eventType = type, message = mapper.writeValueAsString(payload))

    private fun nightDeath(day: Int, userId: String) =
        event("NIGHT_DEATH", mapOf("dayNumber" to day, "userId" to userId))

    private fun voteResult(day: Int, eliminated: String?) = event(
        "VOTE_RESULT",
        mapOf(
            "dayNumber" to day,
            "eliminatedUserId" to eliminated,
            "tally" to emptyList<Map<String, Any?>>(),
            "abstainVoters" to emptyList<Map<String, Any?>>(),
        ),
    )

    private fun selfDestruct(day: Int, userId: String, taken: String? = null) = event(
        "SELF_DESTRUCT",
        buildMap {
            put("dayNumber", day)
            put("userId", userId)
            if (taken != null) put("takenUserId", taken)
        },
    )

    private fun idiotReveal(day: Int, userId: String) =
        event("IDIOT_REVEAL", mapOf("dayNumber" to day, "userId" to userId))

    private fun build(
        viewer: String,
        players: List<GamePlayer>,
        nights: List<NightPhase>,
        events: List<GameEvent> = emptyList(),
        perkSaved: Set<String> = emptySet(),
        poisonSaved: Set<String> = emptySet(),
        winner: WinnerSide? = WinnerSide.WEREWOLF,
        rewards: Map<String, Int> = emptyMap(),
        myItems: List<RewardBreakdown.Item> = emptyList(),
    ) = PlayerReviewBuilder.build(
        Game(roomId = 1, hostUserId = "w1").also { it.phase = GamePhase.GAME_OVER; it.winner = winner },
        players, nights, events, Night1Immunity(knife = perkSaved, poison = poisonSaved), viewer, rewards, myItems,
    ) { "N-$it" }

    private fun item(
        reason: RewardReason,
        amount: Int,
        count: Int? = null,
        each: Int? = null,
        onDays: List<Int> = emptyList(),
    ) = RewardBreakdown.Item(reason, amount, count, each, onDays = onDays)

    private fun sheriffResult(day: Int, winner: String?) = event(
        "SHERIFF_RESULT",
        mapOf(
            "dayNumber" to day,
            "winnerUserId" to winner,
            "tally" to emptyList<Map<String, Any?>>(),
            "abstainVoters" to emptyList<Map<String, Any?>>(),
        ),
    )

    private fun hunterShot(day: Int, hunter: String, target: String) = event(
        "HUNTER_SHOT",
        mapOf("dayNumber" to day, "hunterUserId" to hunter, "targetUserId" to target),
    )

    private fun badgeHandover(day: Int, from: String, to: String?) = event(
        "BADGE_HANDOVER",
        buildMap {
            put("dayNumber", day)
            put("fromUserId", from)
            if (to != null) put("toUserId", to)
        },
    )

    @Test
    fun `the reward is the settled total with the working beside it`() {
        val items = listOf(item(RewardReason.WIN, 20), item(RewardReason.SHERIFF, 5, count = 1, each = 5))
        val review = build("w1", board(), listOf(night(1)), rewards = mapOf("w1" to 25), myItems = items)

        assertThat(review.reward!!.total).isEqualTo(25)
        assertThat(review.reward!!.items.map { it.reason to it.amount })
            .containsExactly(RewardReason.WIN to 20, RewardReason.SHERIFF to 5)
    }

    @Test
    fun `the working is dropped when it no longer adds up to what was banked`() {
        // A rate was changed after settlement: the banked total stands, the breakdown goes.
        val review = build(
            "w1", board(), listOf(night(1)),
            rewards = mapOf("w1" to 99), myItems = listOf(item(RewardReason.WIN, 20)),
        )

        assertThat(review.reward).isEqualTo(MyReward(99, emptyList()))
    }

    @Test
    fun `an unsettled game carries no reward at all`() {
        assertThat(build("v", board(), listOf(night(1))).reward).isNull()
    }

    @Test
    fun `the wolf-vote bonus rides on that day's last exile vote`() {
        val items = listOf(
            item(RewardReason.PARTICIPATION, 5),
            item(RewardReason.WOLF_VOTE, 3, count = 1, each = 3, onDays = listOf(1)),
        )
        val review = build(
            "v", board(), listOf(night(1)),
            listOf(voteResult(1, null), voteResult(1, "w2")), rewards = mapOf("v" to 8), myItems = items,
        )

        // Round 1 then the PK: only the day's final word carries the credit.
        assertThat(review.rounds.single().events.filterIsInstance<PlayerDayEvent.Vote>().map { it.points })
            .containsExactly(null, 3)
    }

    @Test
    fun `winning the election is credited on the election itself`() {
        val items = listOf(item(RewardReason.PARTICIPATION, 5), item(RewardReason.SHERIFF, 5, count = 1, each = 5))
        val review = build(
            "v", board(), listOf(night(1)),
            listOf(sheriffResult(1, "v")), rewards = mapOf("v" to 10), myItems = items,
        )

        val vote = review.rounds.single().events.filterIsInstance<PlayerDayEvent.Vote>().single()
        assertThat(vote.points).isEqualTo(5)
    }

    @Test
    fun `the badge pays once, on the event that first put it in my hands`() {
        val items = listOf(item(RewardReason.PARTICIPATION, 5), item(RewardReason.SHERIFF, 5, count = 1, each = 5))
        val review = build(
            "v", board(), listOf(night(1), night(2)),
            listOf(badgeHandover(1, "seer", "v"), badgeHandover(2, "v", "guard")),
            rewards = mapOf("v" to 10), myItems = items,
        )

        val handovers = review.rounds.flatMap { it.events }.filterIsInstance<PlayerDayEvent.BadgeHandover>()
        assertThat(handovers.map { it.points }).containsExactly(5, null)
    }

    @Test
    fun `a villager knows their own role and nobody else's`() {
        val review = build("v", board().shuffled(), listOf(night(1)))

        assertThat(review.me).isEqualTo(seat("v", PlayerRole.VILLAGER))
        assertThat(review.seats.map { it.seatIndex }).containsExactly(1, 2, 3, 4, 5, 6, 7, 8, 9)
        assertThat(review.seats.filter { it.role != null || it.camp != null })
            .containsExactly(seat("v", PlayerRole.VILLAGER))
    }

    @Test
    fun `a villager sleeps through the night and hears a dawn that names the dead, never the cause`() {
        val nights = listOf(night(1) {
            wolfTargetUserId = "hunter"
            seerCheckedUserId = "w1"; seerResultIsWerewolf = true
            witchPoisonTargetUserId = "idiot"
        })
        val review = build("v", board(mapOf("hunter" to 1, "idiot" to 1)), nights, listOf(nightDeath(1, "hunter"), nightDeath(1, "idiot")))

        val n = review.rounds.single().night!!
        assertThat(n.action).isNull()
        // Seats in death order by seat index, with no cause attached and no roles given away.
        assertThat(n.dawn).isEqualTo(PublicDawn(listOf(seat("hunter"), seat("idiot")), saved = null))
    }

    @Test
    fun `a wolf sees the whole wolf team and the night's kill`() {
        val review = build("w1", board(), listOf(night(1) { wolfTargetUserId = "v" }))
        val team = listOf(seat("w1", PlayerRole.WEREWOLF), seat("w2", PlayerRole.WEREWOLF), seat("king", PlayerRole.WHITE_WOLF_KING))

        assertThat(review.rounds.single().night!!.action).isEqualTo(MyNightAction.Wolf(team, seat("v"), selfKill = false))
        assertThat(review.seats.filter { it.role != null }).isEqualTo(team)
    }

    @Test
    fun `the seer learns a camp from each of their own checks and nothing more`() {
        val review = build("seer", board(), listOf(
            night(1) { seerCheckedUserId = "w1"; seerResultIsWerewolf = true },
            night(2) { seerCheckedUserId = "v"; seerResultIsWerewolf = false },
        ))

        assertThat(review.seats.filter { it.camp != null })
            .containsExactly(seat("w1", camp = KnownCamp.WOLF), seat("v", camp = KnownCamp.GOOD))
        assertThat(review.rounds.first().night!!.action)
            .isEqualTo(MyNightAction.Seer(seat("w1", camp = KnownCamp.WOLF), isWerewolf = true))
    }

    @Test
    fun `a night without a seer check has no target and no result`() {
        val review = build("seer", board(), listOf(night(1) { wolfTargetUserId = "v" }))
        assertThat(review.rounds.first().night!!.action).isEqualTo(MyNightAction.Seer(null, isWerewolf = null))
    }

    @Test
    fun `a blocked seer check teaches no camp and shows a null result`() {
        val review = build("seer", board(), listOf(night(1) { seerCheckedUserId = "w1"; seerResultIsWerewolf = null }))

        assertThat(review.seats.filter { it.camp != null }).isEmpty()
        assertThat(review.rounds.first().night!!.action).isEqualTo(MyNightAction.Seer(seat("w1"), isWerewolf = null))
    }

    @Test
    fun `the witch is shown the night's attack before she chooses`() {
        val review = build("witch", board(), listOf(night(1) { wolfTargetUserId = "v"; witchAntidoteUsed = true }))

        assertThat(review.rounds.single().night!!.action)
            .isEqualTo(MyNightAction.Witch(attacked = seat("v"), antidote = seat("v"), poison = null))
    }

    @Test
    fun `the witch sees her night-1 poison was blocked`() {
        fun blocked(day: Int, perk: Set<String>) = (build(
            "witch", board(), (1..day).map { d -> night(d) { if (d == day) witchPoisonTargetUserId = "v" } }, poisonSaved = perk,
        ).rounds.last().night!!.action as MyNightAction.Witch).poisonBlocked
        assertThat(blocked(1, setOf("v"))).isTrue()
        assertThat(blocked(1, emptySet())).isFalse()
        assertThat(blocked(2, setOf("v"))).isFalse()
    }

    @Test
    fun `an old row stamped for the knife does not tell the witch her poison was blocked when it killed`() {
        val review = build(
            "witch", board(mapOf("v" to 1)), listOf(night(1) { witchPoisonTargetUserId = "v" }),
            listOf(nightDeath(1, "v")), poisonSaved = setOf("v"),
        )
        assertThat((review.rounds.single().night!!.action as MyNightAction.Witch).poisonBlocked).isFalse()
    }

    @Test
    fun `only the wolves and the witch are told the attack failed`() {
        val nights = listOf(night(1) { wolfTargetUserId = "v"; guardTargetUserId = "v" })

        assertThat(build("w1", board(), nights).rounds.single().night!!.dawn.saved).isEqualTo(seat("v"))
        assertThat(build("witch", board(), nights).rounds.single().night!!.dawn.saved).isEqualTo(seat("v"))
        // The guard made the save but was never told an attack came, and the village heard a quiet night.
        assertThat(build("guard", board(), nights).rounds.single().night!!.dawn.saved).isNull()
        assertThat(build("v", board(), nights).rounds.single().night!!.dawn.saved).isNull()
    }

    @Test
    fun `dying at dawn ends the replay there, before that day is heard`() {
        val review = build(
            "v",
            board(mapOf("v" to 2)),
            listOf(night(1), night(2) { wolfTargetUserId = "v" }),
            listOf(nightDeath(2, "v"), voteResult(2, "w1")),
        )

        assertThat(review.diedOnDay).isEqualTo(2)
        assertThat(review.rounds.map { it.day }).containsExactly(1, 2)
        assertThat(review.rounds.last().night!!.dawn.deaths).containsExactly(seat("v", PlayerRole.VILLAGER))
        assertThat(review.rounds.last().events).isEmpty()
    }

    @Test
    fun `a night-1 victim still sees the election they stood in before the dawn revealed them`() {
        // With a sheriff, NightOrchestrator defers the night-1 kills and runs the election
        // first, so the victim was alive for that campaign: SHERIFF_RESULT is logged before
        // their NIGHT_DEATH, and the exile vote after it is not theirs to hear.
        val review = build(
            "v", board(mapOf("v" to 1)), listOf(night(1) { wolfTargetUserId = "v" }),
            listOf(sheriffResult(1, "v"), nightDeath(1, "v"), voteResult(1, "w1")),
            rewards = mapOf("v" to 10),
            myItems = listOf(
                item(RewardReason.PARTICIPATION, 5),
                item(RewardReason.SHERIFF, 5, count = 1, each = 5),
            ),
        )

        val election = review.rounds.single().events.filterIsInstance<PlayerDayEvent.Vote>().single()
        assertThat(election.kind).isEqualTo(VoteKind.SHERIFF)
        // Winning it is credited on the election itself, which they can now actually see.
        assertThat(election.points).isEqualTo(5)
    }

    @Test
    fun `being voted out ends the replay on that vote, keeping what came before it`() {
        val review = build(
            "v",
            board(mapOf("v" to 1)),
            listOf(night(1)),
            listOf(idiotReveal(1, "idiot"), voteResult(1, "v"), selfDestruct(1, "w2")),
        )

        // The reveal and the fatal vote are heard; the self-destruct after it is not.
        assertThat(review.rounds.single().events.map { it::class.simpleName }).containsExactly("IdiotReveal", "Vote")
        assertThat(review.seats.first { it.userId == "idiot" }.role).isEqualTo(PlayerRole.IDIOT)
        assertThat(review.seats.first { it.userId == "w2" }.camp).isNull()
    }

    @Test
    fun `my own parting shot outlives the cut, the table's business after me does not`() {
        val review = build(
            "hunter", board(mapOf("hunter" to 2)), listOf(night(1), night(2)),
            listOf(voteResult(2, "hunter"), hunterShot(2, "hunter", "w1"), selfDestruct(2, "w2")),
        )

        // The shot is theirs and they fired it; the wolf's self-destruct after it is not.
        assertThat(review.rounds.last().events.map { it::class.simpleName })
            .containsExactly("Vote", "HunterShot")
    }

    @Test
    fun `a self-destruct tells the table that seat was a wolf`() {
        val review = build("v", board(), listOf(night(1)), listOf(selfDestruct(1, "w2", taken = "seer")))

        assertThat(review.seats.first { it.userId == "w2" }.camp).isEqualTo(KnownCamp.WOLF)
        assertThat(review.seats.first { it.userId == "seer" }.camp).isNull()
    }

    private fun knightDuel(day: Int, knight: String, target: String, targetIsWolf: Boolean) = event(
        "KNIGHT_DUEL",
        mapOf(
            "dayNumber" to day, "knightUserId" to knight, "knightNickname" to "stale", "knightSeatIndex" to 10,
            "targetUserId" to target, "targetNickname" to "stale", "targetSeatIndex" to 1, "targetIsWolf" to targetIsWolf,
        ),
    )

    private fun knightBoard(diedDay: Map<String, Int> = emptyMap()) =
        board(diedDay) + GamePlayer(gameId = gameId, userId = "kn", seatIndex = 10, role = PlayerRole.KNIGHT)
            .also { p -> diedDay["kn"]?.let { p.alive = false; p.diedDay = it } }

    @Test
    fun `player review shows the duel to every viewer`() {
        val duel = knightDuel(1, "kn", "w1", targetIsWolf = true)
        for (viewer in listOf("v", "w2", "kn")) {
            val review = build(viewer, knightBoard(), listOf(night(1)), listOf(duel))

            val shown = review.rounds.single().events.single() as PlayerDayEvent.KnightDuel
            assertThat(shown.knight.userId).isEqualTo("kn")
            assertThat(shown.target.userId).isEqualTo("w1")
            assertThat(shown.targetIsWolf).isTrue()
        }
    }

    @Test
    fun `a duel reveals the knight's role to every viewer and the target only as a camp`() {
        val wolf = build("v", knightBoard(), listOf(night(1)), listOf(knightDuel(1, "kn", "w1", targetIsWolf = true)))
        val knight = wolf.seats.first { it.userId == "kn" }
        assertThat(knight.role).isEqualTo(PlayerRole.KNIGHT)
        assertThat(knight.camp).isNull()
        val target = wolf.seats.first { it.userId == "w1" }
        assertThat(target.role).isNull()
        assertThat(target.camp).isEqualTo(KnownCamp.WOLF)

        val good = build("v", knightBoard(), listOf(night(1)), listOf(knightDuel(1, "kn", "seer", targetIsWolf = false)))
        assertThat(good.seats.first { it.userId == "seer" }.camp).isEqualTo(KnownCamp.GOOD)
    }

    @Test
    fun `a duel that kills the viewer ends their replay on that duel`() {
        val review = build(
            "w1", knightBoard(mapOf("w1" to 1)), listOf(night(1)),
            listOf(knightDuel(1, "kn", "w1", targetIsWolf = true), selfDestruct(1, "w2")),
        )

        assertThat(review.rounds.single().events.map { it::class.simpleName }).containsExactly("KnightDuel")
    }

    @Test
    fun `a player still alive at the end sees every round`() {
        val review = build(
            "v",
            board(mapOf("hunter" to 1)),
            listOf(night(1) { wolfTargetUserId = "hunter" }, night(2)),
            listOf(nightDeath(1, "hunter"), voteResult(2, "w1")),
        )

        assertThat(review.diedOnDay).isNull()
        assertThat(review.rounds.map { it.day }).containsExactly(1, 2)
        assertThat(review.rounds.last().events).hasSize(1)
    }

    private fun mechBoard(diedDay: Map<String, Int> = emptyMap()) = board(diedDay) +
        listOf(
            GamePlayer(gameId = gameId, userId = "mech", seatIndex = 10, role = PlayerRole.MECHANICAL_WOLF)
                .also { p -> p.learnedRole = PlayerRole.SEER; diedDay["mech"]?.let { p.alive = false; p.diedDay = it } },
            GamePlayer(gameId = gameId, userId = "medium", seatIndex = 11, role = PlayerRole.MEDIUM),
        )

    private fun mseat(id: String, role: PlayerRole? = null, camp: KnownCamp? = null) =
        mechBoard().first { it.userId == id }.let { PlayerSeat(id, "N-$id", it.seatIndex, role, camp) }

    @Test
    fun `mechanical wolf review knows only its learned target`() {
        val review = build("mech", mechBoard(), listOf(
            night(1) { wolfTargetUserId = "v"; mechLearnTargetUserId = "seer" },
            night(2) { wolfTargetUserId = "v2"; mechPoisonTargetUserId = "hunter" },
        ))

        assertThat(review.seats.filter { it.role != null })
            .containsExactlyInAnyOrder(mseat("mech", PlayerRole.MECHANICAL_WOLF), mseat("seer", PlayerRole.SEER))
        val n1 = review.rounds[0].night!!
        assertThat(n1.action).isEqualTo(
            MyNightAction.MechWolf(mseat("seer", PlayerRole.SEER), PlayerRole.SEER, null, null, null, null, null),
        )
        // The pack lived, so the mechanical wolf was never told of the attack, nor made it.
        assertThat(n1.dawn.saved).isNull()
        assertThat(review.rounds[1].night!!.action).isEqualTo(
            MyNightAction.MechWolf(null, null, null, null, mseat("hunter"), null, null),
        )
    }

    @Test
    fun `mechanical wolf is told of the attack and holds the kill only when it is the lone killer`() {
        val dead = mapOf("w1" to 1, "w2" to 1, "king" to 1)
        val review = build("mech", mechBoard(dead), listOf(
            night(1),
            night(2) { wolfTargetUserId = "v"; mechGuardTargetUserId = "v" },
        ))

        val n2 = review.rounds[1].night!!
        assertThat((n2.action as MyNightAction.MechWolf).kill).isEqualTo(mseat("v"))
        assertThat(n2.dawn.saved).isEqualTo(mseat("v"))
    }

    @Test
    fun `an alignment check gives the mechanical wolf a camp, not a role`() {
        val review = build("mech", mechBoard(), listOf(
            night(1) { mechLearnTargetUserId = "seer" },
            night(2) { mechCheckTargetUserId = "hunter"; mechCheckResultRole = PlayerRole.HUNTER },
        ))

        assertThat(review.rounds[1].night!!.action)
            .isEqualTo(MyNightAction.MechWolf(null, null, mseat("hunter", camp = KnownCamp.GOOD), null, null, null, null))
    }

    @Test
    fun `pack review does not reveal the mechanical wolf`() {
        val review = build("w1", mechBoard(), listOf(night(1) { wolfTargetUserId = "v" }))

        assertThat(review.seats.filter { it.role != null }.map { it.userId }).containsExactlyInAnyOrder("w1", "w2", "king")
        assertThat((review.rounds.single().night!!.action as MyNightAction.Wolf).teammates.map { it.userId })
            .containsExactly("w1", "w2", "king")
    }

    @Test
    fun `a pack kill of the mechanical wolf is not a self-kill to the pack`() {
        val review = build("w1", mechBoard(), listOf(night(1) { wolfTargetUserId = "mech" }))

        assertThat((review.rounds.single().night!!.action as MyNightAction.Wolf).selfKill).isFalse()
    }

    @Test
    fun `medium review shows the role it was told`() {
        val review = build("medium", mechBoard(), listOf(night(1) { mediumCheckedUserId = "v"; mediumResultRole = PlayerRole.VILLAGER }))

        assertThat(review.rounds.single().night!!.action)
            .isEqualTo(MyNightAction.Medium(mseat("v", PlayerRole.VILLAGER), PlayerRole.VILLAGER))
    }

    private fun graveBoard(diedDay: Map<String, Int> = emptyMap()) = board(diedDay) +
        GamePlayer(gameId = gameId, userId = "grave", seatIndex = 10, role = PlayerRole.GRAVEKEEPER)

    private val graveNights = listOf(
        night(1) { gravekeeperResult = GravekeeperResult.NONE },
        night(2) { gravekeeperResult = GravekeeperResult.WOLF; gravekeeperExiledUserId = "w1" },
        night(3) { gravekeeperResult = GravekeeperResult.GOOD; gravekeeperExiledUserId = "v" },
    )

    @Test
    fun `gravekeeper night action carries the exiled seat and result`() {
        val review = build("grave", graveBoard(mapOf("w1" to 1, "v" to 2)), graveNights)

        assertThat(review.rounds.map { it.night!!.action }).containsExactly(
            MyNightAction.Gravekeeper(null, GravekeeperResult.NONE),
            MyNightAction.Gravekeeper(seat("w1", camp = KnownCamp.WOLF), GravekeeperResult.WOLF),
            MyNightAction.Gravekeeper(seat("v", camp = KnownCamp.GOOD), GravekeeperResult.GOOD),
        )
        assertThat(mapper.writeValueAsString(review.rounds[1].night!!.action)).contains("\"type\":\"GRAVEKEEPER\"")
    }

    @Test
    fun `gravekeeper learns the exiled player's camp`() {
        val review = build("grave", graveBoard(mapOf("w1" to 1, "v" to 2)), graveNights)

        assertThat(review.seats.filter { it.camp != null })
            .containsExactly(seat("w1", camp = KnownCamp.WOLF), seat("v", camp = KnownCamp.GOOD))
        // Camp only: the gravekeeper is never told a role.
        assertThat(review.seats.filter { it.role != null }.map { it.userId }).containsExactly("grave")
    }

    // ── Gargoyle ──────────────────────────────────────────────────────────────

    private fun gargoyleBoard(diedDay: Map<String, Int> = emptyMap()) = board(diedDay) +
        GamePlayer(gameId = gameId, userId = "garg", seatIndex = 10, role = PlayerRole.GARGOYLE)

    private fun gseat(id: String, role: PlayerRole? = null, camp: KnownCamp? = null) =
        gargoyleBoard().first { it.userId == id }.let { PlayerSeat(id, "N-$id", it.seatIndex, role, camp) }

    @Test
    fun `G15 - gargoyle night action carries its check and the exact role it was told`() {
        val review = build("garg", gargoyleBoard(), listOf(
            night(1) { wolfTargetUserId = "v"; gargoyleCheckedUserId = "w1"; gargoyleResultRole = PlayerRole.WEREWOLF },
            night(2) { wolfTargetUserId = "hunter" },
        ))

        assertThat(review.rounds.map { it.night!!.action }).containsExactly(
            MyNightAction.Gargoyle(gseat("w1", PlayerRole.WEREWOLF), PlayerRole.WEREWOLF, null),
            MyNightAction.Gargoyle(null, null, null),
        )
        // The pack lived: the gargoyle was never told of the attack.
        assertThat(review.rounds[0].night!!.dawn.saved).isNull()
        assertThat(mapper.writeValueAsString(review.rounds[0].night!!.action)).contains("\"type\":\"GARGOYLE\"")
    }

    @Test
    fun `G13 G2 - the gargoyle knows only the roles it checked, and the pack never learns it`() {
        val nights = listOf(night(1) { wolfTargetUserId = "v"; gargoyleCheckedUserId = "w1"; gargoyleResultRole = PlayerRole.WEREWOLF })
        val gargoyleReview = build("garg", gargoyleBoard(), nights)
        assertThat(gargoyleReview.seats.filter { it.role != null }.map { it.userId }).containsExactlyInAnyOrder("garg", "w1")

        val packReview = build("w1", gargoyleBoard(), nights)
        assertThat(packReview.seats.filter { it.role != null }.map { it.userId }).containsExactlyInAnyOrder("w1", "w2", "king")
        assertThat((packReview.rounds.single().night!!.action as MyNightAction.Wolf).teammates.map { it.userId })
            .containsExactly("w1", "w2", "king")
    }

    @Test
    fun `G8 - the lone gargoyle holds the kill and is told of the attack`() {
        val dead = mapOf("w1" to 1, "w2" to 1, "king" to 1)
        val review = build("garg", gargoyleBoard(dead), listOf(
            night(1),
            night(2) { wolfTargetUserId = "v"; guardTargetUserId = "v" },
        ))

        val n2 = review.rounds[1].night!!
        assertThat((n2.action as MyNightAction.Gargoyle).kill).isEqualTo(gseat("v"))
        assertThat(n2.dawn.saved).isEqualTo(gseat("v"))
    }

    // ── 狼美人 ────────────────────────────────────────────────────────────────

    private fun beautyBoard(diedDay: Map<String, Int> = emptyMap()) = board(diedDay) +
        GamePlayer(gameId = gameId, userId = "wb", seatIndex = 10, role = PlayerRole.WOLF_BEAUTY)
            .also { p -> diedDay["wb"]?.let { p.alive = false; p.diedDay = it } }

    private fun bseat(id: String, role: PlayerRole? = null) =
        beautyBoard().first { it.userId == id }.let { PlayerSeat(id, "N-$id", it.seatIndex, role, null) }

    private fun charmDeath(day: Int, beauty: String, victim: String) =
        event("CHARM_DEATH", mapOf("dayNumber" to day, "wolfBeautyUserId" to beauty, "victimUserId" to victim))

    @Test
    fun `the 狼美人's night turn carries the pack's kill and its charm`() {
        val review = build("wb", beautyBoard(), listOf(night(2) { wolfTargetUserId = "v"; wolfBeautyCharmUserId = "seer" }))

        assertThat(review.rounds.single().night!!.action).isEqualTo(
            MyNightAction.WolfBeauty(
                teammates = listOf(
                    bseat("w1", PlayerRole.WEREWOLF), bseat("w2", PlayerRole.WEREWOLF),
                    bseat("king", PlayerRole.WHITE_WOLF_KING), bseat("wb", PlayerRole.WOLF_BEAUTY),
                ),
                target = bseat("v"), selfKill = false, charm = bseat("seer"),
            ),
        )
        assertThat(mapper.writeValueAsString(review.rounds.single().night!!.action)).contains("\"type\":\"WOLF_BEAUTY\"")
    }

    @Test
    fun `a day 殉情 is public and names the 狼美人, a night 殉情 is only a name at dawn`() {
        val day = build("v", beautyBoard(mapOf("wb" to 2, "seer" to 2)),
            listOf(night(1), night(2) { wolfBeautyCharmUserId = "seer" }),
            listOf(voteResult(2, "wb"), charmDeath(2, "wb", "seer")))
        assertThat(day.rounds.first { it.day == 2 }.events.last())
            .isEqualTo(PlayerDayEvent.CharmDeath(bseat("wb", PlayerRole.WOLF_BEAUTY), bseat("seer")))

        val night = build("v", beautyBoard(mapOf("wb" to 2, "seer" to 2)),
            listOf(night(1), night(2) { witchPoisonTargetUserId = "wb"; wolfBeautyCharmUserId = "seer" }),
            listOf(nightDeath(2, "seer"), nightDeath(2, "wb"), charmDeath(2, "wb", "seer")))
        assertThat(night.rounds.first { it.day == 2 }.events).isEmpty()
        assertThat(night.rounds.first { it.day == 2 }.night!!.dawn.deaths).containsExactly(bseat("seer"), bseat("wb"))
    }

    @Test
    fun `the 殉情 victim's replay ends at the 殉情`() {
        val review = build("seer", beautyBoard(mapOf("wb" to 2, "seer" to 2)),
            listOf(night(1), night(2) { wolfBeautyCharmUserId = "seer" }),
            listOf(voteResult(2, "wb"), charmDeath(2, "wb", "seer"), idiotReveal(2, "idiot")))

        assertThat(review.rounds.last().events.map { it::class }).containsExactly(PlayerDayEvent.Vote::class, PlayerDayEvent.CharmDeath::class)
    }

    // ── 混血兒 ────────────────────────────────────────────────────────────────

    private fun mixedBoard(mentor: String? = "seer") = board() +
        GamePlayer(gameId = gameId, userId = "mb", seatIndex = 10, role = PlayerRole.MIXED_BLOOD).also { it.mentorUserId = mentor }

    private fun mixedReview(viewer: String, mentor: String? = "seer", winner: WinnerSide = WinnerSide.WEREWOLF) = PlayerReviewBuilder.build(
        Game(roomId = 1, hostUserId = "w1").also { it.phase = GamePhase.GAME_OVER; it.winner = winner },
        mixedBoard(mentor), listOf(night(1), night(2)), emptyList(), Night1Immunity(), viewer, emptyMap(), emptyList(),
    ) { "N-$it" }

    @Test
    fun `player review of the mixed blood shows its pick and personal result`() {
        val review = mixedReview("mb", mentor = "w1")

        val action = review.rounds[0].night!!.action as MyNightAction.MixedBlood
        // The game is over: the pick line names the role model's true role, wolf or good.
        assertThat(action.target).isEqualTo(seat("w1", role = PlayerRole.WEREWOLF))
        assertThat((mixedReview("mb", mentor = "seer").rounds[0].night!!.action as MyNightAction.MixedBlood).target)
            .isEqualTo(seat("seer", role = PlayerRole.SEER))
        assertThat(mapper.writeValueAsString(action)).contains("\"type\":\"MIXED_BLOOD\"")
        assertThat(review.rounds[1].night!!.action).isNull()
        assertThat(review.mixedBlood).isEqualTo(MyMixedBlood(wolfSide = true, won = true))
        assertThat(mixedReview("mb", mentor = "w1", winner = WinnerSide.VILLAGER).mixedBlood!!.won).isFalse()
    }

    @Test
    fun `player review of the mentor does not mention the pick`() {
        val review = mixedReview("seer")

        assertThat(review.mixedBlood).isNull()
        assertThat(review.rounds[0].night!!.action).isInstanceOf(MyNightAction.Seer::class.java)
        assertThat(mapper.writeValueAsString(review)).doesNotContain("MIXED_BLOOD", "mentor")
    }
}
