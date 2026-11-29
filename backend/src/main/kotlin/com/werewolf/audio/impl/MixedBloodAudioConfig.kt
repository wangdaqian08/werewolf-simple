package com.werewolf.audio.impl

import com.werewolf.audio.RoleAudioConfig
import com.werewolf.model.PlayerRole

data class MixedBloodAudioConfig(
    override val role: PlayerRole = PlayerRole.MIXED_BLOOD,
    override val openEyesAudio: String = "mixed_blood_open_eyes.mp3",
    override val closeEyesAudio: String = "mixed_blood_close_eyes.mp3",
    override val defaultDelayMs: Long = 5000L
) : RoleAudioConfig
