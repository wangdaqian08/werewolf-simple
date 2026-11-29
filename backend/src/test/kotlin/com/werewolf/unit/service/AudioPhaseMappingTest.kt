package com.werewolf.unit.service

import com.werewolf.audio.RoleRegistry
import com.werewolf.audio.impl.*
import com.werewolf.model.DaySubPhase
import com.werewolf.model.GamePhase
import com.werewolf.model.NightSubPhase
import com.werewolf.model.PlayerRole
import com.werewolf.model.Room
import com.werewolf.service.AudioService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class AudioPhaseMappingTest {

    private lateinit var audioService: AudioService

    @BeforeEach
    fun setUp() {
        // Manually register role audio configs for testing
        RoleRegistry.registerAll(listOf(
            WerewolfAudioConfig(),
            SeerAudioConfig(),
            WitchAudioConfig(),
            GuardAudioConfig(),
            HunterAudioConfig(),
            IdiotAudioConfig(),
            VillagerAudioConfig(),
            MechanicalWolfAudioConfig(),
            MediumAudioConfig(),
            GravekeeperAudioConfig(),
            GargoyleAudioConfig(),
            WolfBeautyAudioConfig(),
            MixedBloodAudioConfig()
        ))
        
        audioService = AudioService()
    }

    // ── Audio File to Phase Mapping Tests ─────────────────────────────────────

    @Test
    fun `Audio file mapping - goes_dark_close_eyes mp3 must only be used for NIGHT phase initialization`() {
        val room = room()
        
        // Test: goes_dark_close_eyes.mp3 should appear in DAY -> NIGHT transition
        // When transitioning directly to WEREWOLF_PICK, it also includes role audio
        val sequence = audioService.calculatePhaseTransition(
            gameId = 1,
            oldPhase = GamePhase.DAY_DISCUSSION,
            newPhase = GamePhase.NIGHT,
            oldSubPhase = null,
            newSubPhase = NightSubPhase.WEREWOLF_PICK.name,
            room = room,
        )

        // wolf_open_eyes is now broadcast by the night coroutine, not by calculatePhaseTransition
        assertThat(sequence.audioFiles).containsExactly("goes_dark_close_eyes.mp3", "wolf_howl.mp3")
        assertThat(sequence.phase).isEqualTo(GamePhase.NIGHT)
    }

    @Test
    fun `Audio file mapping - day_time mp3 must only be used for NIGHT to DAY transition`() {
        val room = room()
        
        // Test: day_time.mp3 should only appear in NIGHT -> DAY transition
        val sequence = audioService.calculatePhaseTransition(
            gameId = 1,
            oldPhase = GamePhase.NIGHT,
            newPhase = GamePhase.DAY_DISCUSSION,
            oldSubPhase = NightSubPhase.GUARD_PICK.name,
            newSubPhase = DaySubPhase.RESULT_HIDDEN.name,
            room = room,
        )

        assertThat(sequence.audioFiles).containsExactly("rooster_crowing.mp3", "day_time.mp3")
        assertThat(sequence.phase).isEqualTo(GamePhase.DAY_DISCUSSION)
    }

    @Test
    fun `Audio file mapping - wolf_open_eyes mp3 must only be used for WEREWOLF_PICK phase`() {
        // Test: wolf_open_eyes.mp3 should only appear for WEREWOLF_PICK
        val sequence = audioService.calculateNightSubPhaseTransition(
            gameId = 1,
            oldSubPhase = NightSubPhase.WAITING,
            newSubPhase = NightSubPhase.WEREWOLF_PICK,
        )

        assertThat(sequence.audioFiles).containsExactly("wolf_open_eyes.mp3")
        assertThat(sequence.subPhase).isEqualTo(NightSubPhase.WEREWOLF_PICK.name)
    }

    @Test
    fun `Audio file mapping - wolf_close_eyes mp3 must only be used when leaving WEREWOLF_PICK phase`() {
        // Test: wolf_close_eyes.mp3 should only appear when transitioning FROM WEREWOLF_PICK
        val sequence = audioService.calculateNightSubPhaseTransition(
            gameId = 1,
            oldSubPhase = NightSubPhase.WEREWOLF_PICK,
            newSubPhase = NightSubPhase.WITCH_ACT,
        )

        assertThat(sequence.audioFiles).contains("wolf_close_eyes.mp3")
        assertThat(sequence.audioFiles).isNotEqualTo(listOf("wolf_close_eyes.mp3"))
    }

    @Test
    fun `Audio file mapping - seer_open_eyes mp3 must only be used for SEER_PICK phase`() {
        // Test: seer_open_eyes.mp3 should only appear for SEER_PICK
        val sequence = audioService.calculateNightSubPhaseTransition(
            gameId = 1,
            oldSubPhase = NightSubPhase.WITCH_ACT,
            newSubPhase = NightSubPhase.SEER_PICK,
        )

        assertThat(sequence.audioFiles).contains("seer_open_eyes.mp3")
        assertThat(sequence.subPhase).isEqualTo(NightSubPhase.SEER_PICK.name)
    }

    @Test
    fun `MEDIUM_PICK opens with medium_open_eyes mp3`() {
        val sequence = audioService.calculateNightSubPhaseTransition(
            gameId = 1,
            oldSubPhase = NightSubPhase.WITCH_ACT,
            newSubPhase = NightSubPhase.MEDIUM_PICK,
        )
        assertThat(sequence.audioFiles).containsExactly("witch_close_eyes.mp3", "medium_open_eyes.mp3")
    }

    @Test
    fun `MEDIUM_RESULT has no open-eyes audio`() {
        assertThat(audioService.calculateOpenEyesAudio(NightSubPhase.MEDIUM_RESULT)).isNull()
        val entering = audioService.calculateNightSubPhaseTransition(
            gameId = 1, oldSubPhase = NightSubPhase.MEDIUM_PICK, newSubPhase = NightSubPhase.MEDIUM_RESULT,
        )
        assertThat(entering.audioFiles).isEmpty()
        val leaving = audioService.calculateNightSubPhaseTransition(
            gameId = 1, oldSubPhase = NightSubPhase.MEDIUM_RESULT, newSubPhase = NightSubPhase.GUARD_PICK,
        )
        assertThat(leaving.audioFiles).contains("medium_close_eyes.mp3")
    }

    @Test
    fun `GRAVEKEEPER_RESULT plays gravekeeper open and close audio`() {
        // A one-sub-phase turn like WITCH_ACT: it opens on entry and closes on exit, despite the RESULT name.
        assertThat(audioService.calculateOpenEyesAudio(NightSubPhase.GRAVEKEEPER_RESULT)).isEqualTo("gravekeeper_open_eyes.mp3")
        val entering = audioService.calculateNightSubPhaseTransition(
            gameId = 1, oldSubPhase = NightSubPhase.SEER_RESULT, newSubPhase = NightSubPhase.GRAVEKEEPER_RESULT,
        )
        assertThat(entering.audioFiles).containsExactly("seer_close_eyes.mp3", "gravekeeper_open_eyes.mp3")
        val leaving = audioService.calculateNightSubPhaseTransition(
            gameId = 1, oldSubPhase = NightSubPhase.GRAVEKEEPER_RESULT, newSubPhase = NightSubPhase.GUARD_PICK,
        )
        assertThat(leaving.audioFiles).containsExactly("gravekeeper_close_eyes.mp3", "guard_open_eyes.mp3")
    }

    @Test
    fun `GARGOYLE_PICK opens with gargoyle audio and GARGOYLE_RESULT closes it`() {
        assertThat(audioService.calculateOpenEyesAudio(NightSubPhase.GARGOYLE_PICK)).isEqualTo("gargoyle_open_eyes.mp3")
        assertThat(audioService.calculateOpenEyesAudio(NightSubPhase.GARGOYLE_RESULT)).isNull()
        val entering = audioService.calculateNightSubPhaseTransition(
            gameId = 1, oldSubPhase = NightSubPhase.GARGOYLE_PICK, newSubPhase = NightSubPhase.GARGOYLE_RESULT,
        )
        assertThat(entering.audioFiles).isEmpty()
        val leaving = audioService.calculateNightSubPhaseTransition(
            gameId = 1, oldSubPhase = NightSubPhase.GARGOYLE_RESULT, newSubPhase = NightSubPhase.WEREWOLF_PICK,
        )
        assertThat(leaving.audioFiles).containsExactly("gargoyle_close_eyes.mp3", "wolf_open_eyes.mp3")
        // The night's first turn after WAITING opens with the gargoyle.
        val fromWaiting = audioService.calculateNightSubPhaseTransition(
            gameId = 1, oldSubPhase = NightSubPhase.WAITING, newSubPhase = NightSubPhase.GARGOYLE_PICK,
        )
        assertThat(fromWaiting.audioFiles).containsExactly("gargoyle_open_eyes.mp3")
    }

    @Test
    fun `MIXED_BLOOD_PICK opens with mixed_blood_open_eyes and closes with mixed_blood_close_eyes`() {
        assertThat(audioService.calculateOpenEyesAudio(NightSubPhase.MIXED_BLOOD_PICK)).isEqualTo("mixed_blood_open_eyes.mp3")
        assertThat(audioService.calculateCloseEyesAudio(NightSubPhase.MIXED_BLOOD_PICK)).isEqualTo("mixed_blood_close_eyes.mp3")
        val fromWaiting = audioService.calculateNightSubPhaseTransition(
            gameId = 1, oldSubPhase = NightSubPhase.WAITING, newSubPhase = NightSubPhase.MIXED_BLOOD_PICK,
        )
        assertThat(fromWaiting.audioFiles).containsExactly("mixed_blood_open_eyes.mp3")
        val leaving = audioService.calculateNightSubPhaseTransition(
            gameId = 1, oldSubPhase = NightSubPhase.MIXED_BLOOD_PICK, newSubPhase = NightSubPhase.GARGOYLE_PICK,
        )
        assertThat(leaving.audioFiles).containsExactly("mixed_blood_close_eyes.mp3", "gargoyle_open_eyes.mp3")
    }

    @Test
    fun `dead gargoyle plays one open-close pair`() {
        val sequence = audioService.calculateDeadRoleAudioSequence(
            gameId = 1,
            skippedRoles = listOf(NightSubPhase.GARGOYLE_PICK, NightSubPhase.GARGOYLE_RESULT),
            targetSubPhase = NightSubPhase.WEREWOLF_PICK,
        )
        assertThat(sequence.audioFiles).containsExactly("gargoyle_open_eyes.mp3", "gargoyle_close_eyes.mp3", "wolf_open_eyes.mp3")
    }

    @Test
    fun `WOLF_BEAUTY_PICK follows the wolves with its own open and close audio`() {
        assertThat(audioService.calculateOpenEyesAudio(NightSubPhase.WOLF_BEAUTY_PICK)).isEqualTo("wolf_beauty_open_eyes.mp3")
        val entering = audioService.calculateNightSubPhaseTransition(
            gameId = 1, oldSubPhase = NightSubPhase.WEREWOLF_PICK, newSubPhase = NightSubPhase.WOLF_BEAUTY_PICK,
        )
        assertThat(entering.audioFiles).containsExactly("wolf_close_eyes.mp3", "wolf_beauty_open_eyes.mp3")
        val leaving = audioService.calculateNightSubPhaseTransition(
            gameId = 1, oldSubPhase = NightSubPhase.WOLF_BEAUTY_PICK, newSubPhase = NightSubPhase.WITCH_ACT,
        )
        assertThat(leaving.audioFiles).containsExactly("wolf_beauty_close_eyes.mp3", "witch_open_eyes.mp3")
    }

    @Test
    fun `dead wolf beauty plays one open-close pair`() {
        val sequence = audioService.calculateDeadRoleAudioSequence(
            gameId = 1,
            skippedRoles = listOf(NightSubPhase.WOLF_BEAUTY_PICK),
            targetSubPhase = NightSubPhase.WITCH_ACT,
        )
        assertThat(sequence.audioFiles).containsExactly("wolf_beauty_open_eyes.mp3", "wolf_beauty_close_eyes.mp3", "witch_open_eyes.mp3")
    }

    @Test
    fun `MECH_WOLF_PICK opens with mech_wolf_open_eyes mp3`() {
        val sequence = audioService.calculateNightSubPhaseTransition(
            gameId = 1,
            oldSubPhase = NightSubPhase.WEREWOLF_PICK,
            newSubPhase = NightSubPhase.MECH_WOLF_PICK,
        )
        assertThat(sequence.audioFiles).containsExactly("wolf_close_eyes.mp3", "mech_wolf_open_eyes.mp3")
        assertThat(audioService.calculateOpenEyesAudio(NightSubPhase.MECH_WOLF_RESULT)).isNull()
    }

    @Test
    fun `dead medium and mech wolf play one open-close pair each`() {
        val sequence = audioService.calculateDeadRoleAudioSequence(
            gameId = 1,
            skippedRoles = listOf(
                NightSubPhase.MECH_WOLF_PICK, NightSubPhase.MECH_WOLF_RESULT,
                NightSubPhase.MEDIUM_PICK, NightSubPhase.MEDIUM_RESULT,
            ),
            targetSubPhase = NightSubPhase.GUARD_PICK,
        )
        assertThat(sequence.audioFiles).containsExactly(
            "mech_wolf_open_eyes.mp3", "mech_wolf_close_eyes.mp3",
            "medium_open_eyes.mp3", "medium_close_eyes.mp3",
            "guard_open_eyes.mp3",
        )
    }

    @Test
    fun `Audio file mapping - seer_close_eyes mp3 must only be used when leaving SEER_RESULT`() {
        // Test: seer_close_eyes.mp3 should NOT appear when leaving SEER_PICK
        val sequence1 = audioService.calculateNightSubPhaseTransition(
            gameId = 1,
            oldSubPhase = NightSubPhase.SEER_PICK,
            newSubPhase = NightSubPhase.SEER_RESULT,
        )
        assertThat(sequence1.audioFiles).isEmpty()

        // Test: seer_close_eyes.mp3 should appear when leaving SEER_RESULT
        val sequence2 = audioService.calculateNightSubPhaseTransition(
            gameId = 1,
            oldSubPhase = NightSubPhase.SEER_RESULT,
            newSubPhase = NightSubPhase.GUARD_PICK,
        )
        assertThat(sequence2.audioFiles).contains("seer_close_eyes.mp3")
    }

    @Test
    fun `Audio file mapping - witch_open_eyes mp3 must only be used for WITCH_ACT phase`() {
        // Test: witch_open_eyes.mp3 should only appear for WITCH_ACT
        val sequence = audioService.calculateNightSubPhaseTransition(
            gameId = 1,
            oldSubPhase = NightSubPhase.WEREWOLF_PICK,
            newSubPhase = NightSubPhase.WITCH_ACT,
        )

        assertThat(sequence.audioFiles).contains("witch_open_eyes.mp3")
        assertThat(sequence.subPhase).isEqualTo(NightSubPhase.WITCH_ACT.name)
    }

    @Test
    fun `Audio file mapping - witch_close_eyes mp3 must only be used when leaving WITCH_ACT phase`() {
        // Test: witch_close_eyes.mp3 should only appear when transitioning FROM WITCH_ACT
        val sequence = audioService.calculateNightSubPhaseTransition(
            gameId = 1,
            oldSubPhase = NightSubPhase.WITCH_ACT,
            newSubPhase = NightSubPhase.SEER_PICK,
        )

        assertThat(sequence.audioFiles).contains("witch_close_eyes.mp3")
    }

    @Test
    fun `Audio file mapping - guard_open_eyes mp3 must only be used for GUARD_PICK phase`() {
        // Test: guard_open_eyes.mp3 should only appear for GUARD_PICK
        val sequence = audioService.calculateNightSubPhaseTransition(
            gameId = 1,
            oldSubPhase = NightSubPhase.SEER_RESULT,
            newSubPhase = NightSubPhase.GUARD_PICK,
        )

        assertThat(sequence.audioFiles).contains("guard_open_eyes.mp3")
        assertThat(sequence.subPhase).isEqualTo(NightSubPhase.GUARD_PICK.name)
    }

    @Test
    fun `Audio file mapping - guard_close_eyes mp3 must only be used when leaving GUARD_PICK phase`() {
        // Test: guard_close_eyes.mp3 should only appear when transitioning FROM GUARD_PICK
        val room = room(hasGuard = true)
        val sequence = audioService.calculatePhaseTransition(
            gameId = 1,
            oldPhase = GamePhase.NIGHT,
            newPhase = GamePhase.DAY_DISCUSSION,
            oldSubPhase = NightSubPhase.GUARD_PICK.name,
            newSubPhase = DaySubPhase.RESULT_HIDDEN.name,
            room = room,
        )

        // guard_close_eyes.mp3 is NOT in the sequence for NIGHT -> DAY transition
        // This is because the sequence only contains "day_time.mp3"
        assertThat(sequence.audioFiles).doesNotContain("guard_close_eyes.mp3")
    }

    // ── Audio Sequence Correctness Tests ────────────────────────────────────────

    @Test
    fun `Audio sequence correctness - must have consistent close eye then open eye pattern`() {
        // Test: All night sub-phase transitions should follow the pattern: close eyes → open eyes
        val transitions = listOf(
            Pair(NightSubPhase.WEREWOLF_PICK, NightSubPhase.WITCH_ACT),
            Pair(NightSubPhase.WITCH_ACT, NightSubPhase.SEER_PICK),
            Pair(NightSubPhase.SEER_PICK, NightSubPhase.SEER_RESULT),
            Pair(NightSubPhase.SEER_RESULT, NightSubPhase.GUARD_PICK),
        )

        transitions.forEach { (oldSubPhase, newSubPhase) ->
            val sequence = audioService.calculateNightSubPhaseTransition(
                gameId = 1,
                oldSubPhase = oldSubPhase,
                newSubPhase = newSubPhase,
            )

            if (sequence.audioFiles.size == 2) {
                // Should be [close eyes, open eyes]
                assertThat(sequence.audioFiles[0]).contains("close_eyes")
                assertThat(sequence.audioFiles[1]).contains("open_eyes")
            } else if (sequence.audioFiles.size == 1) {
                // Should be close eyes only (for SEER_RESULT)
                assertThat(sequence.audioFiles[0]).contains("close_eyes")
            }
        }
    }

    @Test
    fun `Audio sequence correctness - must not have conflicting audio files`() {
        // Test: No sequence should contain both "闭眼" and "睁眼" for the same role
        val sequence = audioService.calculateNightSubPhaseTransition(
            gameId = 1,
            oldSubPhase = NightSubPhase.WEREWOLF_PICK,
            newSubPhase = NightSubPhase.WITCH_ACT,
        )

        // Sequence should be: ["wolf_close_eyes.mp3", "witch_open_eyes.mp3"]
        // Not: ["wolf_close_eyes.mp3", "wolf_open_eyes.mp3"]
        assertThat(sequence.audioFiles).doesNotContain("wolf_open_eyes.mp3")
        assertThat(sequence.audioFiles).doesNotContain("witch_close_eyes.mp3")
    }

    @Test
    fun `Audio sequence correctness - priority must reflect audio importance`() {
        // Test: Main phase transitions should have higher priority
        val dayToNightSequence = audioService.calculatePhaseTransition(
            gameId = 1,
            oldPhase = GamePhase.DAY_DISCUSSION,
            newPhase = GamePhase.NIGHT,
            oldSubPhase = null,
            newSubPhase = NightSubPhase.WEREWOLF_PICK.name,
            room = room(),
        )

        val subPhaseSequence = audioService.calculateNightSubPhaseTransition(
            gameId = 1,
            oldSubPhase = NightSubPhase.WEREWOLF_PICK,
            newSubPhase = NightSubPhase.WITCH_ACT,
        )

        // Main phase transitions have priority 10, sub-phase transitions have priority 5
        assertThat(dayToNightSequence.priority).isEqualTo(10)
        assertThat(subPhaseSequence.priority).isEqualTo(5)
    }

    @Test
    fun `Audio sequence correctness - non-audio phases must have priority 0`() {
        // Test: Non-audio phases should have priority 0
        val sequence = audioService.calculatePhaseTransition(
            gameId = 1,
            oldPhase = GamePhase.ROLE_REVEAL,
            newPhase = GamePhase.SHERIFF_ELECTION,
            oldSubPhase = null,
            newSubPhase = null,
            room = room(),
        )

        assertThat(sequence.priority).isEqualTo(0)
        assertThat(sequence.audioFiles).isEmpty()
    }

    // ── Audio Sequence State Consistency Tests ────────────────────────────────

    @Test
    fun `Audio sequence state consistency - phase field must always match game phase`() {
        val room = room()
        
        // Test NIGHT phase
        val nightSequence = audioService.calculatePhaseTransition(
            gameId = 1,
            oldPhase = GamePhase.DAY_DISCUSSION,
            newPhase = GamePhase.NIGHT,
            oldSubPhase = null,
            newSubPhase = NightSubPhase.WEREWOLF_PICK.name,
            room = room,
        )
        assertThat(nightSequence.phase).isEqualTo(GamePhase.NIGHT)

        // Test DAY phase
        val daySequence = audioService.calculatePhaseTransition(
            gameId = 1,
            oldPhase = GamePhase.NIGHT,
            newPhase = GamePhase.DAY_DISCUSSION,
            oldSubPhase = NightSubPhase.GUARD_PICK.name,
            newSubPhase = DaySubPhase.RESULT_HIDDEN.name,
            room = room,
        )
        assertThat(daySequence.phase).isEqualTo(GamePhase.DAY_DISCUSSION)

        // Test non-audio phase
        val nonAudioSequence = audioService.calculatePhaseTransition(
            gameId = 1,
            oldPhase = GamePhase.ROLE_REVEAL,
            newPhase = GamePhase.SHERIFF_ELECTION,
            oldSubPhase = null,
            newSubPhase = null,
            room = room(),
        )
        assertThat(nonAudioSequence.phase).isEqualTo(GamePhase.SHERIFF_ELECTION)
    }

    @Test
    fun `Audio sequence state consistency - subPhase field must match when in NIGHT phase`() {
        // Test all NIGHT sub-phases
        val nightSubPhases = listOf(
            NightSubPhase.WEREWOLF_PICK,
            NightSubPhase.SEER_PICK,
            NightSubPhase.SEER_RESULT,
            NightSubPhase.WITCH_ACT,
            NightSubPhase.GUARD_PICK,
        )

        nightSubPhases.forEach { subPhase ->
            val sequence = audioService.calculateNightSubPhaseTransition(
                gameId = 1,
                oldSubPhase = NightSubPhase.WAITING,
                newSubPhase = subPhase,
            )

            assertThat(sequence.phase).isEqualTo(GamePhase.NIGHT)
            assertThat(sequence.subPhase).isEqualTo(subPhase.name)
        }
    }

    @Test
    fun `Audio sequence state consistency - subPhase field must be null for non-NIGHT phases`() {
        val room = room()
        
        // Test DAY phase
        val daySequence = audioService.calculatePhaseTransition(
            gameId = 1,
            oldPhase = GamePhase.NIGHT,
            newPhase = GamePhase.DAY_DISCUSSION,
            oldSubPhase = NightSubPhase.GUARD_PICK.name,
            newSubPhase = DaySubPhase.RESULT_HIDDEN.name,
            room = room,
        )
        assertThat(daySequence.subPhase).isEqualTo(DaySubPhase.RESULT_HIDDEN.name)

        // Test non-audio phase
        val nonAudioSequence = audioService.calculatePhaseTransition(
            gameId = 1,
            oldPhase = GamePhase.ROLE_REVEAL,
            newPhase = GamePhase.SHERIFF_ELECTION,
            oldSubPhase = null,
            newSubPhase = null,
            room = room(),
        )
        assertThat(nonAudioSequence.subPhase).isNull()
    }

    // ── Audio File Validation Tests ─────────────────────────────────────────────

    @Test
    fun `Audio file validation - all audio files must be mp3 format`() {
        val allSequences = listOf(
            // Main phase transitions
            audioService.calculatePhaseTransition(
                gameId = 1, oldPhase = GamePhase.DAY_DISCUSSION, newPhase = GamePhase.NIGHT,
                oldSubPhase = null, newSubPhase = NightSubPhase.WEREWOLF_PICK.name, room = room(),
            ),
            audioService.calculatePhaseTransition(
                gameId = 1, oldPhase = GamePhase.NIGHT, newPhase = GamePhase.DAY_DISCUSSION,
                oldSubPhase = NightSubPhase.GUARD_PICK.name, newSubPhase = DaySubPhase.RESULT_HIDDEN.name, room = room(),
            ),
            // Night sub-phase transitions
            audioService.calculateNightSubPhaseTransition(
                gameId = 1, oldSubPhase = NightSubPhase.WAITING, newSubPhase = NightSubPhase.WEREWOLF_PICK,
            ),
            audioService.calculateNightSubPhaseTransition(
                gameId = 1, oldSubPhase = NightSubPhase.WEREWOLF_PICK, newSubPhase = NightSubPhase.WITCH_ACT,
            ),
            audioService.calculateNightSubPhaseTransition(
                gameId = 1, oldSubPhase = NightSubPhase.WITCH_ACT, newSubPhase = NightSubPhase.SEER_PICK,
            ),
            audioService.calculateNightSubPhaseTransition(
                gameId = 1, oldSubPhase = NightSubPhase.SEER_PICK, newSubPhase = NightSubPhase.SEER_RESULT,
            ),
            audioService.calculateNightSubPhaseTransition(
                gameId = 1, oldSubPhase = NightSubPhase.SEER_RESULT, newSubPhase = NightSubPhase.GUARD_PICK,
            ),
        )

        // Verify all audio files are mp3 format
        allSequences.forEach { sequence ->
            sequence.audioFiles.forEach { audioFile ->
                assertThat(audioFile).endsWith(".mp3")
            }
        }
    }

    @Test
    fun `Audio file validation - audio files must not contain duplicates in sequence`() {
        val sequence = audioService.calculateNightSubPhaseTransition(
            gameId = 1,
            oldSubPhase = NightSubPhase.WEREWOLF_PICK,
            newSubPhase = NightSubPhase.WITCH_ACT,
        )

        // Verify no duplicate audio files
        assertThat(sequence.audioFiles).doesNotHaveDuplicates()
    }

    // ── Variant B Day-1 morning audio (the rooster + day_time placement) ─────

    @Test
    fun `Variant B - NIGHT to SHERIFF_ELECTION emits the morning cue (rooster + day_time)`() {
        // The Variant B morning audio rides the NIGHT->SHERIFF_ELECTION
        // transition (Day 1 only) so players get an "open eyes" cue right
        // after guard_close_eyes finishes. Without this, the campaign starts
        // in silence and players don't know when to look up.
        val sequence = audioService.calculatePhaseTransition(
            gameId = 1,
            oldPhase = GamePhase.NIGHT,
            newPhase = GamePhase.SHERIFF_ELECTION,
            oldSubPhase = NightSubPhase.GUARD_PICK.name,
            newSubPhase = "SIGNUP",
            room = room(),
        )

        assertThat(sequence.audioFiles).containsExactly("rooster_crowing.mp3", "day_time.mp3")
        assertThat(sequence.phase).isEqualTo(GamePhase.SHERIFF_ELECTION)
        assertThat(sequence.priority).isEqualTo(10)
    }

    @Test
    fun `Variant B - SHERIFF_ELECTION to DAY_DISCUSSION suppresses the morning cue (already played)`() {
        // The morning cue was emitted at SHERIFF_ELECTION entry. When the
        // election auto-advances to DAY_DISCUSSION on Day 1, repeating the
        // cue would be a duplicate. The DAY_DISCUSSION branch must check
        // oldPhase and skip the audio in this case.
        val sequence = audioService.calculatePhaseTransition(
            gameId = 1,
            oldPhase = GamePhase.SHERIFF_ELECTION,
            newPhase = GamePhase.DAY_DISCUSSION,
            oldSubPhase = "RESULT",
            newSubPhase = DaySubPhase.RESULT_HIDDEN.name,
            room = room(),
        )

        assertThat(sequence.audioFiles).isEmpty()
        assertThat(sequence.phase).isEqualTo(GamePhase.DAY_DISCUSSION)
        assertThat(sequence.priority).isEqualTo(0)
    }

    @Test
    fun `Variant B - NIGHT to DAY_DISCUSSION (Day 2+) still emits the morning cue (regression guard)`() {
        // Day 2+ has no sheriff election in the way, so the morning cue rides
        // the NIGHT->DAY_DISCUSSION transition — the pre-Variant-B path.
        // This must keep working unchanged.
        val sequence = audioService.calculatePhaseTransition(
            gameId = 1,
            oldPhase = GamePhase.NIGHT,
            newPhase = GamePhase.DAY_DISCUSSION,
            oldSubPhase = NightSubPhase.GUARD_PICK.name,
            newSubPhase = DaySubPhase.RESULT_HIDDEN.name,
            room = room(),
        )

        assertThat(sequence.audioFiles).containsExactly("rooster_crowing.mp3", "day_time.mp3")
        assertThat(sequence.priority).isEqualTo(10)
    }

    @Test
    fun `Variant B - non-NIGHT to SHERIFF_ELECTION does not emit morning cue (edge case)`() {
        // Only the NIGHT->SHERIFF_ELECTION path triggers the morning audio.
        // Any other entry (e.g. an unusual reconnect or test setup) stays
        // silent so the cue isn't replayed out of context.
        val sequence = audioService.calculatePhaseTransition(
            gameId = 1,
            oldPhase = GamePhase.ROLE_REVEAL,
            newPhase = GamePhase.SHERIFF_ELECTION,
            oldSubPhase = null,
            newSubPhase = "SIGNUP",
            room = room(),
        )

        assertThat(sequence.audioFiles).isEmpty()
        assertThat(sequence.priority).isEqualTo(0)
    }

    // ── Helper Functions ──────────────────────────────────────────────────────

    private fun room(
        hasSeer: Boolean = false,
        hasWitch: Boolean = false,
        hasGuard: Boolean = false,
    ) = Room(
        roomCode = "ABCD",
        hostUserId = "host:001",
        totalPlayers = 6,
        hasSeer = hasSeer,
        hasWitch = hasWitch,
        hasGuard = hasGuard,
    )
}