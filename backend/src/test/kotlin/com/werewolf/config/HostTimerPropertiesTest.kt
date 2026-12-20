package com.werewolf.config

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.boot.env.YamlPropertySourceLoader
import org.springframework.core.env.StandardEnvironment
import org.springframework.core.io.ClassPathResource

/**
 * The host timer presets are configured once, in the base application.yml,
 * and every screen (sheriff speech, day discussion) uses that single list.
 */
class HostTimerPropertiesTest {

    @Test
    fun `base application yml configures the 75s and 3 minute host timer presets, 3 minutes for a VIP only`() {
        val env = StandardEnvironment()
        YamlPropertySourceLoader().load("application.yml", ClassPathResource("application.yml"))
            .forEach { env.propertySources.addLast(it) }

        val props = Binder.get(env).bind("werewolf.host-timer", HostTimerProperties::class.java).get()

        assertThat(props.presetsSeconds).containsExactly(75L, 180L)
        assertThat(props.vipPresetsSeconds).containsExactly(180L)
        // A VIP length must be one of the lengths: a typo stops startup instead of locking nothing.
        org.assertj.core.api.Assertions.assertThatThrownBy { HostTimerProperties(listOf(75L, 180L), listOf(120L)) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `startup stops when every length is VIP-only - a speaker who is not a VIP would have none to start`() {
        org.assertj.core.api.Assertions.assertThatThrownBy { HostTimerProperties(listOf(75L, 180L), listOf(75L, 180L)) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("non-VIP")
    }
}
