package com.example.camerax86.scan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QrCodeTest {
    @Test fun websitesShowTheirRealAddress() {
        assertEquals("example.com", readCode("https://example.com/a?b=c").label)
        assertEquals("evil.example", readCode("https://google.com@evil.example/login").label)
        assertEquals("the scheme can be in capitals", "http://EXAMPLE.COM/A", readCode("HTTP://EXAMPLE.COM/A").link)
    }

    @Test fun onlyHarmlessLinksOpen() {
        assertEquals("tel:+123", readCode("tel:+123").link)
        for (text in listOf("javascript:alert(1)", "intent://x#Intent;end", "file:///sdcard/x", "content://a/b", "market://x")) {
            assertNull(text, readCode(text).link)
        }
    }

    @Test fun wifi() {
        val code = readCode("""WIFI:T:WPA;S:My \"home\";P:pass\;word;;""")
        assertEquals("Wi-Fi: My \"home\"", code.label)
        assertEquals("pass;word", code.password)
        assertNull(readCode("WIFI:T:nopass;S:Cafe;;").password)
    }

    @Test fun anythingElseIsText() {
        val code = readCode("First line\nsecond")
        assertEquals("First line", code.label)
        assertNull(code.link)
        assertNull(code.password)
        assertTrue(readCode("x".repeat(500)).label.length <= 40)
        assertEquals("a colon alone is no link", null, readCode("Note: buy milk").link)
    }

    @Test fun brokenLinksStillShow() = assertEquals("https://exa mple", readCode("https://exa mple").label)
}
