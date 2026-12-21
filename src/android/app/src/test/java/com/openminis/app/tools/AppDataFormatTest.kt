package com.openminis.app.tools

import org.junit.Assert.assertTrue
import org.junit.Test

class AppDataFormatTest {

    @Test
    fun `usage summary totals and per-model lines`() {
        val out = AppDataFormat.usageSummary(
            listOf(
                AppDataFormat.UsageStat("m1", 100, 50, 10, 5, 2, 3),
                AppDataFormat.UsageStat("m2", 200, 20, 0, 0, 1, 1),
            ),
            days = 30,
        )
        assertTrue(out.contains("last 30d"))
        assertTrue(out.contains("total in=315 out=70"))
        assertTrue(out.contains("- m2 |"))
        assertTrue(out.contains("- m1 |"))
        // m1 is sorted before m2? sortedByDescending(input+output): m1=150, m2=220 → m2 first
        assertTrue(out.indexOf("- m2") < out.indexOf("- m1"))
    }

    @Test
    fun `empty usage says so`() {
        val out = AppDataFormat.usageSummary(emptyList(), days = 7)
        assertTrue(out.contains("0 usage records"))
    }
}
