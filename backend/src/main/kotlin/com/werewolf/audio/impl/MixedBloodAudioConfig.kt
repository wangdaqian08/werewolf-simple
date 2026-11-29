package com.werewolf.audio.impl

import com.werewolf.audio.RoleAudioConfig
import com.werewolf.model.PlayerRole

// The mp3 files arrive with the audio task; until then these names have no file behind them.
data class MixedBloodAudioConfig(
    override val role: PlayerRole = PlayerRole.MIXED_BLOOD,
    override val openEyesAudio: String = "mixed_blood_open_eyes.mp3",
    override val closeEyesAudio: String = "mixed_blood_close_eyes.mp3",
    override val defaultDelayMs: Long = 5000L
) : RoleAudioConfig
