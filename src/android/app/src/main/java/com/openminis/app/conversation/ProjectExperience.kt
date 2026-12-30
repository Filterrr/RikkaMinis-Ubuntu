package com.openminis.app.conversation

import java.text.Normalizer
import java.util.Locale

/** Conditions are explicit, not inferred from device state or the previous run.
 * A match is an observation to review, never a command or a capability grant.
 */
internal object ProjectExperience {
    enum class Task { APK_BUILD, PYTHON_RUN, WEB_READ }
    enum class Environment { ARM64_LOCAL, X86_64_LOCAL, LINUX, JAVASCRIPT_PAGE }
    enum class Failure { HOST_EXEC_FORMAT, SDK_RESOURCE_TABLE, MISSING_MODULE, STATIC_HTML_EMPTY }
    data class Conditions(val task: Task, val environment: Environment, val failure: Failure) {
        fun describe(): String = when (failure) {
            Failure.HOST_EXEC_FORMAT -> "local APK build / ${if (environment == Environment.ARM64_LOCAL) "ARM64" else "x86_64"} host / executable-format failure"
            Failure.SDK_RESOURCE_TABLE -> "local APK build / ${if (environment == Environment.ARM64_LOCAL) "ARM64" else "x86_64"} host / unsupported SDK resource table"
            Failure.MISSING_MODULE -> "Python on Linux / explicitly missing module"
            Failure.STATIC_HTML_EMPTY -> "JavaScript-rendered page / static HTML lacks content"
        }
    }

    private fun key(value: String) = Normalizer.normalize(value, Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT).trim().trimEnd('。', '.', '！', '!')
    private val unsafe = Regex("[\\r\\n`~<>\"“”‘’]|示例|例如|假设|如果|也许|可能|不要|不准|禁止|并非|不是|没有|未发生|已经解决|已解决|已经修复|没报错|无报错|\\b(?:not|without|example|suppose|resolved|fixed)\\b")
    private val mixed = Regex("远程|云端|服务器|github|actions|容器|docker|模拟器|emulator|remote|cloud|server")
    // Natural language must describe ONE complete task. Never borrow a host,
    // success/failure or exception from another clause or task family.
    private val boundary = Regex("""[。;!?]|\.(?=\s|$)""")
    private val success = Regex("""成功|完成|通过|已解决|已修复|\b(?:success(?:ful(?:ly)?)?|succeeded|passed|resolved|fixed)\b""")
    private val clauseJoin = Regex("""[,、]|然后|另外|同时|但是|而且|\b(?:then|another|however|but)\b""")
    private val apkFamily = Regex("(?<![a-z0-9_])apk(?![a-z0-9_])")
    private val pythonFamily = Regex("(?<![a-z0-9_])python(?:[0-9.]+)?(?![a-z0-9_])")
    private val webFamily = Regex("""网页|页面|\bpage\b|web_fetch|http_request""")
    private val arm = Regex("(?<![a-z0-9_])(?:arm64(?:-v8a)?|aarch64)(?![a-z0-9_])")
    private val x86 = Regex("(?<![a-z0-9_])(?:x86_64|amd64)(?![a-z0-9_])")
    private val apk = Regex("(?:构建|编译|打包)\\s*apk|apk\\s*(?:构建|编译|打包)|build\\s+apk")
    private val execFormat = Regex("exec format error|cannot execute binary file|可执行文件格式错误|无法执行.{0,5}(?:x86_64|amd64)|不能执行.{0,5}(?:x86_64|amd64)")
    private val resource = Regex("illegal map type|resource table.{0,12}(?:unsupported|invalid)|不支持.{0,8}资源表|资源表.{0,8}不支持")
    private val module = Regex("modulenotfounderror|no module named|缺少(?:了)?模块|找不到.{1,24}模块")
    private val dynamic = Regex("javascript|js渲染|动态渲染")
    private val empty = Regex("静态(?:html|网页).{0,10}(?:无正文|无内容|为空)|(?:web_fetch|http_request).{0,10}(?:无正文|无内容|空白)|static html.{0,12}(?:empty|no content)")

    /** Short, inspectable /learn topic vocabulary; no free-form environment is discarded. */
    private val topics: Map<String, Conditions> = mapOf(
        "apk arm64 host-arch" to Conditions(Task.APK_BUILD, Environment.ARM64_LOCAL, Failure.HOST_EXEC_FORMAT),
        "apk x86_64 host-arch" to Conditions(Task.APK_BUILD, Environment.X86_64_LOCAL, Failure.HOST_EXEC_FORMAT),
        "apk arm64 sdk-resource" to Conditions(Task.APK_BUILD, Environment.ARM64_LOCAL, Failure.SDK_RESOURCE_TABLE),
        "apk x86_64 sdk-resource" to Conditions(Task.APK_BUILD, Environment.X86_64_LOCAL, Failure.SDK_RESOURCE_TABLE),
        "python linux module-missing" to Conditions(Task.PYTHON_RUN, Environment.LINUX, Failure.MISSING_MODULE),
        "web js static-empty" to Conditions(Task.WEB_READ, Environment.JAVASCRIPT_PAGE, Failure.STATIC_HTML_EMPTY),
    )

    fun conditions(text: String): Conditions? {
        val value = key(text)
        topics[value]?.let { return it }
        if (value.length !in 6..160 || unsafe.containsMatchIn(value) || boundary.containsMatchIn(value) ||
            success.containsMatchIn(value) || mixed.containsMatchIn(value)) return null
        val families = listOf(apkFamily, pythonFamily, webFamily).count { it.containsMatchIn(value) }
        if (families != 1) return null
        if (apk.containsMatchIn(value)) {
            // A target ABI is not the host CPU. A second clause/failure is not its proof.
            if (clauseJoin.containsMatchIn(value) || module.containsMatchIn(value) ||
                !Regex("本机|本地|local").containsMatchIn(value)) return null
            if (Regex("目标|target|abi").containsMatchIn(value)) return null
            val armHost = arm.containsMatchIn(value)
            val x86Host = x86.containsMatchIn(value)
            if (armHost == x86Host) return null
            val environment = if (armHost) Environment.ARM64_LOCAL else Environment.X86_64_LOCAL
            val hostError = execFormat.containsMatchIn(value)
            val tableError = resource.containsMatchIn(value)
            if (hostError == tableError) return null
            return Conditions(Task.APK_BUILD, environment,
                if (hostError) Failure.HOST_EXEC_FORMAT else Failure.SDK_RESOURCE_TABLE)
        }
        if (pythonFamily.containsMatchIn(value) && "linux" in value && module.containsMatchIn(value) &&
            !clauseJoin.containsMatchIn(value) && !execFormat.containsMatchIn(value) && !resource.containsMatchIn(value) &&
            !Regex("windows|macos|android|termux|权限|permission|syntaxerror").containsMatchIn(value)) {
            return topics.getValue("python linux module-missing")
        }
        if (Regex("网页|页面|page|web_fetch|http_request").containsMatchIn(value) &&
            dynamic.containsMatchIn(value) && empty.containsMatchIn(value) &&
            !Regex("登录|鉴权|验证码|403|401|oauth|login|cookie|反爬|captcha").containsMatchIn(value)) {
            return topics.getValue("web js static-empty")
        }
        return null
    }

    fun describe(text: String): String? = conditions(text)?.describe()
}
