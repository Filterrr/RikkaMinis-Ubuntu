package com.openminis.app.conversation

import org.junit.Assert.*
import org.junit.Test

class OptionReferenceTest {
    private val a = "## 打包\n1. 本机打包\n2. 分支构建"
    private val b = "## 发布\n1. 测试版\n2. 正式版"

    @Test fun stopsBareChoicesWithoutUniqueEvidence() {
        for (request in listOf("用第二个方案。", "选二", "Use option 2!", "Choose the second one")) {
            assertTrue(request, OptionReference.needsClarification(request, emptyList()))
            assertTrue(request, OptionReference.needsClarification(request, listOf(a, b)))
            assertFalse(request, OptionReference.needsClarification(request, listOf(a)))
        }
        assertTrue(OptionReference.needsClarification("选第二个", listOf("$a\n\n$b")))
        assertTrue(OptionReference.needsClarification("用第三个", listOf(a)))
    }
    @Test fun bareOrdinalsAndCorrectionsNeedADistinctGroup() {
        for (request in listOf("第二个。", "第二项方案", "不是第一个，是第二个", "我说的是第2个")) {
            assertTrue(request, OptionReference.needsClarification(request, listOf(a, b)))
            assertTrue(request, OptionReference.needsClarification(request, emptyList()))
            assertFalse(request, OptionReference.needsClarification(request, listOf(a)))
        }
        assertFalse(OptionReference.needsClarification("不是第一个，是第二个文件", listOf(a, b)))
        assertFalse(OptionReference.needsClarification("打包：不是第一个，而是第二个", listOf(a, b)))
    }

    @Test fun exactQualifierResolvesOnlyAnActualOption() {
        assertFalse(OptionReference.needsClarification("打包：用第二个", listOf(a, b)))
        assertTrue(OptionReference.needsClarification("打包：用第三个", listOf(a, b)))
        assertTrue(OptionReference.needsClarification("其他：用第二个", listOf(a, b)))
        assertFalse(OptionReference.needsClarification("Build: use option 2", listOf("## Build\nOption 1: Local\nOption 2: Branch")))
    }
    @Test fun ordinaryInputsAndFakeListsAreNotConfused() {
        for (input in listOf("把第二个文件重命名", "用第二个方案打包 APK", "解释‘用第二个’这句话", "写 2 个方案", "选择 2 个模块"))
            assertFalse(input, OptionReference.needsClarification(input, listOf(a, b)))
        assertTrue(OptionReference.needsClarification("用第二个", listOf("```\n1. fake\n2. bad\n```")))
        assertTrue(OptionReference.needsClarification("用第二个", listOf(a, "x".repeat(10_001))))
    }
}
