package com.openminis.app.notification

import com.openminis.app.notification.NotificationCuePolicy.CueMode
import com.openminis.app.notification.NotificationCuePolicy.RINGER_NORMAL
import com.openminis.app.notification.NotificationCuePolicy.RINGER_SILENT
import com.openminis.app.notification.NotificationCuePolicy.RINGER_VIBRATE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-notif-cue-silence] 回归用例，钉死「关掉铃声之后还有声音 / 静音了还振」这组 bug。
 *
 * 每条断言都对应一个具体的用户可见行为，不是为覆盖率凑数：
 * - #1 是核心声明：静音渠道 + 静音档 = 一声不出。
 * - #3 是「关了还有」的直接回归 —— 手机静音了就不许再振。
 * - #6 守住提示音的默认响度别再回到 1.0f（用户原话：「特别大」）。
 */
class NotificationCuePolicyTest {

    private fun decide(
        mode: CueMode = CueMode.SOUND_AND_VIBRATE,
        foreground: Boolean = true,
        notificationsEnabled: Boolean = true,
        ringerMode: Int = RINGER_NORMAL,
    ) = NotificationCuePolicy.decide(mode, foreground, notificationsEnabled, ringerMode)

    // ── #1 静音渠道不再等于静默：档位说了算 ────────────────────────────────

    @Test
    fun `mute mode is silent regardless of how loud the channel used to be`() {
        val d = decide(mode = CueMode.MUTE)
        assertFalse("MUTE 档不许出声", d.playSound)
        assertFalse("MUTE 档不许振动", d.vibrate)
    }

    @Test
    fun `mute mode still posts the tray entry when backgrounded`() {
        val d = decide(mode = CueMode.MUTE, foreground = false, notificationsEnabled = true)
        assertTrue("静默的只是提示音，抽屉条目由任务通知开关管", d.postTrayNotification)
    }

    // ── #2 振动档：要振不要声 ───────────────────────────────────────────────

    @Test
    fun `vibrate only mode buzzes without sounding`() {
        val d = decide(mode = CueMode.VIBRATE_ONLY)
        assertFalse(d.playSound)
        assertTrue(d.vibrate)
    }

    // ── #3 「关了之后还有」的根因回归：整机静音必须把振动一起停掉 ───────────

    @Test
    fun `silent ringer stops the direct vibrator too`() {
        for (mode in CueMode.entries) {
            val d = decide(mode = mode, ringerMode = RINGER_SILENT)
            assertFalse("档位 $mode 在整机静音下仍试图振动", d.vibrate)
            assertFalse("档位 $mode 在整机静音下仍试图出声", d.playSound)
        }
    }

    // ── #4 振动模式（铃不响但要振）时，不许补一声系统音 ──────────────────────

    @Test
    fun `ringer vibrate keeps buzz but never adds sound`() {
        val d = decide(ringerMode = RINGER_VIBRATE)
        assertTrue(d.vibrate)
        assertFalse("手机自己选了只振不响，app 不许擅自出声", d.playSound)
    }

    // ── #5 抽屉条目只归「任务通知」开关管 ───────────────────────────────────

    @Test
    fun `tray entry needs both background and the task-notifications switch`() {
        assertFalse("前台不该发抽屉条目", decide(foreground = true).postTrayNotification)
        assertFalse(
            "总开关关掉就没有抽屉条目",
            decide(foreground = false, notificationsEnabled = false).postTrayNotification,
        )
        assertTrue(decide(foreground = false, notificationsEnabled = true).postTrayNotification)
    }

    @Test
    fun `disabling the tray switch does not silence the completion cue`() {
        // 提示音是独立的一套设置，和修复前行为一致：关了抽屉通知，前台完成仍该有提示。
        val d = decide(foreground = true, notificationsEnabled = false)
        assertTrue("任务通知开关不该静音前台提示音", d.playSound)
    }

    // ── #6 响度：默认增益必须明显低于满幅 ───────────────────────────────────

    @Test
    fun `default sound gain is attenuated and never full scale`() {
        val gain = NotificationCuePolicy.soundGain(CueMode.SOUND_AND_VIBRATE)
        assertTrue("增益必须落在 (0,1) 开区间，不能再是 1.0f", gain > 0f && gain < 1f)
        assertEquals(NotificationCuePolicy.SOUND_GAIN, gain, 0.0f)
        assertEquals("缺省档不能把声音静掉，否则等于偷偷改用户习惯", 0.35f, gain, 0.0f)
    }

    @Test
    fun `non sounding modes report zero gain so SoundPool plays nothing`() {
        assertEquals(0f, NotificationCuePolicy.soundGain(CueMode.VIBRATE_ONLY), 0.0f)
        assertEquals(0f, NotificationCuePolicy.soundGain(CueMode.MUTE), 0.0f)
    }

    // ── #7 档位持久化：未知值必须兜底而不是崩 ───────────────────────────────

    @Test
    fun `stored mode parsing falls back instead of throwing`() {
        assertEquals(DEFAULT_EXPECTED, NotificationCuePolicy.parseStored(null))
        assertEquals(DEFAULT_EXPECTED, NotificationCuePolicy.parseStored(""))
        assertEquals(DEFAULT_EXPECTED, NotificationCuePolicy.parseStored("SOME_FUTURE_MODE"))
        assertEquals(CueMode.MUTE, NotificationCuePolicy.parseStored("MUTE"))
        assertEquals(CueMode.VIBRATE_ONLY, NotificationCuePolicy.parseStored("VIBRATE_ONLY"))
    }

    private companion object {
        /** 缺省档的单点引用，改默认值时这里会立刻红，逼人重新想一遍升级行为。 */
        val DEFAULT_EXPECTED = CueMode.SOUND_AND_VIBRATE
    }
}
