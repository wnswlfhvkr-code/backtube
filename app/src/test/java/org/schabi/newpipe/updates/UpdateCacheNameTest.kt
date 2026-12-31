package org.schabi.newpipe.updates

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCacheNameTest {
    @Test
    fun `restores file names from Android 6 and later releases`() {
        for (name in listOf("backtube-0.apk", "backtube-63123456789.apk", "backtube--2143796741.apk")) {
            assertTrue(name, isUpdateCacheName(name))
        }
    }

    @Test
    fun `rejects paths and unrelated file names`() {
        for (name in listOf(
            "../backtube-1.apk", "/backtube-1.apk", "cache/backtube--1.apk", "backtube-1.apk/extra",
            "backtube-.apk", "backtube--.apk", "backtube---1.apk", "backtube-+1.apk",
            "backtube-1xapk", "backtube-1.apk.part", "backtube-1054-update-test.apk"
        )) {
            assertFalse(name, isUpdateCacheName(name))
        }
    }
}
