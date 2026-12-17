package com.werewolf.unit.config

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Production logs must outlive the container: money events are logged, and a deploy makes a new
 * container. Two places must agree (CLAUDE.md, "Linked changes"): the prod profile writes a log
 * file, and docker-compose.yml keeps that folder on a volume.
 */
class ProdLogFileTest {

    private val prodYml = File("src/main/resources/application-prod.yml").readText()
    private val compose = File("../docker-compose.yml").readText()

    /** The folder of the default log file in the prod profile, e.g. /var/log/werewolf. */
    private val logDir = Regex("""name: \$\{LOG_FILE:(/[^}]+)/[^/}]+\}""").find(prodYml)?.groupValues?.get(1)

    @Test
    fun `the prod profile writes a log file`() {
        assertThat(logDir).isNotNull()
    }

    @Test
    fun `docker compose keeps the folder of that log file on a named volume`() {
        assertThat(compose).contains("- backend-logs:$logDir")
        assertThat(compose).containsPattern("""(?m)^volumes:\n(.*\n)*?  backend-logs:""")
    }
}
