package com.openminis.app.artifacts

/**
 * [P0-artifacts] MIME 推断 —— 纯 JVM。
 *
 * 不引 Android 的 MimeTypeMap：那玩意在单测里拿不到，而且文件扩展名表
 * 本来就是我们自己说了算。未知类型给 application/octet-stream，UI 按
 * 二进制显示，不会试图当文本预览。
 */
object ArtifactMime {

    private val table = mapOf(
        "txt" to "text/plain", "md" to "text/markdown", "markdown" to "text/markdown",
        "json" to "application/json", "jsonl" to "application/x-ndjson",
        "csv" to "text/csv", "tsv" to "text/tab-separated-values",
        "xml" to "application/xml", "yaml" to "text/yaml", "yml" to "text/yaml",
        "html" to "text/html", "htm" to "text/html", "css" to "text/css",
        "js" to "text/javascript", "mjs" to "text/javascript", "ts" to "text/typescript",
        "kt" to "text/x-kotlin", "kts" to "text/x-kotlin", "java" to "text/x-java",
        "py" to "text/x-python", "sh" to "text/x-shellscript", "bash" to "text/x-shellscript",
        "c" to "text/x-c", "h" to "text/x-c", "cpp" to "text/x-c++", "rs" to "text/x-rust",
        "go" to "text/x-go", "sql" to "text/x-sql", "toml" to "text/x-toml",
        "ini" to "text/plain", "log" to "text/plain", "diff" to "text/x-diff",
        "png" to "image/png", "jpg" to "image/jpeg", "jpeg" to "image/jpeg",
        "gif" to "image/gif", "webp" to "image/webp", "svg" to "image/svg+xml",
        "bmp" to "image/bmp", "ico" to "image/x-icon",
        "pdf" to "application/pdf", "zip" to "application/zip",
        "gz" to "application/gzip", "tar" to "application/x-tar",
        "7z" to "application/x-7z-compressed", "rar" to "application/vnd.rar",
        "apk" to "application/vnd.android.package-archive",
        "mp3" to "audio/mpeg", "wav" to "audio/wav", "m4a" to "audio/mp4",
        "mp4" to "video/mp4", "mov" to "video/quicktime", "webm" to "video/webm",
        "doc" to "application/msword",
        "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "xls" to "application/vnd.ms-excel",
        "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "ppt" to "application/vnd.ms-powerpoint",
        "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "ttf" to "font/ttf", "otf" to "font/otf", "woff" to "font/woff", "woff2" to "font/woff2",
    )

    fun fromName(name: String): String {
        val dot = name.lastIndexOf('.')
        if (dot < 0 || dot == name.length - 1) return "application/octet-stream"
        val ext = name.substring(dot + 1).lowercase()
        return table[ext] ?: "application/octet-stream"
    }

    fun isTextual(mime: String?): Boolean {
        val m = mime ?: return false
        if (m.startsWith("text/")) return true
        return m in setOf(
            "application/json", "application/xml", "application/x-ndjson",
            "image/svg+xml",
        )
    }
}

/**
 * [P0-artifacts] 展示名与路径的小工具，纯逻辑可测。
 */
object ArtifactNames {
    /** `a/b/c.md` → `c.md`，不依赖 java.io.File 的 platform 行为。 */
    fun displayName(relPath: String): String {
        val idx = relPath.lastIndexOf('/')
        return if (idx < 0) relPath else relPath.substring(idx + 1)
    }

    /** 展示名截断：超长文件名在列表里会毁掉整行布局，先截成 60 字符。 */
    fun clipDisplayName(name: String, maxChars: Int = 60): String {
        if (name.length <= maxChars) return name
        val keep = (maxChars - 1).coerceAtLeast(1)
        return name.substring(0, keep) + "…"
    }
}
