package com.werewolf.service

import com.werewolf.dto.*
import com.werewolf.game.night.NightOrchestrator
import com.werewolf.game.role.RoleRules
import com.werewolf.model.*
import tools.jackson.module.kotlin.jacksonObjectMapper

/**
 * One player's replay of a finished game (玩家视角复盘), built from the same rows as
 * [GameReviewBuilder] but cut down to what the viewer themselves knew.
 *
 * Two rules shape it. The replay stops when the viewer leaves the game: rounds run to
 * their death day, and that day keeps only what happened before they were killed. And a
 * seat's role stays hidden unless the viewer had a way to know it — their own, a wolf
 * teammate's, or one the whole table watched being revealed; a seer check gives the camp
 * alone. Dawn names the dead without naming the cause, because that is all the table hears.
 */
object PlayerReviewBuilder {

    private val mapper = jacksonObjectMapper()
    private val DAY_EVENT_TYPES = setOf("SHERIFF_RESULT", "VOTE_RESULT", "HUNTER_SHOT", "SELF_DESTRUCT", "KNIGHT_DUEL", "IDIOT_REVEAL", "BADGE_HANDOVER", "DECLARED_OUT", "CHARM_DEATH")

    /** [index] is the event's place in the whole game's log, which is what the cuts below compare. */
    private class LoggedEvent(val type: String, val day: Int, val payload: Map<String, Any?>, val index: Int)

    fun build(
        game: Game,
        players: List<GamePlayer>,
        nights: List<NightPhase>,
        events: List<GameEvent>,
        night1PerkSaved: Night1Immunity,
        viewerId: String,
        rewards: Map<String, Int>,
        myItems: List<RewardBreakdown.Item>,
        displayNameFor: (String) -> String,
    ): PlayerReview {
        val me = players.firstOrNull { it.userId == viewerId }
            ?: throw IllegalArgumentException("The viewer did not play this game")
        val byId = players.associateBy { it.userId }

        val logged = events.mapIndexed { i, e ->
            @Suppress("UNCHECKED_CAST")
            val payload = mapper.readValue(e.message, Map::class.java) as Map<String, Any?>
            LoggedEvent(e.eventType, (payload["dayNumber"] as Number).toInt(), payload, i)
        }
        val completed = nights.filter { it.subPhase == NightSubPhase.COMPLETE }.associateBy { it.dayNumber }
        val nightDeaths = logged.filter { it.type == "NIGHT_DEATH" }.groupBy({ it.day }, { it.payload["userId"] as String })
        // A night 殉情 is only a name in that dawn's list: the table is never told it was one.
        fun nightCharm(e: LoggedEvent) = e.type == "CHARM_DEATH" && e.payload["victimUserId"] in nightDeaths[e.day].orEmpty()
        val eventsByDay = logged.filter { it.type in DAY_EVENT_TYPES && !nightCharm(it) }.groupBy { it.day }
        val lastNight = completed.keys.maxOrNull()

        // NIGHT_DEATH is written at the dawn reveal; a game cancelled before it has none for its last night.
        fun deathsAt(day: Int): List<String> = nightDeaths[day]
            ?: completed[day]?.takeIf { game.winner == null && day == lastNight }
                ?.let { NightOrchestrator.computeKills(it, night1PerkSaved, players) }
            ?: emptyList()

        // The viewer dies either at a dawn or part way through a day; either way the replay
        // runs to the event that took them out. Night 1 is the awkward case: with a sheriff,
        // NightOrchestrator defers the kills and runs the election first, so a night-1 victim
        // was alive for that campaign and its result is theirs to see.
        val diedOnDay = me.diedDay
        val myNightDeathAt = logged
            .firstOrNull { it.type == "NIGHT_DEATH" && it.payload["userId"] == viewerId }?.index
        fun killsViewer(e: LoggedEvent) = when (e.type) {
            "VOTE_RESULT" -> e.payload["eliminatedUserId"] == viewerId
            "HUNTER_SHOT" -> e.payload["targetUserId"] == viewerId
            "SELF_DESTRUCT" -> e.payload["userId"] == viewerId || e.payload["takenUserId"] == viewerId
            "DECLARED_OUT" -> e.payload["userId"] == viewerId
            "CHARM_DEATH" -> e.payload["victimUserId"] == viewerId
            // The duel's loser: the wolf if it was one, otherwise the knight.
            "KNIGHT_DUEL" -> e.payload[if (e.payload["targetIsWolf"] == true) "targetUserId" else "knightUserId"] == viewerId
            else -> false
        }
        // A hunter's shot and a sheriff's handover land after the blow that killed them, yet
        // they are the viewer's own doing and plainly known to them, so they outlive the cut.
        fun myOwnAct(e: LoggedEvent) = when (e.type) {
            "HUNTER_SHOT" -> e.payload["hunterUserId"] == viewerId
            "BADGE_HANDOVER" -> e.payload["fromUserId"] == viewerId
            "CHARM_DEATH" -> e.payload["wolfBeautyUserId"] == viewerId
            else -> false
        }
        fun visibleEvents(day: Int): List<LoggedEvent> {
            val all = eventsByDay[day].orEmpty()
            if (day != diedOnDay) return all
            val cut = if (viewerId in deathsAt(day)) {
                // Everything logged before the dawn that announced their death. From day 2 on the
                // reveal comes first, so this is empty; on day 1 it is the election they stood in.
                // A cancelled game has no NIGHT_DEATH to place, so nothing of that day is claimed.
                myNightDeathAt ?: return all.filter(::myOwnAct)
            } else {
                all.firstOrNull(::killsViewer)?.index?.plus(1) ?: return all
            }
            return all.filter { it.index < cut || myOwnAct(it) }
        }

        val days = (completed.keys + eventsByDay.keys).sorted().filter { diedOnDay == null || it <= diedOnDay }

        // Knowledge is gathered over exactly the rounds the viewer lived through.
        val knownRoles = mutableMapOf(me.userId to me.role)
        val knownCamps = mutableMapOf<String, KnownCamp>()
        // The pack never meets the lone wolves (mechanical wolf, gargoyle), and they never meet it.
        if (me.role.isPackWolf) players.filter { it.role.isPackWolf }.forEach { knownRoles[it.userId] = it.role }
        if (me.role == PlayerRole.SEER) days.mapNotNull(completed::get).forEach { n ->
            val checked = n.seerCheckedUserId
            val isWolf = n.seerResultIsWerewolf
            if (checked != null && isWolf != null) knownCamps[checked] = if (isWolf) KnownCamp.WOLF else KnownCamp.GOOD
        }
        if (me.role == PlayerRole.MEDIUM) days.mapNotNull(completed::get).forEach { n ->
            val checked = n.mediumCheckedUserId
            val told = n.mediumResultRole
            if (checked != null && told != null) knownRoles[checked] = told
        }
        if (me.role == PlayerRole.GARGOYLE) days.mapNotNull(completed::get).forEach { n ->
            val checked = n.gargoyleCheckedUserId
            val told = n.gargoyleResultRole
            if (checked != null && told != null) knownRoles[checked] = told
        }
        if (me.role == PlayerRole.GRAVEKEEPER) days.mapNotNull(completed::get).forEach { n ->
            // An exile is stored only with its camp: WOLF or GOOD, never NONE.
            n.gravekeeperExiledUserId?.let { knownCamps[it] = if (n.gravekeeperResult == GravekeeperResult.WOLF) KnownCamp.WOLF else KnownCamp.GOOD }
        }
        if (me.role == PlayerRole.MECHANICAL_WOLF) days.mapNotNull(completed::get).forEach { n ->
            n.mechLearnTargetUserId?.let { id -> byId[id]?.let { knownRoles[id] = it.role } }
            val checked = n.mechCheckTargetUserId ?: return@forEach
            if (me.learnedRole?.learnedSkill == LearnedSkill.CHECK_ROLE) n.mechCheckResultRole?.let { knownRoles[checked] = it }
            else knownCamps[checked] = if (n.mechCheckResultRole?.isWolf == true) KnownCamp.WOLF else KnownCamp.GOOD
        }
        days.flatMap(::visibleEvents).forEach { e ->
            // Q13: the day 殉情 announcement names the 狼美人.
            if (e.type == "CHARM_DEATH") {
                (e.payload["wolfBeautyUserId"] as? String)?.let { knownRoles[it] = PlayerRole.WOLF_BEAUTY }
                return@forEach
            }
            if (e.type == "KNIGHT_DUEL") {
                // Public: the table saw the knight flip face up and challenge, and who fell.
                (e.payload["knightUserId"] as? String)?.let { knownRoles[it] = PlayerRole.KNIGHT }
                (e.payload["targetUserId"] as? String)?.let { knownCamps[it] = if (e.payload["targetIsWolf"] == true) KnownCamp.WOLF else KnownCamp.GOOD }
                return@forEach
            }
            val subject = e.payload["userId"] as? String ?: return@forEach
            when (e.type) {
                // Only a wolf may self-destruct; the idiot flips face up for everyone to see.
                "SELF_DESTRUCT" -> knownCamps[subject] = KnownCamp.WOLF
                "IDIOT_REVEAL" -> knownRoles[subject] = PlayerRole.IDIOT
            }
        }

        fun seat(id: String): PlayerSeat? = byId[id]?.let { p ->
            val role = knownRoles[p.userId]
            PlayerSeat(p.userId, displayNameFor(p.userId), p.seatIndex, role, knownCamps[p.userId].takeIf { role == null })
        }

        // The working is shown only while it still adds up to what was actually banked;
        // if a rate was changed after settlement, the total stands alone and nothing is
        // pinned to individual actions.
        val total = rewards[viewerId]
        val shown = myItems
            .takeIf { total != null && RewardBreakdown.floor(it.sumOf(RewardBreakdown.Item::amount)) == total }
            .orEmpty()
        val voteItem = shown.firstOrNull { it.reason == RewardReason.WOLF_VOTE }
        val sheriffLeft = intArrayOf(shown.firstOrNull { it.reason == RewardReason.SHERIFF }?.amount ?: 0)

        val rounds = days.map { day ->
            PlayerRound(
                day = day,
                night = completed[day]?.let { night(it, me, players, byId, deathsAt(day), night1PerkSaved, ::seat) },
                events = dayEvents(
                    visibleEvents(day), ::seat, viewerId,
                    voteItem?.each?.takeIf { day in voteItem.onDays },
                    sheriffLeft,
                ),
            )
        }
        return PlayerReview(
            winner = game.winner,
            me = seat(viewerId)!!,
            seats = players.sortedBy { it.seatIndex }.mapNotNull { seat(it.userId) },
            rounds = rounds,
            diedOnDay = diedOnDay,
            mixedBlood = me.takeIf { it.role == PlayerRole.MIXED_BLOOD }?.let {
                val wolfSide = RoleRules.onWolfSide(it, players)
                MyMixedBlood(wolfSide, game.winner?.let { w -> wolfSide == (w == WinnerSide.WEREWOLF) })
            },
            reward = total?.let { t ->
                MyReward(t, shown.map { RewardItem(it.reason, it.amount, it.count, it.each, it.days, it.perDay) })
            },
        )
    }

    private fun night(
        n: NightPhase,
        me: GamePlayer,
        players: List<GamePlayer>,
        byId: Map<String, GamePlayer>,
        died: List<String>,
        night1PerkSaved: Night1Immunity,
        seat: (String) -> PlayerSeat?,
    ): PlayerNight {
        // Dying during night N (diedDay == N) still means they acted that night.
        fun deadAt(p: GamePlayer) = (p.diedDay ?: Int.MAX_VALUE) < n.dayNumber
        val target = n.wolfTargetUserId
        // A lone wolf (mechanical wolf, gargoyle) makes the kill only once every pack wolf is gone.
        val loneKiller = (me.role == PlayerRole.MECHANICAL_WOLF || me.role == PlayerRole.GARGOYLE) &&
            RoleRules.wolfKillers(players.filter { !deadAt(it) }).any { it.userId == me.userId }
        fun packTeammates() = players.filter { it.role.isPackWolf && !deadAt(it) }.sortedBy { it.seatIndex }.mapNotNull { seat(it.userId) }
        val action = when {
            me.role == PlayerRole.MECHANICAL_WOLF -> MyNightAction.MechWolf(
                learned = n.mechLearnTargetUserId?.let(seat),
                learnedRole = n.mechLearnTargetUserId?.let { byId[it]?.role },
                check = n.mechCheckTargetUserId?.let(seat),
                checkRole = n.mechCheckResultRole.takeIf { me.learnedRole?.learnedSkill == LearnedSkill.CHECK_ROLE },
                poison = n.mechPoisonTargetUserId?.let(seat),
                protect = n.mechGuardTargetUserId?.let(seat),
                kill = target?.takeIf { loneKiller }?.let(seat),
            )
            me.role == PlayerRole.GARGOYLE -> MyNightAction.Gargoyle(
                target = n.gargoyleCheckedUserId?.let(seat),
                role = n.gargoyleResultRole,
                kill = target?.takeIf { loneKiller }?.let(seat),
            )
            me.role == PlayerRole.MIXED_BLOOD -> n.takeIf { it.dayNumber == 1 }?.let { MyNightAction.MixedBlood(
                // The game is over, so the pick line names the role model's true role.
                me.mentorUserId?.let(seat)?.let { it.copy(role = byId[it.userId]?.role, camp = null) },
            ) }
            me.role == PlayerRole.MEDIUM -> MyNightAction.Medium(n.mediumCheckedUserId?.let(seat), n.mediumResultRole)
            me.role == PlayerRole.GRAVEKEEPER -> MyNightAction.Gravekeeper(n.gravekeeperExiledUserId?.let(seat), n.gravekeeperResult)
            me.role == PlayerRole.WOLF_BEAUTY -> MyNightAction.WolfBeauty(
                teammates = packTeammates(),
                target = target?.let(seat),
                selfKill = target != null && byId[target]?.role?.isPackWolf == true,
                charm = n.wolfBeautyCharmUserId?.let(seat),
            )
            me.role.isPackWolf -> MyNightAction.Wolf(
                teammates = packTeammates(),
                target = target?.let(seat),
                selfKill = target != null && byId[target]?.role?.isPackWolf == true,
            )
            me.role == PlayerRole.SEER -> MyNightAction.Seer(n.seerCheckedUserId?.let(seat), (if (n.seerCheckedUserId == null) false else n.seerResultIsWerewolf))
            // The witch is shown the night's attack before she chooses.
            me.role == PlayerRole.WITCH -> MyNightAction.Witch(
                attacked = target?.let(seat),
                antidote = target?.takeIf { n.witchAntidoteUsed }?.let(seat),
                poison = n.witchPoisonTargetUserId?.let(seat),
                poisonBlocked = n.dayNumber == 1 && n.witchPoisonTargetUserId in night1PerkSaved.poison && n.witchPoisonTargetUserId !in died,
            )
            me.role == PlayerRole.GUARD -> MyNightAction.Guard(n.guardTargetUserId?.let(seat))
            else -> null
        }
        // Only the killing wolves and the witch are told an attack happened, so only they can see it fail.
        val knewOfAttack = me.role.isPackWolf || me.role == PlayerRole.WITCH || loneKiller
        val saved = target?.takeIf { it !in died && knewOfAttack }?.let(seat)
        return PlayerNight(action, PublicDawn(died.mapNotNull(seat).sortedBy { it.seatIndex }, saved))
    }

    @Suppress("UNCHECKED_CAST")
    private fun dayEvents(
        events: List<LoggedEvent>,
        seat: (String) -> PlayerSeat?,
        viewerId: String,
        wolfVotePoints: Int?,
        sheriffLeft: IntArray,
    ): List<PlayerDayEvent> {
        fun ref(id: Any?) = (id as? String)?.let(seat)
        fun refsOf(list: Any?) = (list as List<Map<String, Any?>>?).orEmpty().mapNotNull { ref(it["userId"]) }
        val roundsSoFar = mutableMapOf<VoteKind, Int>()
        // The vote bonus is for the day's final word, so it rides on the last exile vote of the day.
        val lastExile = events.indexOfLast { it.type == "VOTE_RESULT" }
        /** The badge pays once, on the first event that put it in the viewer's hands. */
        fun claimSheriff() = sheriffLeft[0].takeIf { it > 0 }?.also { sheriffLeft[0] = 0 }
        fun vote(kind: VoteKind, p: Map<String, Any?>, resultId: Any?, points: Int?): PlayerDayEvent.Vote {
            val tally = (p["tally"] as List<Map<String, Any?>>).mapNotNull { t ->
                ref(t["userId"])?.let { PlayerTally(it, (t["votes"] as Number).toDouble(), refsOf(t["voters"])) }
            }
            val round = roundsSoFar.merge(kind, 1) { a, b -> a + b }!!
            val result = ref(resultId)
            // SheriffService.appoint logs the tied (or empty) tally with the host's pick as winner.
            val top = tally.maxOfOrNull { it.votes }
            val appointed = kind == VoteKind.SHERIFF && result != null && tally.singleOrNull { it.votes == top }?.target != result
            return PlayerDayEvent.Vote(kind, round, tally, refsOf(p["abstainVoters"]), result, appointed, points)
        }
        return events.mapIndexedNotNull { i, e ->
            val p = e.payload
            when (e.type) {
                "SHERIFF_RESULT" ->
                    vote(VoteKind.SHERIFF, p, p["winnerUserId"], if (p["winnerUserId"] == viewerId) claimSheriff() else null)
                "VOTE_RESULT" ->
                    vote(VoteKind.EXILE, p, p["eliminatedUserId"], wolfVotePoints?.takeIf { i == lastExile })
                "HUNTER_SHOT" -> ref(p["hunterUserId"])?.let { h -> ref(p["targetUserId"])?.let { PlayerDayEvent.HunterShot(h, it) } }
                "SELF_DESTRUCT" -> ref(p["userId"])?.let { PlayerDayEvent.SelfDestruct(it, ref(p["takenUserId"])) }
                "KNIGHT_DUEL" -> ref(p["knightUserId"])?.let { k ->
                    ref(p["targetUserId"])?.let { PlayerDayEvent.KnightDuel(k, it, p["targetIsWolf"] == true) }
                }
                "IDIOT_REVEAL" -> ref(p["userId"])?.let { PlayerDayEvent.IdiotReveal(it) }
                "DECLARED_OUT" -> ref(p["userId"])?.let { PlayerDayEvent.DeclaredOut(it) }
                "BADGE_HANDOVER" -> ref(p["fromUserId"])?.let {
                    PlayerDayEvent.BadgeHandover(it, ref(p["toUserId"]), if (p["toUserId"] == viewerId) claimSheriff() else null)
                }
                "CHARM_DEATH" -> ref(p["wolfBeautyUserId"])?.let { b -> ref(p["victimUserId"])?.let { PlayerDayEvent.CharmDeath(b, it) } }
                else -> null
            }
        }
    }
}
