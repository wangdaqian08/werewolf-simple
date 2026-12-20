package com.werewolf.config

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Single source of truth for the host-controlled speech countdown presets
 * (sheriff campaign speech and day discussion). Configured in application.yml
 * under `werewolf.host-timer.presets-seconds`; the backend accepts only these
 * durations and sends the list to the frontend in the game state.
 */
@ConfigurationProperties(prefix = "werewolf.host-timer")
data class HostTimerProperties(
    val presetsSeconds: List<Long>,
    /** The lengths only a VIP speaker may have (see SpeechService); a part of [presetsSeconds]. */
    val vipPresetsSeconds: List<Long>,
) {
    init {
        require(presetsSeconds.containsAll(vipPresetsSeconds)) { "vip-presets-seconds $vipPresetsSeconds must be in presets-seconds $presetsSeconds" }
        require((presetsSeconds - vipPresetsSeconds.toSet()).isNotEmpty()) { "presets-seconds $presetsSeconds needs a non-VIP length besides vip-presets-seconds $vipPresetsSeconds" }
    }
}
