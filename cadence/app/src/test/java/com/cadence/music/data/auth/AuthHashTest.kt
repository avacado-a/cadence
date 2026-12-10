package com.cadence.music.data.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthHashTest {
    @Test
    fun computesValidSapisidHashFormat() {
        val hash = AuthHashUtil.computeSapisidHash("test_sapisid_value", 1700000000L)
        assertTrue(hash.startsWith("SAPISIDHASH 1700000000_"))
        val hexPart = hash.substringAfter("_")
        assertEquals(40, hexPart.length)
        assertTrue(hexPart.all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test
    fun extractsSapisidFromCookieString() {
        val cookie = "VISITOR_INFO1_LIVE=xyz; SAPISID=abc123def; SID=foo"
        assertEquals("abc123def", AuthHashUtil.extractSapisidFromCookie(cookie))
    }
}
