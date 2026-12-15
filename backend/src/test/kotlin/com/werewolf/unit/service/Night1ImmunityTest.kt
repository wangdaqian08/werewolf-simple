package com.werewolf.unit.service

import com.werewolf.game.night.NightOrchestrator
import com.werewolf.game.night.NightTurnLedger
import com.werewolf.game.phase.WinConditionChecker
import com.werewolf.model.NightPhase
import com.werewolf.repository.GamePlayerRepository
import com.werewolf.repository.GameRepository
import com.werewolf.repository.NightPhaseRepository
import com.werewolf.service.GameContextLoader
import com.werewolf.service.Night1Immunity
import com.werewolf.service.StompPublisher
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.*
import org.mockito.quality.Strictness

/**
 * Matrix test for the first-night immunity perk in
 * [NightOrchestrator.computePendingKills]: immunity cancels the wolf kill on
 * night 1 only, blocks witch poison only for 免毒/免死 holders, and composes with guard/witch
 * saves without observable difference.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class Night1ImmunityTest {

    @Mock lateinit var gameRepository: GameRepository
    @Mock lateinit var gamePlayerRepository: GamePlayerRepository
    @Mock lateinit var nightPhaseRepository: NightPhaseRepository
    @Mock lateinit var winConditionChecker: WinConditionChecker
    @Mock lateinit var stompPublisher: StompPublisher
    @Mock lateinit var contextLoader: GameContextLoader

    private val orchestrator: NightOrchestrator by lazy {
        NightOrchestrator(
            handlers = emptyList(),
            gameRepository = gameRepository,
            gamePlayerRepository = gamePlayerRepository,
            nightPhaseRepository = nightPhaseRepository,
            sheriffElectionRepository = mock(),
            winConditionChecker = winConditionChecker,
            stompPublisher = stompPublisher,
            contextLoader = contextLoader,
            audioService = mock(),
            coroutineScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default),
            actionLogService = mock(),
            timing = com.werewolf.config.GameTimingProperties(),
            rewardSettlementService = mock(),
            perkService = mock(),
            nightTurnLedger = NightTurnLedger(),
            loopMaxAttempts = 3,
            loopRetryDelayMs = 0,
        )
    }

    private fun night(
        dayNumber: Int = 1,
        wolfTarget: String? = null,
        guardTarget: String? = null,
        antidoteUsed: Boolean = false,
        poisonTarget: String? = null,
    ) = NightPhase(gameId = 1, dayNumber = dayNumber).also {
        it.wolfTargetUserId = wolfTarget
        it.guardTargetUserId = guardTarget
        it.witchAntidoteUsed = antidoteUsed
        it.witchPoisonTargetUserId = poisonTarget
    }

    @Test
    fun `night 1 - immune wolf target survives`() {
        val np = night(dayNumber = 1, wolfTarget = "victim")
        assertThat(orchestrator.computePendingKills(np, Night1Immunity(knife = setOf("victim")), emptyList())).isEmpty()
    }

    @Test
    fun `night 1 - non-immune wolf target still dies`() {
        val np = night(dayNumber = 1, wolfTarget = "victim")
        assertThat(orchestrator.computePendingKills(np, Night1Immunity(knife = setOf("someone-else")), emptyList())).containsExactly("victim")
    }

    @Test
    fun `night 2 - immunity has expired, holder dies`() {
        val np = night(dayNumber = 2, wolfTarget = "victim")
        assertThat(orchestrator.computePendingKills(np, Night1Immunity(knife = setOf("victim")), emptyList())).containsExactly("victim")
    }

    @Test
    fun `poison on a 免毒 holder is blocked on night 1`() {
        val np = night(dayNumber = 1, poisonTarget = "v")
        assertThat(orchestrator.computePendingKills(np, Night1Immunity(poison = setOf("v")), emptyList())).isEmpty()
    }

    @Test
    fun `poison on a 免刀 holder still kills`() {
        val np = night(dayNumber = 1, poisonTarget = "v")
        assertThat(orchestrator.computePendingKills(np, Night1Immunity(knife = setOf("v")), emptyList())).containsExactly("v")
    }

    @Test
    fun `免死 blocks knife and poison on the same player`() {
        val np = night(dayNumber = 1, wolfTarget = "v", poisonTarget = "v")
        val imm = Night1Immunity(setOf("v"), setOf("v"))
        assertThat(orchestrator.computePendingKills(np, imm, emptyList())).isEmpty()
        assertThat(NightOrchestrator.night1PerkDecisiveSaves(np, imm, emptyList())).containsExactly("v")
    }

    @Test
    fun `免死 holder with the guard on the knife and the witch poison - nothing dies, the perk is decisive`() {
        val np = night(dayNumber = 1, wolfTarget = "v", guardTarget = "v", poisonTarget = "v")
        val imm = Night1Immunity(setOf("v"), setOf("v"))
        assertThat(NightOrchestrator.computeKills(np, imm, emptyList())).isEmpty()
        assertThat(NightOrchestrator.night1PerkDecisiveSaves(np, imm, emptyList())).containsExactly("v")
    }

    @Test
    fun `免刀 holder knifed and poisoned dies and is not charged`() {
        val np = night(dayNumber = 1, wolfTarget = "v", poisonTarget = "v")
        val imm = Night1Immunity(knife = setOf("v"))
        assertThat(orchestrator.computePendingKills(np, imm, emptyList())).containsExactly("v")
        assertThat(NightOrchestrator.night1PerkDecisiveSaves(np, imm, emptyList())).isEmpty()
    }

    @Test
    fun `poison immunity does not apply on night 2`() {
        val np = night(dayNumber = 2, poisonTarget = "v")
        assertThat(orchestrator.computePendingKills(np, Night1Immunity(poison = setOf("v")), emptyList())).containsExactly("v")
    }

    @Test
    fun `同守同救 on a 免刀 holder - perk saves and is charged`() {
        val np = night(dayNumber = 1, wolfTarget = "v", guardTarget = "v", antidoteUsed = true)
        val imm = Night1Immunity(knife = setOf("v"))
        assertThat(orchestrator.computePendingKills(np, imm, emptyList())).isEmpty()
        assertThat(NightOrchestrator.night1PerkDecisiveSaves(np, imm, emptyList())).containsExactly("v")
    }

    @Test
    fun `blocked poison on 免毒 holder is charged`() {
        val np = night(dayNumber = 1, poisonTarget = "v")
        assertThat(NightOrchestrator.night1PerkDecisiveSaves(np, Night1Immunity(poison = setOf("v")), emptyList())).containsExactly("v")
    }

    @Test
    fun `wolf kill blocked by immunity but poison on same night still lands on other player`() {
        val np = night(dayNumber = 1, wolfTarget = "immune", poisonTarget = "other")
        assertThat(orchestrator.computePendingKills(np, Night1Immunity(knife = setOf("immune")), emptyList())).containsExactly("other")
    }

    @Test
    fun `guard save and immunity on the same target are indistinguishable (no kill, no error)`() {
        val np = night(dayNumber = 1, wolfTarget = "victim", guardTarget = "victim")
        assertThat(orchestrator.computePendingKills(np, Night1Immunity(knife = setOf("victim")), emptyList())).isEmpty()
    }

    @Test
    fun `empty immune set preserves legacy behavior`() {
        val np = night(dayNumber = 1, wolfTarget = "victim")
        assertThat(orchestrator.computePendingKills(np, Night1Immunity(), emptyList())).containsExactly("victim")
    }

    // ── night1PerkDecisiveSaves — the settlement trigger predicate ──────────
    // Must be the precise complement of computeKills' other saves for the same
    // target: the perk "took effect" only when it alone blocked the wolf kill.

    @Test
    fun `decisive save - attacked immune target with no other save`() {
        val np = night(dayNumber = 1, wolfTarget = "victim")
        assertThat(NightOrchestrator.night1PerkDecisiveSaves(np, Night1Immunity(knife = setOf("victim")), emptyList()))
            .containsExactly("victim")
    }

    @Test
    fun `no decisive save - holder was not attacked`() {
        val np = night(dayNumber = 1, wolfTarget = "other")
        assertThat(NightOrchestrator.night1PerkDecisiveSaves(np, Night1Immunity(knife = setOf("victim")), emptyList())).isEmpty()
    }

    @Test
    fun `no decisive save - night 2`() {
        val np = night(dayNumber = 2, wolfTarget = "victim")
        assertThat(NightOrchestrator.night1PerkDecisiveSaves(np, Night1Immunity(knife = setOf("victim")), emptyList())).isEmpty()
    }

    @Test
    fun `no decisive save - witch antidote also saved the target`() {
        val np = night(dayNumber = 1, wolfTarget = "victim", antidoteUsed = true)
        assertThat(NightOrchestrator.night1PerkDecisiveSaves(np, Night1Immunity(knife = setOf("victim")), emptyList())).isEmpty()
    }

    @Test
    fun `no decisive save - guard also protected the target`() {
        val np = night(dayNumber = 1, wolfTarget = "victim", guardTarget = "victim")
        assertThat(NightOrchestrator.night1PerkDecisiveSaves(np, Night1Immunity(knife = setOf("victim")), emptyList())).isEmpty()
    }

    @Test
    fun `同守同救 on an immune holder - the perk alone keeps them alive and is decisive`() {
        val np = night(dayNumber = 1, wolfTarget = "victim", guardTarget = "victim", antidoteUsed = true)
        assertThat(orchestrator.computePendingKills(np, Night1Immunity(knife = setOf("victim")), emptyList())).isEmpty()
        assertThat(NightOrchestrator.night1PerkDecisiveSaves(np, Night1Immunity(knife = setOf("victim")), emptyList())).containsExactly("victim")
    }

    @Test
    fun `no decisive save - no wolf target at all`() {
        val np = night(dayNumber = 1, wolfTarget = null)
        assertThat(NightOrchestrator.night1PerkDecisiveSaves(np, Night1Immunity(knife = setOf("victim")), emptyList())).isEmpty()
    }
}
