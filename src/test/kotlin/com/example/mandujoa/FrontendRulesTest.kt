package com.example.mandujoa

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.readLines

/**
 * ADR 0010 §2 and architecture test 2: rules live on the server. The frontend must not decide what a
 * user may do from a role name or a provider code; it shows the server's answer (`canPublish`,
 * `publishBlockedReason`, `canReconnect`, ...). Codes may appear only in the labels module, which
 * turns them into words for the screen.
 */
class FrontendRulesTest {

    private val src: Path = Path.of("frontend", "src")
    private val labelsModule = "frontend/src/labels.ts"
    private val forbidden = Regex(
        """['"`](OWNER|ADMIN|MANAGER|VIEWER|GOOGLE_BUSINESS_PROFILE|MOCK|FACEBOOK|INSTAGRAM|TIKTOK|NAVER|YOUTUBE)['"`]""",
    )

    @Test
    fun `no role name or provider code outside the labels module`() {
        assertThat(src).isDirectory()
        val found = Files.walk(src).use { paths ->
            paths.filter { it.extension in setOf("ts", "tsx") && it.invariantSeparatorsPathString != labelsModule }
                .toList()
                .flatMap { file ->
                    file.readLines().mapIndexedNotNull { i, line ->
                        if (forbidden.containsMatchIn(line)) "${file.invariantSeparatorsPathString}:${i + 1}: ${line.trim()}" else null
                    }
                }
        }
        assertThat(found).describedAs("Decide on the server and send the answer; put display names in labels.ts").isEmpty()
    }

    @Test
    fun `the rule catches a role check`() {
        assertThat(forbidden.containsMatchIn("if (me.role === 'VIEWER') return null;")).isTrue()
        assertThat(forbidden.containsMatchIn("a.providerCode === \"GOOGLE_BUSINESS_PROFILE\"")).isTrue()
        assertThat(forbidden.containsMatchIn("const canPublish = me.canPublish;")).isFalse()
    }
}
