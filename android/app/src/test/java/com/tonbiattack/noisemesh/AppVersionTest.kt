package com.tonbiattack.noisemesh

import org.junit.Assert.assertEquals
import org.junit.Test

class AppVersionTest {
    @Test
    fun versionNameIsDefined() {
        assertEquals("0.1.0", BuildConfig.VERSION_NAME)
    }
}
