package com.openminis.app.workflow

/**
 * [P3-workflow] 模板定义的序列化 —— 纯逻辑，不依赖 org.json。
 *
 * 为什么不用 kotlinx.serialization：模板定义里嵌着验收规则列表，序列化器
 * 要为每个 data class 加注解并保持向后兼容；而这里只需要"存下去、读回来、
 * 老字段缺了就取默认值"三件事。手写一个格式明确的行式编解码更可控，也能
 * 在迁移/老数据上精确地说"这个字段不认识，忽略它"。
 *
 * 格式（UTF-8，字段用 tab 分隔，行用 \n）：
 *
 *     v1
 *     params<TAB>topic<TAB>depth
 *     step<TAB>id<TAB>title<TAB>agent<TAB>capabilities<TAB>manual(0/1)<TAB>required(0/1)
 *     query<TAB>...</query 允许换行，用长度前缀>
 *     check<TAB>checkId<TAB>kind<TAB>required(0/1)<TAB>relPath<TAB>spec
 *     endstep
 *     end
 *
 * 长度前缀而不是转义：任务模板里会有换行和 tab，转义容易写错且难以人工核对；
 * 长度前缀只要 `take(n)` 就不会歧义。
 */
object WorkflowCodec {

    const val MAGIC = "workflow-def-v1"

    fun encode(definition: WorkflowModel.Definition): String {
        val sb = StringBuilder()
        sb.append(MAGIC).append('\n')
        if (definition.params.isNotEmpty()) {
            sb.append("params")
            for (p in definition.params) sb.append('\t').append(p.replace('\t', ' ').replace('\n', ' '))
            sb.append('\n')
        }
        for (step in definition.steps) {
            sb.append("step\t")
                .append(step.id.replace('\t', ' ').replace('\n', ' ')).append('\t')
                .append(step.title.replace('\t', ' ').replace('\n', ' ')).append('\t')
                .append((step.agent ?: "").replace('\t', ' ')).append('\t')
                .append((step.capabilities ?: "").replace('\t', ' ')).append('\t')
                .append(if (step.manual) "1" else "0").append('\t')
                .append(if (step.required) "1" else "0").append('\n')
            // 长度前缀的 query：`query<TAB><len><TAB><bytes>`
            val q = step.queryTemplate
            sb.append("query\t").append(q.length).append('\t').append(q).append('\n')
            for (check in step.checks) {
                sb.append("check\t")
                    .append(check.checkId.replace('\t', ' ').replace('\n', ' ')).append('\t')
                    .append(check.kind.wire).append('\t')
                    .append(if (check.required) "1" else "0").append('\t')
                    .append((check.relPath ?: "").replace('\t', ' ')).append('\t')
                    // spec 允许含空格（json_assert 是 k=v k=v 形式），但压掉制表符
                    .append(check.spec.replace('\t', ' ').replace('\n', ' ')).append('\n')
            }
            sb.append("endstep\n")
        }
        sb.append("end\n")
        return sb.toString()
    }

    /** 解码。任何结构性损坏返回 null（调用方判"模板不可用"），不猜半成品。 */
    fun decode(text: String): WorkflowModel.Definition? {
        val lines = text.split('\n')
        if (lines.firstOrNull() != MAGIC) return null
        var params = emptyList<String>()
        val steps = ArrayList<WorkflowModel.Step>()
        var i = 1

        var curId: String? = null
        var curTitle = ""
        var curAgent: String? = null
        var curCaps: String? = null
        var curManual = false
        var curRequired = true
        var curQuery: String? = null
        val curChecks = ArrayList<AcceptanceEngine.Check>()

        fun flushStep(): Boolean {
            val id = curId ?: return false
            val query = curQuery ?: return false
            steps += WorkflowModel.Step(
                id = id,
                title = curTitle,
                queryTemplate = query,
                agent = curAgent?.takeIf { it.isNotEmpty() },
                capabilities = curCaps?.takeIf { it.isNotEmpty() },
                manual = curManual,
                checks = curChecks.toList(),
                required = curRequired,
            )
            curId = null
            curTitle = ""
            curAgent = null
            curCaps = null
            curManual = false
            curRequired = true
            curQuery = null
            curChecks.clear()
            return true
        }

        while (i < lines.size) {
            val line = lines[i]
            val cols = line.split('\t')
            when (cols[0]) {
                "params" -> params = cols.drop(1).filter { it.isNotEmpty() }
                "step" -> {
                    if (curId != null && !flushStep()) return null
                    if (cols.size < 7) return null
                    curId = cols[1]
                    curTitle = cols[2]
                    curAgent = cols[3]
                    curCaps = cols[4]
                    curManual = cols[5] == "1"
                    curRequired = cols[6] == "1"
                }
                "query" -> {
                    if (cols.size < 3) return null
                    // query 里可能有换行：按长度前缀把剩余文本切出来。
                    val len = cols[1].toIntOrNull() ?: return null
                    val rest = line.substring(cols[0].length + 1 + cols[1].length + 1)
                    val joined = buildString {
                        append(rest)
                        append('\n')
                        var k = i + 1
                        while (length < len && k < lines.size) {
                            append(lines[k])
                            append('\n')
                            k += 1
                        }
                        // 上面每行都补了 \n，最后一行如果是文件内最后一行会被多补一个，
                        // 由 take(len) 裁掉。
                    }
                    if (joined.length < len) return null
                    curQuery = joined.substring(0, len)
                    // 跳到 query 实际占用的行数。
                    var consumed = rest.length + 1
                    var k = i
                    while (consumed < len + 1 && k + 1 < lines.size) {
                        consumed += lines[k + 1].length + 1
                        k += 1
                    }
                    i = k
                }
                "check" -> {
                    if (cols.size < 6) return null
                    curChecks += AcceptanceEngine.Check(
                        checkId = cols[1],
                        kind = AcceptanceEngine.Kind.fromWire(cols[2]),
                        required = cols[3] == "1",
                        relPath = cols[4].takeIf { it.isNotEmpty() },
                        spec = cols[5],
                    )
                }
                "endstep" -> if (!flushStep()) return null
                "end" -> {
                    if (curId != null) return null
                    return WorkflowModel.Definition(steps.toList(), params)
                }
                "" -> Unit
                else -> return null // 未知指令 = 格式不认识，不猜
            }
            i += 1
        }
        // 走到这里 = 没见过终止标记。**缺 `end` 就是结构不完整**，即使内容
        // 看起来是全的也不收 —— 截断的文件（磁盘满、写一半被杀）正好长这样，
        // 猜着用会得到一份"看起来正常、少了一步"的模板。
        return null
    }
}