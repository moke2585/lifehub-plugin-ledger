package com.lifehub.plugin.ledger.apk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HostScheduleClientTest {

    @Test
    fun prefersCallingHostPackage() {
        val providers = listOf(
            "com.lifehub.app" to "com.lifehub.app.host",
            "com.lifehub.app.debug" to "com.lifehub.app.debug.host",
        )

        assertEquals(
            "com.lifehub.app.debug.host",
            HostScheduleClient.selectHostAuthority(providers, "com.lifehub.app.debug"),
        )
        assertEquals(
            "com.lifehub.app.host",
            HostScheduleClient.selectHostAuthority(providers, "com.lifehub.app"),
        )
    }

    @Test
    fun fallsBackToKnownHostPackageWhenCallerUnknown() {
        val providers = listOf(
            "com.example.other" to "com.example.other.host",
            "com.lifehub.app" to "com.lifehub.app.host",
        )

        assertEquals(
            "com.lifehub.app.host",
            HostScheduleClient.selectHostAuthority(providers, "com.example.caller"),
        )
        assertEquals(
            "com.lifehub.app.host",
            HostScheduleClient.selectHostAuthority(providers, null),
        )
    }

    @Test
    fun ignoresProviderOutsideKnownHostPackages() {
        val providers = listOf("com.example.other" to "com.example.other.host")

        assertNull(HostScheduleClient.selectHostAuthority(providers, "com.lifehub.app"))
    }

    @Test
    fun resolvesHostPackageAndAuthorityTogether() {
        val providers = listOf(
            "com.lifehub.app" to "com.lifehub.app.hostapi",
            "com.lifehub.app.debug" to "com.lifehub.app.debug.hostapi",
        )

        assertEquals(
            HostProvider("com.lifehub.app.debug", "com.lifehub.app.debug.hostapi"),
            HostScheduleClient.selectHost(providers, "com.lifehub.app.debug"),
        )
        assertEquals(
            HostProvider("com.lifehub.app", "com.lifehub.app.hostapi"),
            HostScheduleClient.selectHost(providers, "com.example.caller"),
        )
        assertNull(HostScheduleClient.selectHost(listOf("com.example.other" to "x"), null))
    }
}
