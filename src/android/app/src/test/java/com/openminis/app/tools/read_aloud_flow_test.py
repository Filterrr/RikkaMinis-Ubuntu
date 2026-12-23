#!/usr/bin/env python3
"""Narrow JVM integration test: production ReadAloudTool + ReadAloudController.

Only android.content.Context and TextToSpeechManager are substituted. The tool
object is extracted verbatim (not a rewritten execute), controller and coroutine
scheduling/cancellation are real. No Android SDK/device/audio is exercised.
Needs kotlinc, Java17, JUnit4, JSON, coroutines-core and coroutines-test 1.9.0;
pass their jar directory as --jars. Generated sources stay in a TemporaryDirectory.
"""
import argparse
from pathlib import Path
import subprocess
import tempfile


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--kotlinc', default='/tmp/kotlinc/bin/kotlinc')
    parser.add_argument('--jars', default='/tmp/jars', type=Path)
    parser.add_argument('--coroutines-test', type=Path)
    args = parser.parse_args()
    app = next(p for p in Path(__file__).resolve().parents if (p / 'src/main/java/com/openminis/app/tools/AppDataTools.kt').is_file())
    src = app / 'src/main/java/com/openminis/app'
    test = app / 'src/test/java/com/openminis/app'
    jars = [args.jars / n for n in ['junit-4.13.2.jar', 'hamcrest-core-1.3.jar',
            'json-20231013.jar', 'kotlinx-coroutines-core-jvm-1.9.0.jar']]
    jars.append(args.coroutines_test or args.jars / 'kotlinx-coroutines-test-jvm-1.9.0.jar')
    cp = ':'.join(map(str, jars))
    raw = (src / 'tools/AppDataTools.kt').read_text()
    tool = '''package com.openminis.app.tools
import android.content.Context
import com.openminis.app.data.model.AgentToolDefinition
import com.openminis.app.data.model.AgentToolParam
import com.openminis.app.speech.ReadAloudController
import org.json.JSONObject
''' + raw[raw.index('object ReadAloudTool {'):]
    # Keep the pure geometry test tied to the actual Compose call site.
    viewer = (src / 'ui/sandbox/FilePreviewScreen.kt').read_text()
    assert 'val aspect = PdfPreviewMemory.placeholderAspectRatio(size?.width, size?.height)' in viewer
    assert '.aspectRatio(aspect)' in viewer
    sources = {
        'ReadAloudTool.kt': tool,
        'Context.kt': 'package android.content\nclass Context { val applicationContext: Context get() = this }\n',
        'TextToSpeechManager.kt': '''package com.openminis.app.speech
import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
// Engine seam only: counts submissions, does not implement tool execution or waits.
class TextToSpeechManager {
    companion object {
        var readyOnInit = true
        var initFailure = false
        var speakFailure = false
        var initCalls = 0
        var stopCalls = 0
        val spoken = mutableListOf<String>()
        var instance: TextToSpeechManager? = null
    }
    var isInitialized = false
    val isSpeaking = MutableStateFlow(false)
    fun init(context: Context) {
        initCalls++
        if (initFailure) error("engine init failure")
        instance = this
        isInitialized = readyOnInit
    }
    fun speak(text: String) {
        if (!isInitialized || text.isBlank()) return
        if (speakFailure) error("engine speak failure")
        spoken.add(text)
        isSpeaking.value = true
    }
    fun stop() { stopCalls++; isSpeaking.value = false }
}
''',
        'ReadAloudToolFlowTest.kt': KOTLIN_TEST,
    }
    with tempfile.TemporaryDirectory(prefix='read-aloud-test-', dir=app) as directory:
        temp = Path(directory)
        generated = []
        for name, body in sources.items():
            target = temp / name
            target.write_text(body)
            generated.append(target)
        production = [src / p for p in ['speech/ReadAloudController.kt',
            'data/model/AgentToolDefinition.kt', 'tools/ToolExecutionResult.kt',
            'ui/sandbox/PdfPreviewMemory.kt', 'ui/sandbox/ByteBudgetLruCache.kt']]
        output = temp / 'regressions.jar'
        subprocess.run([args.kotlinc, *map(str, production + generated),
            str(test / 'ui/sandbox/PdfPreviewMemoryTest.kt'), '-cp', cp,
            '-include-runtime', '-d', str(output)], check=True)
        subprocess.run(['java', '-cp', f'{output}:{cp}', 'org.junit.runner.JUnitCore',
            'com.openminis.app.tools.ReadAloudToolFlowTest',
            'com.openminis.app.ui.sandbox.PdfPreviewMemoryTest'], check=True)
    print('PASS: production PDF helper wired into Compose placeholder')


KOTLIN_TEST = r'''package com.openminis.app.tools

import android.content.Context
import com.openminis.app.speech.ReadAloudController
import com.openminis.app.speech.TextToSpeechManager as Engine
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReadAloudToolFlowTest {
    private val context = Context()
    private val speak = """{"tool_title":"Read","text":"  hello  "}"""
    private val stop = """{"action":"stop"}"""

    @Before fun reset() {
        // Reset the process singleton between cases; no production-only reset API.
        ReadAloudController::class.java.getDeclaredField("manager").apply {
            isAccessible = true
            set(null, null)
        }
        Engine.readyOnInit = true
        Engine.initFailure = false
        Engine.speakFailure = false
        Engine.initCalls = 0
        Engine.stopCalls = 0
        Engine.spoken.clear()
        Engine.instance = null
    }

    @After fun resetMain() { Dispatchers.resetMain() }

    @Test fun `hot engine submits each invocation exactly once`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        ReadAloudController.ensureInitialized(context)
        assertTrue(Engine.spoken.isEmpty())
        repeat(2) {
            val result = ReadAloudTool.execute(speak, context)
            assertTrue(result.success)
            assertEquals("Read", result.toolTitle)
            assertEquals("Reading aloud (5 chars).", result.output)
        }
        assertEquals(listOf("hello", "hello"), Engine.spoken)
        assertEquals(1, Engine.initCalls)
        assertEquals(0L, currentTime)
    }

    @Test fun `cold engine initializes without speaking then submits once`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        Engine.readyOnInit = false
        val result = async { ReadAloudTool.execute(speak, context) }
        runCurrent()
        assertEquals(1, Engine.initCalls)
        assertTrue(Engine.spoken.isEmpty())
        advanceTimeBy(125)
        Engine.instance!!.isInitialized = true
        advanceUntilIdle()
        assertTrue(result.await().success)
        assertEquals(listOf("hello"), Engine.spoken)
    }

    @Test fun `failed init returns timeout and never speaks later`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        Engine.readyOnInit = false
        val result = ReadAloudTool.execute(speak, context)
        assertFalse(result.success)
        assertTrue(result.output.contains("not ready after 2000ms"))
        assertEquals(2000L, currentTime)
        Engine.instance!!.isInitialized = true
        advanceUntilIdle()
        assertTrue(Engine.spoken.isEmpty())
    }

    @Test fun `cancellation during cold wait propagates without deferred speech`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        Engine.readyOnInit = false
        val result = async { ReadAloudTool.execute(speak, context) }
        runCurrent()
        result.cancelAndJoin()
        assertTrue(result.isCancelled)
        Engine.instance!!.isInitialized = true
        advanceUntilIdle()
        assertTrue(Engine.spoken.isEmpty())
    }

    @Test fun `cancellation before dispatch never initializes or speaks`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val result = async { ReadAloudTool.execute(speak, context) }
        result.cancelAndJoin()
        assertEquals(0, Engine.initCalls)
        assertTrue(Engine.spoken.isEmpty())
    }

    @Test fun `stop without manager does not initialize engine`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val result = ReadAloudTool.execute(stop, context)
        assertTrue(result.success)
        assertEquals("Stopped reading aloud.", result.output)
        assertEquals(0, Engine.initCalls)
        assertTrue(Engine.spoken.isEmpty())
    }

    @Test fun `stop during initialization prevents late speech and next request works`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        Engine.readyOnInit = false
        val pending = async { ReadAloudTool.execute(speak, context) }
        runCurrent()
        assertTrue(ReadAloudTool.execute(stop, context).success)
        assertEquals(1, Engine.stopCalls)
        Engine.instance!!.isInitialized = true
        advanceUntilIdle()
        assertEquals("Stopped reading aloud.", pending.await().output)
        assertTrue(Engine.spoken.isEmpty())
        assertTrue(ReadAloudTool.execute(speak, context).success)
        assertEquals(listOf("hello"), Engine.spoken)
    }

    @Test fun `hot stop stops current playback without more submissions`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        assertTrue(ReadAloudTool.execute(speak, context).success)
        assertTrue(ReadAloudTool.execute(stop, context).success)
        assertEquals(listOf("hello"), Engine.spoken)
        assertEquals(1, Engine.stopCalls)
        assertFalse(ReadAloudController.speakingState!!.value)
    }

    @Test fun `blank and malformed inputs never initialize`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        assertFalse(ReadAloudTool.execute("""{"text":"  "}""", context).success)
        assertFalse(ReadAloudTool.execute("{", context).success)
        assertEquals(0, Engine.initCalls)
    }

    @Test fun `engine exceptions keep existing error result contract`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        Engine.initFailure = true
        val failedInit = ReadAloudTool.execute(speak, context)
        assertFalse(failedInit.success)
        assertTrue(failedInit.output.contains("engine init failure"))
        Engine.initFailure = false
        Engine.speakFailure = true
        val failedSpeak = ReadAloudTool.execute(speak, context)
        assertFalse(failedSpeak.success)
        assertTrue(failedSpeak.output.contains("engine speak failure"))
        assertTrue(Engine.spoken.isEmpty())
    }

    @Test fun `UI speak preserves cold no-op and hot immediate behavior`() {
        Engine.readyOnInit = false
        ReadAloudController.speak(context, "ui")
        assertEquals(1, Engine.initCalls)
        assertTrue(Engine.spoken.isEmpty())
        Engine.instance!!.isInitialized = true
        ReadAloudController.speak(context, "ui")
        assertEquals(listOf("ui"), Engine.spoken)
    }
}
'''

if __name__ == '__main__':
    main()
