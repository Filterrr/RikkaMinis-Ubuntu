package com.openminis.app.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-session-search] Contract tests for the session-search menu entry.
 *
 * The "..." menu is data-driven (ChatMenuPrefs key → ChatActionCatalog spec →
 * ChatScreen `when` branch), so a key that is missing from DEFAULT_ORDER or
 * from the action pool silently disappears from every existing install's
 * persisted order (normalizeOrder only appends known keys). These assertions
 * pin the three things that would break that chain:
 *
 *  1. the key is known to the pool at all;
 *  2. it is in the default order, so a fresh install renders it;
 *  3. it defaults to visible-in-menu / not-pinned-in-footer, matching the
 *     other menu-only entries.
 */
class SessionSearchMenuEntryTest {

    @Test
    fun searchSessionIsInActionPool() {
        assertTrue(ChatMenuPrefs.SEARCH_SESSION in ChatMenuPrefs.ALL_ENTRIES)
    }

    /**
     * [P1-artifact-center] The artifacts entry has to satisfy the same three
     * links as every other menu key, or it renders nowhere on an existing
     * install (a key missing from the pool is dropped by normalizeOrder).
     */
    @Test
    fun artifactsEntryIsWiredIntoThePoolAndDefaultsToMenuVisible() {
        assertTrue(ChatMenuPrefs.ARTIFACTS in ChatMenuPrefs.ALL_ENTRIES)
        assertTrue(ChatMenuPrefs.ARTIFACTS in ChatMenuPrefs.DEFAULT_ORDER)
        assertTrue(ChatMenuPrefs.defaultVisible(ChatMenuPrefs.ARTIFACTS))
        assertFalse(ChatMenuPrefs.defaultPinned(ChatMenuPrefs.ARTIFACTS))
        // Source-grep instead of touching ChatActionCatalog.ALL: that object's
        // initializer builds Compose ImageVectors, which needs the Compose
        // runtime — loading it here would make a pure ordering contract
        // depend on UI-library initialization. The same drift is caught by
        // reading the source, and that cannot break for unrelated reasons.
        val catalog = java.io.File(
            "src/main/java/com/openminis/app/config/ChatActionCatalog.kt",
        ).takeIf { it.isFile }
            ?: java.io.File(
                "src/android/app/src/main/java/com/openminis/app/config/ChatActionCatalog.kt",
            )
        assertTrue("ChatActionCatalog.kt not found from ${java.io.File("").absolutePath}", catalog.isFile)
        assertTrue(
            "ARTIFACTS must have a ChatActionSpec or the menu renders nothing",
            catalog.readText().contains("ChatMenuPrefs.ARTIFACTS"),
        )
    }

    @Test
    fun searchSessionIsInDefaultMenuOrder() {
        assertTrue(ChatMenuPrefs.SEARCH_SESSION in ChatMenuPrefs.DEFAULT_ORDER)
    }

    @Test
    fun searchSessionDefaultsToMenuVisibleAndUnpinned() {
        assertTrue(ChatMenuPrefs.defaultVisible(ChatMenuPrefs.SEARCH_SESSION))
        assertFalse(ChatMenuPrefs.defaultPinned(ChatMenuPrefs.SEARCH_SESSION))
    }

    @Test
    fun legacyOrderGainsSearchSessionAtTheEnd() {
        // An order persisted before this entry existed must not lose the new
        // row: normalizeOrder appends every missing known key, in ALL_ENTRIES
        // order.
        //
        // [P1-artifact-center] The tail is NOT asserted as a fixed list any
        // more. The contract this test exists to protect is "a persisted
        // order gets every new entry APPENDED and loses nothing", not
        // "SEARCH_SESSION is the last key forever" — pinning the exact tail
        // made every later append-only entry fail here, which is a false
        // alarm, and "fixing" it by reordering the new key would have
        // silently broken the append-only property for existing installs.
        // So: assert nothing is lost, the footer stays last, and each
        // appended entry lands after the previously-appended one.
        val legacy = ChatMenuPrefs.TERMINAL + "," + ChatMenuPrefs.EXPORT
        val resolved = ChatMenuPrefs.normalizeOrder(legacy, ChatMenuPrefs.ALL_ENTRIES)
        assertEquals(ChatMenuPrefs.ALL_ENTRIES.size, resolved.size)
        assertTrue(ChatMenuPrefs.SEARCH_SESSION in resolved)
        assertTrue(ChatMenuPrefs.ARTIFACTS in resolved)
        assertEquals(
            listOf(ChatMenuPrefs.TOKEN_USAGE, ChatMenuPrefs.SETTINGS),
            resolved.takeLast(2),
        )
        // Append order is the pool order: each new key lands after the last
        // one that already existed, never in the middle of the user's list.
        assertTrue(
            resolved.indexOf(ChatMenuPrefs.ARTIFACTS) >
                resolved.indexOf(ChatMenuPrefs.SEARCH_SESSION),
        )
        // Adjacent by pool order, and both strictly before the footer pair —
        // no absolute index is pinned, so the next appended entry cannot
        // break this test either.
        assertEquals(
            resolved.indexOf(ChatMenuPrefs.SEARCH_SESSION) + 1,
            resolved.indexOf(ChatMenuPrefs.ARTIFACTS),
        )
    }

    @Test
    fun sanitizeKeepsSearchSessionEvenWhenCallerOmitsIt() {
        val dirty = listOf(ChatMenuPrefs.EXPORT)
        val sanitized = ChatMenuPrefs.sanitizeForWrite(dirty, ChatMenuPrefs.ALL_ENTRIES)
        assertEquals(ChatMenuPrefs.ALL_ENTRIES.size, sanitized.size)
        assertTrue(ChatMenuPrefs.SEARCH_SESSION in sanitized)
    }
}