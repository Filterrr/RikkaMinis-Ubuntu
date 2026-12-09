package com.openminis.app.artifacts

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import com.openminis.app.data.db.ArtifactEntity
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * [P1-artifacts-fix] 把一次会话/项目的成果打成 zip，交给系统分享。
 *
 * 为什么单独一个文件而不是塞进 ArtifactsViewModel：导出要做的事（选文件、
 * 逐条拷贝、建 zip、拿 FileProvider uri）全是 IO，和 UI 状态无关。放这儿
 * 之后可以被"成果页导出"和"项目页导出"共用。
 *
 * 三条诚实性规则：
 *  1. **只打包内容真的在库里的**（blob 可取）。EXPIRED 的版本导出去就是
 *     一个坏文件，不如在清单里写清楚它没被包含。
 *  2. **不跟随符号链接**：走 [ArtifactPathPolicy.resolveWithin]，和回滚/编辑
 *     同一条路径策略。
 *  3. **重名不覆盖**：同一个 relPath 在不同项目下会有两条，zip 里加前缀。
 */
object ArtifactExporter {

    data class Summary(
        val files: Int,
        val bytes: Long,
        /** 因为内容不可用而没被包含的条目数 —— 必须让用户知道。 */
        val skipped: Int,
        val uri: Uri,
    )

    /**
     * 打包 [artifacts] 指向的文件。
     *
     * [roots] 是"相对路径 → 根目录"的解析器（会话根 / 项目根）。成果表里
     * 只存 relPath，真实位置要看它属于哪棵树。
     */
    fun exportToZip(
        context: Context,
        artifacts: List<ArtifactEntity>,
        resolveRoot: (ArtifactEntity) -> File?,
        nameHint: String = "artifacts",
    ): Summary {
        val sharedDir = File(context.cacheDir, "shared").apply { mkdirs() }
        val safeName = nameHint
            .replace(Regex("[^A-Za-z0-9_\\-]+"), "_")
            .take(48)
            .ifEmpty { "artifacts" }
        val zipFile = File(sharedDir, "$safeName-${UUID.randomUUID().toString().take(8)}.zip")
        if (zipFile.exists()) zipFile.delete()

        var files = 0
        var bytes = 0L
        var skipped = 0
        // zip 内路径去重：同名不同根时加后缀，绝不静默覆盖。
        val used = HashSet<String>()
        val manifest = StringBuilder()

        ZipOutputStream(FileOutputStream(zipFile).buffered()).use { zos ->
            for (artifact in artifacts) {
                val root = resolveRoot(artifact)
                if (root == null) {
                    skipped += 1
                    manifest.appendLine("MISSING ROOT\t${artifact.relPath}")
                    continue
                }
                val file = ArtifactPathPolicy.resolveWithin(root, artifact.relPath)
                    ?.takeIf { it.isFile }
                if (file == null) {
                    // 库里登记过但磁盘上没有：如实写进清单，不假装打包了。
                    skipped += 1
                    manifest.appendLine("NOT ON DISK\t${artifact.relPath}")
                    continue
                }
                val entryName = uniqueEntryName(artifact.relPath, used)
                zos.putNextEntry(ZipEntry(entryName))
                file.inputStream().use { it.copyTo(zos, 64 * 1024) }
                zos.closeEntry()
                files += 1
                bytes += file.length()
            }
            // 清单永远写：用户要能看出"包里为什么少了一个文件"。
            if (manifest.isNotEmpty()) {
                zos.putNextEntry(ZipEntry("_skipped.txt"))
                zos.write(manifest.toString().toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }

        val authority = "${context.packageName}.fileprovider"
        val uri = FileProvider.getUriForFile(context, authority, zipFile)
        return Summary(files = files, bytes = bytes, skipped = skipped, uri = uri)
    }

    private fun uniqueEntryName(relPath: String, used: MutableSet<String>): String {
        val base = relPath.trimStart('/')
        if (used.add(base)) return base
        var i = 2
        while (true) {
            val candidate = "$i/$base"
            if (used.add(candidate)) return candidate
            i += 1
        }
    }
}
