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
    /** Short, inspectable /learn topic vocabulary; no free-form environment is discarded. */
    private val topics: Map<String, Conditions> = mapOf(
        "apk arm64 host-arch" to Conditions(Task.APK_BUILD, Environment.ARM64_LOCAL, Failure.HOST_EXEC_FORMAT),
        "apk x86_64 host-arch" to Conditions(Task.APK_BUILD, Environment.X86_64_LOCAL, Failure.HOST_EXEC_FORMAT),
        "apk arm64 sdk-resource" to Conditions(Task.APK_BUILD, Environment.ARM64_LOCAL, Failure.SDK_RESOURCE_TABLE),
        "apk x86_64 sdk-resource" to Conditions(Task.APK_BUILD, Environment.X86_64_LOCAL, Failure.SDK_RESOURCE_TABLE),
        "python linux module-missing" to Conditions(Task.PYTHON_RUN, Environment.LINUX, Failure.MISSING_MODULE),
        "web js static-empty" to Conditions(Task.WEB_READ, Environment.JAVASCRIPT_PAGE, Failure.STATIC_HTML_EMPTY),
    )

    // The longest base topic leaves five UTF-16 units for a space and t1..t999.
    // Never strip an arbitrary suffix: it might be a second environment or a negation.
    data class Observation(val conditions: Conditions, val taskId: String? = null)
    private val tagged = Regex("(.+) (t[1-9][0-9]{0,2})")
    private val spaces = Regex(" +")
    fun topicKey(text: String) = spaces.replace(key(text), " ")

    // Full clauses, not a bag of positive keywords plus a growing blacklist. Only
    // these particular words may intervene between the host, task and failure.
    private const val ARCH = "(?:arm64(?:-v8a)?|aarch64|x86_64|amd64)"
    private const val LOCAL = "(?:本机|本地|local)"
    private const val BUILD = "(?:(?:构建|编译|打包) *apk|apk *(?:构建|编译|打包)|build apk)"
    private const val REPORT = " *(?:报错|报|失败|出现|reports?|failed)? *:? *"
    private val apk = Regex("(?:($ARCH) *$LOCAL|$LOCAL *($ARCH)) *$BUILD$REPORT" +
        "(?:(exec format error|cannot execute binary file|可执行文件格式错误)|" +
        "illegal map type|resource table (?:is )?(?:unsupported|invalid)|不支持(?:的)?资源表|资源表不支持)")
    private val python = Regex("(?:$LOCAL *)?(?:linux +(?:运行 *)?python|python +(?:on )?linux)" +
        "$REPORT(?:modulenotfounderror|no module named|缺少了?模块|找不到模块)")
    private const val JS = "(?:javascript *(?:动态)?(?:渲染)?|js *渲染|动态渲染)"
    private const val PAGE = "(?:页面|网页|page)"
    private val web = Regex("(?:$PAGE *$JS|$JS *(?:的 *)?$PAGE|$JS(?= *[, ]? *(?:web_fetch|http_request))) *,? *" +
        "(?:静态 *(?:html|网页) *(?:无正文|无内容|为空)|(?:web_fetch|http_request) *(?:无正文|无内容|空白)|static html (?:empty|no content))")

    fun observation(text: String): Observation? {
        if (text.length !in 6..160 || '\n' in text || '\r' in text) return null
        val value = topicKey(text)
        topics[value]?.let { return Observation(it) }
        tagged.matchEntire(value)?.destructured?.let { (base, id) ->
            return topics[base]?.let { Observation(it, id) }
        }
        apk.matchEntire(value)?.destructured?.let { (first, second, hostError) ->
            val host = first.ifEmpty { second }
            val environment = if (host == "x86_64" || host == "amd64") Environment.X86_64_LOCAL else Environment.ARM64_LOCAL
            return Observation(Conditions(Task.APK_BUILD, environment,
                if (hostError.isNotEmpty()) Failure.HOST_EXEC_FORMAT else Failure.SDK_RESOURCE_TABLE))
        }
        if (python.matches(value)) return Observation(topics.getValue("python linux module-missing"))
        if (web.matches(value)) return Observation(topics.getValue("web js static-empty"))
        return null
    }

    // Unparsed same-family observations are vetoes only. In particular a novel
    // spelling of a failure must not silently disappear behind a positive cluster.
    private val familyMarkers = mapOf(
        Task.APK_BUILD to Regex("apk|host-arch|sdk-resource|exec format|可执行文件格式|资源表|illegal map type|resource table"),
        Task.PYTHON_RUN to Regex("python|module-missing|modulenotfound|no module|模块"),
        Task.WEB_READ to Regex("网页|页面|web|page|javascript|静态|static html|static-empty|http_request"),
    )
    fun couldOverlap(topic: String, conditions: Conditions) = familyMarkers.getValue(conditions.task).containsMatchIn(key(topic))

    fun conditions(text: String): Conditions? = observation(text)?.conditions
    fun describe(text: String): String? = conditions(text)?.describe()
}
