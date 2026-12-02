package com.openminis.app.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [batch1] P0 回归：旧指纹用 ASCII 正则把中文整个删光，两个不同的纯中文
 * 任务都得到空指纹 → registerOrReuse 把它们误判成同一个任务，第二个
 * 委托被静默吞掉。这里钉死三件事：
 *  1. 中文是内容，不是标点；不同中文任务绝不相等。
 *  2. 同英文文件名 + 不同中文动作是不同任务。
 *  3. 执行身份（角色/工具集/模型/知识/resume）参与判等。
 */
class SubagentTaskFingerprintTest {

    @Test
    fun `distinct pure-Chinese tasks are never duplicates`() {
        assertFalse(
            SubagentTaskFingerprint.same("审查子代理调度逻辑", "审查子代理权限逻辑"),
        )
        assertFalse(
            SubagentTaskFingerprint.same("查完资料后写报告", "只看资料不要写文件"),
        )
    }

    @Test
    fun `Chinese fingerprints keep the Chinese content`() {
        val fp = SubagentTaskFingerprint.of("审查子代理调度逻辑")
        assertTrue("fingerprint must not be empty: '$fp'", fp.isNotEmpty())
        assertTrue(fp.contains("审查"))
        assertNotEquals(fp, SubagentTaskFingerprint.of("审查子代理权限逻辑"))
    }

    @Test
    fun `same file different Chinese action is a different task`() {
        assertFalse(
            SubagentTaskFingerprint.same(
                "只读审查 SubagentRunner.kt",
                "修改 SubagentRunner.kt",
            ),
        )
    }

    @Test
    fun `negation is preserved`() {
        assertFalse(SubagentTaskFingerprint.same("写文件", "不要写文件"))
        assertFalse(SubagentTaskFingerprint.same("do write the file", "do not write the file"))
    }

    @Test
    fun `identical Chinese task still dedupes`() {
        assertTrue(SubagentTaskFingerprint.same("审查子代理调度逻辑", "审查子代理调度逻辑"))
        assertTrue(
            SubagentTaskFingerprint.same(
                "审查子代理调度逻辑",
                "  审查子代理调度逻辑  \n",
            ),
        )
    }

    @Test
    fun `English politeness wrappers still normalise`() {
        assertTrue(
            SubagentTaskFingerprint.same(
                "please audit the sub-agent runner",
                "audit the sub-agent runner again",
            ),
        )
    }

    @Test
    fun `blank queries are never duplicates`() {
        assertFalse(SubagentTaskFingerprint.same("", ""))
        assertFalse(SubagentTaskFingerprint.same("   ", "\n\t"))
    }

    @Test
    fun `execution identity separates identical task text`() {
        val a = SubagentTaskFingerprint.scopedIdentityKey(role = "reviewer")
        val b = SubagentTaskFingerprint.scopedIdentityKey(role = "coder")
        assertFalse(SubagentTaskFingerprint.same("同一任务", "同一任务", a, b))
        assertTrue(SubagentTaskFingerprint.same("同一任务", "同一任务", a, a))
    }

    @Test
    fun `identity components are labelled against collisions`() {
        assertNotEquals(
            SubagentTaskFingerprint.scopedIdentityKey(role = "tools"),
            SubagentTaskFingerprint.scopedIdentityKey(toolsHash = "tools"),
        )
    }
}