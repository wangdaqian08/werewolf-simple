package com.werewolf.unit.night

import com.werewolf.service.Night1Immunity
import com.werewolf.audio.RoleAudioConfiguration
import com.werewolf.audio.RoleRegistry
import com.werewolf.game.GameActivityTracker
import com.werewolf.game.GameContext
import com.werewolf.game.action.GameActionDispatcher
import com.werewolf.game.action.GameActionRequest
import com.werewolf.game.action.GameActionResult
import com.werewolf.game.night.NightOrchestrator
import com.werewolf.game.night.NightTurnLedger
import com.werewolf.game.role.*
import com.werewolf.model.*
import com.werewolf.model.PlayerRole.*
import com.werewolf.repository.EliminationHistoryRepository
import com.werewolf.repository.GamePlayerRepository
import com.werewolf.repository.NightPhaseRepository
import com.werewolf.service.GameContextLoader
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.SoftAssertions
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.springframework.core.annotation.Order

/**
 * Invariant: in every night turn the loop waits for, the players who can complete each of its
 * sub-phases are exactly the players that turn's open-eyes audio wakes.
 *
 * The loop waits with no timeout, so a turn completable only by someone its audio does not
 * wake hangs the night forever (the lone mechanical wolf and the lone gargoyle in the
 * WEREWOLF turn: 「狼人请睁眼」 woke neither). Tests that send each action with the right
 * token never see this; this one checks every role turn against who is woken instead.
 *
 * Who an audio wakes is the table-top rule, written out below ([WAKES]) independently of the
 * code. Who can complete a sub-phase is found by sending every night action, with every target,
 * from every player through the real [GameActionDispatcher] and handlers: a player completes it
 * when some action of theirs (or a kill then an action, for a lone wolf) signals the night loop.
 * Boards: the mechanical wolf, the gargoyle and a plain board, each with every subset of its
 * wolves dead and with each other night role dead, on night 1 and night 2.
 */
class NightTurnCallInvariantTest {

    private val gameId = 1

    /** Who each open-eyes audio wakes at the table. A new night role must be added here. */
    private val WAKES: Map<String, Set<PlayerRole>> = mapOf(
        "wolf_open_eyes.mp3" to setOf(WEREWOLF, WHITE_WOLF_KING, BLACK_WOLF_KING, WOLF_BEAUTY),
        "gargoyle_open_eyes.mp3" to setOf(GARGOYLE),
        "mech_wolf_open_eyes.mp3" to setOf(MECHANICAL_WOLF),
        "wolf_beauty_open_eyes.mp3" to setOf(WOLF_BEAUTY),
        "mixed_blood_open_eyes.mp3" to setOf(MIXED_BLOOD),
        "seer_open_eyes.mp3" to setOf(SEER),
        "witch_open_eyes.mp3" to setOf(WITCH),
        "guard_open_eyes.mp3" to setOf(GUARD),
        "medium_open_eyes.mp3" to setOf(MEDIUM),
        "gravekeeper_open_eyes.mp3" to setOf(GRAVEKEEPER),
    )

    private val boards: Map<String, List<PlayerRole>> = mapOf(
        "mechanical wolf" to listOf(
            WEREWOLF, WHITE_WOLF_KING, WOLF_BEAUTY, MECHANICAL_WOLF,
            SEER, WITCH, GUARD, MEDIUM, GRAVEKEEPER, VILLAGER, VILLAGER,
        ),
        "gargoyle" to listOf(
            WEREWOLF, BLACK_WOLF_KING, WOLF_BEAUTY, GARGOYLE,
            SEER, WITCH, GUARD, MIXED_BLOOD, GRAVEKEEPER, VILLAGER, VILLAGER,
        ),
        "plain" to listOf(WEREWOLF, WEREWOLF, SEER, WITCH, GUARD, VILLAGER, VILLAGER),
    )

    // ── Shared stubs: repositories keep nothing, the night loop only counts its signals ────────

    private var submits = 0
    private lateinit var current: GameContext

    private val nightPhaseRepository: NightPhaseRepository = mock(stubOnly = true) {
        on { save(any<NightPhase>()) } doAnswer { it.arguments[0] as NightPhase }
    }
    private val gamePlayerRepository: GamePlayerRepository = mock(stubOnly = true) {
        on { save(any<GamePlayer>()) } doAnswer { it.arguments[0] as GamePlayer }
    }
    private val eliminationHistoryRepository: EliminationHistoryRepository = mock(stubOnly = true)
    private val nightLoop: NightOrchestrator = mock(stubOnly = true) {
        on { submitAction(any()) } doAnswer { submits++; Unit }
    }
    private val contextLoader: GameContextLoader = mock(stubOnly = true) {
        on { loadForUpdate(any()) } doAnswer { current }
    }

    /** Only for [NightOrchestrator.activeNightRoles], which reads the room alone. */
    private val orchestrator = NightOrchestrator(
        handlers = emptyList(),
        gameRepository = mock(stubOnly = true),
        gamePlayerRepository = gamePlayerRepository,
        nightPhaseRepository = nightPhaseRepository,
        sheriffElectionRepository = mock(stubOnly = true),
        winConditionChecker = mock(stubOnly = true),
        stompPublisher = mock(stubOnly = true),
        contextLoader = contextLoader,
        audioService = mock(stubOnly = true),
        coroutineScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined),
        actionLogService = mock(stubOnly = true),
        timing = com.werewolf.config.GameTimingProperties(),
        rewardSettlementService = mock(stubOnly = true),
        perkService = mock(stubOnly = true) { on { night1Immunity(any()) } doReturn Night1Immunity() },
        nightTurnLedger = NightTurnLedger(),
        loopMaxAttempts = 1,
        loopRetryDelayMs = 0,
    )

    /** Fresh handlers per attempt: the werewolf kill lock lives in its handler. In Spring's order. */
    private fun handlers(): List<RoleHandler> = listOf(
        MixedBloodHandler(gamePlayerRepository), GargoyleHandler(nightPhaseRepository),
        WerewolfHandler(nightPhaseRepository), WolfBeautyHandler(nightPhaseRepository),
        MechanicalWolfHandler(nightPhaseRepository, gamePlayerRepository), WitchHandler(nightPhaseRepository),
        SeerHandler(nightPhaseRepository, mock()), MediumHandler(nightPhaseRepository),
        GravekeeperHandler(eliminationHistoryRepository), GuardHandler(nightPhaseRepository),
    ).sortedBy { it.javaClass.getAnnotation(Order::class.java).value }

    private fun dispatcher(handlers: List<RoleHandler>) = GameActionDispatcher(
        handlers = handlers,
        nightOrchestrator = nightLoop,
        nightTurnLedger = NightTurnLedger(),
        votingPipeline = mock(stubOnly = true),
        gamePhasePipeline = mock(stubOnly = true),
        contextLoader = contextLoader,
        stompPublisher = mock(stubOnly = true),
        selfDestructService = mock(stubOnly = true),
        knightDuelService = mock(stubOnly = true),
        hostDeclareOutService = mock(stubOnly = true),
        activityTracker = GameActivityTracker(),
        speechService = mock(),
    )

    // ── One night of one board ────────────────────────────────────────────────────────────────

    private class Night(val name: String, val roles: List<PlayerRole>, val dead: Set<Int>, val number: Int) {
        val room = Room(roomCode = "INVT", hostUserId = "host", totalPlayers = roles.size).also { r ->
            r.hasSeer = SEER in roles; r.hasWitch = WITCH in roles; r.hasGuard = GUARD in roles
            r.hasMedium = MEDIUM in roles; r.hasGravekeeper = GRAVEKEEPER in roles
            r.hasGargoyle = GARGOYLE in roles; r.hasMechanicalWolf = MECHANICAL_WOLF in roles
            r.hasWolfBeauty = WOLF_BEAUTY in roles; r.hasMixedBlood = MIXED_BLOOD in roles
            r.hasWhiteWolfKing = WHITE_WOLF_KING in roles; r.hasBlackWolfKing = BLACK_WOLF_KING in roles
            r.config = GameConfig(noKillAllowed = true)
        }

        fun players() = roles.mapIndexed { i, role ->
            GamePlayer(gameId = 1, userId = "p${i + 1}", seatIndex = i + 1, role = role).also { it.alive = i !in dead }
        }

        override fun toString() =
            "$name board, night $number, dead ${dead.sorted().map { roles[it] }.ifEmpty { listOf("none") }}"
    }

    /** One action within a sub-phase. */
    private data class Step(val sub: NightSubPhase, val request: GameActionRequest)

    /**
     * Runs [steps] in a fresh night (fresh handlers, ledger and night row): null if one is
     * rejected, otherwise whether the last one signalled the night loop.
     */
    private fun run(night: Night, steps: List<Step>): Boolean? {
        val np = NightPhase(gameId = gameId, dayNumber = night.number)
        val game = Game(roomId = 1, hostUserId = "host").also {
            val f = Game::class.java.getDeclaredField("gameId"); f.isAccessible = true; f.set(it, gameId)
            it.phase = GamePhase.NIGHT
            it.dayNumber = night.number
        }
        current = GameContext(game, night.room, night.players(), nightPhase = np, allNightPhases = listOf(np))
        val d = dispatcher(handlers())
        var signalled = false
        for (step in steps) {
            np.subPhase = step.sub
            game.subPhase = step.sub.name
            val before = submits
            if (d.dispatch(step.request) !is GameActionResult.Success) return null
            signalled = submits > before
        }
        return signalled
    }

    /** Every night action the handlers accept in [sub], with no target and with each player as target. */
    private fun candidates(night: Night, actor: String, sub: NightSubPhase): List<Step> {
        val actions = handlers().flatMap { it.acceptedActions(GamePhase.NIGHT, sub.name) }.distinct()
        val targets = listOf(null) + night.players().map { it.userId }
        return actions.flatMap { a ->
            targets.map { t -> Step(sub, GameActionRequest(gameId, actor, a, t, payload = mapOf("useAntidote" to false))) }
        }
    }

    /**
     * The first way [actor] completes [sub] after [prior]: one action, or one accepted action that does
     * not end the sub-phase (a lone wolf's kill, a wolf's selection) then another. Null: they cannot.
     */
    private fun completion(night: Night, actor: String, sub: NightSubPhase, prior: List<Step>): List<Step>? {
        val options = candidates(night, actor, sub)
        options.firstOrNull { run(night, prior + it) == true }?.let { return listOf(it) }
        for (first in options.filter { run(night, prior + it) == false }) {
            options.firstOrNull { run(night, prior + first + it) == true }?.let { return listOf(first, it) }
        }
        return null
    }

    private fun checkNight(night: Night, soft: SoftAssertions) {
        val alive = night.players().filter { it.alive }
        val turns = handlers().filter { it.role in orchestrator.activeNightRoles(night.room, night.number) }
        for (handler in turns) {
            val role = handler.role
            val audio = RoleRegistry.getOpenEyesAudio(role)
            val woken = WAKES[audio]
            soft.assertThat(woken).describedAs("$role turn: audio $audio is in the WAKES table").isNotNull()
            val called = alive.filter { it.role in (woken ?: emptySet()) }.map { it.userId }.toSet()
            val awaited = RoleRules.nightTurnActors(role, alive).map { it.userId }.toSet()
            soft.assertThat(awaited).describedAs("$night: the $role turn waits for exactly the players $audio wakes")
                .isEqualTo(called)
            if (awaited.isEmpty()) continue

            val prior = mutableListOf<Step>()
            for (sub in handler.nightSubPhases()) {
                val ways = night.players().associate { p -> p.userId to completion(night, p.userId, sub, prior) }
                val completers = ways.filterValues { it != null }.keys
                soft.assertThat(completers).describedAs("$night: who can complete $sub (woken by $audio: $called)")
                    .isEqualTo(called)
                // Carry on through the turn the way a woken player completed it.
                val way = called.firstNotNullOfOrNull { ways[it] } ?: break
                prior += way
            }
        }
    }

    @Test
    fun `every awaited night turn can be completed by exactly the players its open-eyes audio wakes`() {
        RoleAudioConfiguration().registerRoleAudioConfigs()
        val soft = SoftAssertions()
        var nights = 0
        for ((name, roles) in boards) {
            val wolves = roles.indices.filter { roles[it].isWolf }
            val others = roles.indices.filter { !roles[it].isWolf && roles[it] != VILLAGER }
            // Every subset of the wolves dead (the rest alive), and each other night role dead (wolves alive).
            val wolfDeaths = (0 until (1 shl wolves.size)).map { mask ->
                wolves.filterIndexed { bit, _ -> mask and (1 shl bit) != 0 }.toSet()
            }
            val deaths = wolfDeaths + others.map { setOf(it) }
            for (dead in deaths) for (number in listOf(1, 2)) {
                checkNight(Night(name, roles, dead, number), soft)
                nights++
            }
        }
        assertThat(nights).isGreaterThan(50)
        soft.assertAll()
    }
}
