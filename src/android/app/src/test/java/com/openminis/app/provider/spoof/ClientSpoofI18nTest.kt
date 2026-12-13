package com.openminis.app.provider.spoof

import com.openminis.app.ProductionSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * [T-client-spoof] 多语言完整性守卫。
 *
 * 这个功能有 28 条文案，分布在 23 个语言文件里。漏一个语言不会编译失败，
 * 也不会跑挂 —— Android 会静默回退到英文。所以"看起来没事"是最危险的：
 * 用户切成德语，界面里突然冒出一段英文，没人会去开 issue。
 *
 * 这里断言三件事：
 * 1. **每个语言都有全部 28 个 key**（不是"至少一个"）。
 * 2. **没有一个是直接抄英文的**（除了本来就该一样的，比如 "User-Agent"）。
 * 3. **带占位符的 key 在每种语言里都保留 `%1$s`**。
 *
 * 用源码路径读，和 i18n_check.py 一个套路：Gradle 跑单测时工作目录是模块根，
 * 往上找 `src/main/res`。
 */
class ClientSpoofI18nTest {

    /** 这个功能新增的全部 key。加新 key 时必须同步加到这里。 */
    private val expectedKeys = listOf(
        "client_spoof_about_body",
        "client_spoof_anthropic_footer",
        "client_spoof_both_footer",
        "client_spoof_custom_footer",
        "client_spoof_custom_name",
        "client_spoof_custom_subtitle",
        "client_spoof_custom_ua_empty",
        "client_spoof_custom_ua_label",
        "client_spoof_custom_ua_save",
        "client_spoof_custom_ua_save_hint",
        "client_spoof_enable",
        "client_spoof_off_hint",
        "client_spoof_off_row_subtitle",
        "client_spoof_off_row_title",
        "client_spoof_openai_footer",
        "client_spoof_section_about",
        "client_spoof_section_anthropic",
        "client_spoof_section_both",
        "client_spoof_section_custom",
        "client_spoof_section_openai",
        "client_spoof_section_toggle",
        "client_spoof_state_off",
        "client_spoof_state_on",
        "client_spoof_title",
        "client_spoof_toggle_footer",
        "client_spoof_unverified_hint",
        "settings_client_spoof_subtitle",
        "settings_client_spoof_title",
    )

    /** res 目录，找不到就跳过（例如被裁剪的测试环境）。 */
    private fun resDir(): File? {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            for (candidate in listOf(
                File(dir, "src/main/res"),
                File(dir, "src/android/app/src/main/res"),
                File(dir, "app/src/main/res"),
            )) {
                if (candidate.isDirectory) return candidate
            }
            dir = dir.parentFile
        }
        return null
    }

    private fun localeDirs(res: File): List<File> =
        res.listFiles()
            ?.filter { it.isDirectory && it.name.startsWith("values") }
            ?.filter { File(it, "strings.xml").exists() }
            ?.sortedBy { it.name }
            ?: emptyList()

    private fun stringsOf(file: File): Map<String, String> {
        val text = file.readText()
        val out = LinkedHashMap<String, String>()
        val re = Regex("""<string name="([a-z0-9_]+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
        for (m in re.findAll(text)) {
            out[m.groupValues[1]] = m.groupValues[2]
        }
        return out
    }

    @Test
    fun `every locale carries every client-spoof key`() {
        val res = resDir() ?: return
        val locales = localeDirs(res)
        assertTrue("no locale dirs found under $res", locales.isNotEmpty())

        val missing = mutableListOf<String>()
        for (locale in locales) {
            val keys = stringsOf(File(locale, "strings.xml")).keys
            for (k in expectedKeys) {
                if (k !in keys) missing.add("${locale.name}: $k")
            }
        }
        assertEquals(
            "these locale files are missing client-spoof strings (a missing " +
                "translation silently falls back to English at runtime, which " +
                "nobody notices until a user reports it): " +
                missing.joinToString(", "),
            emptyList<String>(),
            missing,
        )
    }

    @Test
    fun `non-english locales are actually translated`() {
        val res = resDir() ?: return
        val english = stringsOf(File(File(res, "values"), "strings.xml"))

        // 本来就该逐字一样的条目：纯技术名词，翻译了反而不对。
        val identicalOk = setOf("client_spoof_custom_ua_label")

        val offenders = mutableListOf<String>()
        for (locale in localeDirs(res)) {
            if (locale.name == "values") continue
            val strings = stringsOf(File(locale, "strings.xml"))
            for (k in expectedKeys) {
                if (k in identicalOk) continue
                val en = english[k] ?: continue
                val loc = strings[k] ?: continue
                // 只比短条目。长段落的英文原样复制也放过 —— 那通常是有意的
                // 技术说明（比如 API 路径），强求翻译反而会错。
                if (en.length <= 40 && en == loc) {
                    offenders.add("${locale.name}: $k = \"$loc\"")
                }
            }
        }
        assertEquals(
            "these strings were copied verbatim from English instead of being " +
                "translated — a locale file that repeats English is worse than " +
                "no file, because it hides that nothing was localised: " +
                offenders.joinToString(" | "),
            emptyList<String>(),
            offenders,
        )
    }

    @Test
    fun `state_on keeps the positional placeholder in every locale`() {
        val res = resDir() ?: return
        val offenders = mutableListOf<String>()
        for (locale in localeDirs(res)) {
            val strings = stringsOf(File(locale, "strings.xml"))
            val value = strings["client_spoof_state_on"] ?: continue
            val placeholders = Regex("""%\d+\$[sd]""").findAll(value).map { it.value }.toList()
            if (placeholders != listOf("%1\$s")) {
                offenders.add("${locale.name}: $placeholders in \"$value\"")
            }
        }
        assertEquals(
            "client_spoof_state_on must keep exactly one %1\$s placeholder in " +
                "every locale — Android's positional formatters throw at " +
                "runtime if the index is missing or renumbered: " +
                offenders.joinToString(" | "),
            emptyList<String>(),
            offenders,
        )
    }

    @Test
    fun `screen uses no hardcoded user-facing text`() {
        // 设置页里凡是用户能看见的字都该走 stringResource。写死的英文
        // 字符串在别的语言下就是一块疤。
        val screen = ProductionSources.read("ui/settings/ClientSpoofScreen.kt")
        assertNotNull("ClientSpoofScreen.kt not found", screen)

        // Text("...") 和 title = "..." 这类直接给字面量的写法。
        val hardcoded = Regex("""Text\(\s*"|title\s*=\s*"[A-Za-z]""")
            .findAll(screen!!)
            .count()
        assertEquals(
            "ClientSpoofScreen has $hardcoded hardcoded user-facing string(s); " +
                "route them through stringResource so every locale gets them",
            0,
            hardcoded,
        )
    }
}
