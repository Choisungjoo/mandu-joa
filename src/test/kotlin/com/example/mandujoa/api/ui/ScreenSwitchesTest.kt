package com.example.mandujoa.api.ui

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.mock.env.MockEnvironment

/** The menu and the 404 filter read the same switches; a missing switch means on. */
class ScreenSwitchesTest {

    private fun switches(vararg props: Pair<String, String>) =
        ScreenSwitches(MockEnvironment().apply { props.forEach { (k, v) -> setProperty(k, v) } })

    @Test
    fun `missing switches mean both screens, user screens first`() {
        val s = switches()
        assertThat(s.available.map { it.path }).containsExactly("/app/", "/status/")
        assertThat(s.offPrefixes).isEmpty()
    }

    @Test
    fun `a screen that is off is neither listed nor reachable`() {
        val noStatus = switches("app.status.enabled" to "false")
        assertThat(noStatus.available.map { it.id }).containsExactly("app")
        assertThat(noStatus.offPrefixes).containsExactly("/status")

        val noUi = switches("app.ui.enabled" to "false")
        assertThat(noUi.available.map { it.id }).containsExactly("status")
        assertThat(noUi.offPrefixes).containsExactly("/app")
    }

    @Test
    fun `prod settings list nothing`() {
        val prod = switches("app.ui.enabled" to "false", "app.status.enabled" to "false")
        assertThat(prod.available).isEmpty()
        assertThat(prod.offPrefixes).containsExactly("/app", "/status")
    }
}
