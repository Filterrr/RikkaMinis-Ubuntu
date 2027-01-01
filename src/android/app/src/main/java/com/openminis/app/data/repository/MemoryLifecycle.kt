package com.openminis.app.data.repository

import com.openminis.app.tools.FileTransactions
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.util.Collections
import java.util.UUID

/** App-local lifecycle state. Markdown is evidence, never an approval language. */
internal class MemoryLifecycle(private val directory: File) {
    private val scope = FileTransactions.sha256(directory.canonicalPath.toByteArray())
    private val sidecar = File(directory, SIDECAR)
    private val owner = Any()
    // Identity, not serialized fields, is the capability. Weak keys avoid retaining abandoned sheets.
    private val approvals = Collections.synchronizedMap(java.util.WeakHashMap<MemoryApproval, Boolean>())

    companion object {
        const val SIDECAR = ".memory-lifecycle.json"
        private const val MAX_SIDECAR_BYTES = 4 * 1024 * 1024
        private const val MAX_DAILY_BYTES = 2 * 1024 * 1024
        private const val MAX_SCAN_BYTES = 8 * 1024 * 1024
        private const val MAX_RECORDS = 5000
        private const val MAX_FILES = 366
        private const val MAX_ORIGINAL_BYTES = 512 * 1024
        private val daily = Regex("\\d{4}-\\d{2}-\\d{2}\\.md")
        private val marker = Regex("(?m)^[ \\t]*<!-- \\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2} -->[ \\t]*$")
        fun normalized(section: String): String = section.replace("\r\n", "\n").replace('\r', '\n').trimEnd()
        fun fingerprint(section: String): String = FileTransactions.sha256(normalized(section).toByteArray())
        const val BODY_KEY_ALGORITHM = "stamped-body-v1"
        private val firstStamp = Regex("^<!-- \\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2} -->\n")
        /** Not a locator: remove only one standard wrapper at offset zero, never body comments. */
        fun bodyFingerprint(section: String): String {
            val lf = section.replace("\r\n", "\n").replace('\r', '\n')
            val body = firstStamp.replaceFirst(lf, "").trimEnd()
            return FileTransactions.sha256((BODY_KEY_ALGORITHM + "\n" + body).toByteArray(Charsets.UTF_8))
        }
        /** Same complete section boundaries and newline normalization as MemoryRecall. */
        fun sections(text: String): List<String> {
            val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
            val starts = marker.findAll(normalized).map { it.range.first }.toList()
            if (starts.isEmpty()) return listOf(normalized).filter(String::isNotBlank)
            val cuts = (listOf(0) + starts + normalized.length).distinct()
            return cuts.zipWithNext { a, b -> normalized.substring(a, b) }.filter(String::isNotBlank)
        }
    }

    private data class Entry(val record: MemoryRecord, val original: String)
    private data class Snapshot(val entries: List<Entry>, val revision: String, val sidecarBytes: ByteArray?) {
        /** Keep tombstones and relation endpoints even when a user manually removes source text. */
        fun preservingHistory(saved: List<MemoryRecord>, live: List<MemoryRecord>): List<MemoryRecord> =
            (saved.associateBy { it.id } + live.associateBy { it.id }).values.toList()
    }

    private fun files(): List<File> {
        val result = directory.listFiles().orEmpty().filter { it.isFile && daily.matches(it.name) }.sortedBy { it.name }
        require(result.size <= MAX_FILES) { "Lifecycle daily file limit" }
        require(result.sumOf { it.length() } <= MAX_SCAN_BYTES) { "Lifecycle daily scan byte limit" }
        return result
    }

    private fun readBounded(file: File, max: Int): ByteArray? = try {
        require(file.length() <= max) { "Lifecycle file byte limit" }
        file.inputStream().use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer, 0, minOf(buffer.size, max + 1 - output.size()))
                if (count < 0) break
                output.write(buffer, 0, count)
                require(output.size() <= max) { "Lifecycle file byte limit" }
            }
            output.toByteArray()
        }
    } catch (e: java.io.FileNotFoundException) {
        if (file.exists()) throw e else null
    }

    /** Sidecar first in the lock set is not required: FileTransactions uses canonical sorted locks. */
    private fun <T> locked(extra: List<File> = emptyList(), block: (List<File>) -> T): T =
        FileTransactions.withLocks(listOf(sidecar) + files() + extra, block)

    private fun readSnapshot(): Snapshot {
        val bytes = readBounded(sidecar, MAX_SIDECAR_BYTES)
        val saved = if (bytes == null) emptyList() else decode(bytes)
        val entries = mutableListOf<Entry>()
        val revision = StringBuilder(scope).append('\n').append(bytes?.let(FileTransactions::sha256) ?: "missing")
        var scanned = 0
        for (file in files()) {
            val raw = readBounded(file, MAX_DAILY_BYTES) ?: continue
            scanned += raw.size
            require(scanned <= MAX_SCAN_BYTES) { "Lifecycle daily scan byte limit" }
            revision.append('\n').append(file.name).append(':').append(FileTransactions.sha256(raw))
            val occurrences = mutableMapOf<String, Int>()
            for (original in sections(raw.toString(Charsets.UTF_8))) {
                require(original.toByteArray().size <= MAX_ORIGINAL_BYTES) { "Lifecycle original byte limit" }
                require(entries.size < MAX_RECORDS) { "Lifecycle record limit" }
                val hash = fingerprint(original)
                val occurrence = occurrences.getOrDefault(hash, 0)
                occurrences[hash] = occurrence + 1
                val record = saved.singleOrNull {
                    it.scope == scope && it.file == file.name && it.fingerprint == hash && it.occurrence == occurrence
                } ?: MemoryRecord(
                    id = UUID.nameUUIDFromBytes("$scope/${file.name}/$hash/$occurrence".toByteArray()).toString(),
                    scope = scope, file = file.name, fingerprint = hash, occurrence = occurrence,
                    source = MemorySource.LEGACY_IMPORT, sourceReference = null,
                    createdAt = file.lastModified(), updatedAt = file.lastModified(),
                    confidence = MemoryConfidence.UNVERIFIED, confirmation = MemoryConfirmation.UNCONFIRMED,
                    state = MemoryState.ACTIVE,
                )
                validateBodyKey(record, original)
                entries += Entry(record, original)
            }
        }
        return Snapshot(entries, FileTransactions.sha256(revision.toString().toByteArray()), bytes)
    }

    private fun inactive(record: MemoryRecord, today: LocalDate): Boolean =
        record.state != MemoryState.ACTIVE || record.validFrom?.let { today < it } == true ||
            record.validUntil?.let { today > it } == true

    private fun validateBodyKey(record: MemoryRecord, original: String) {
        require(record.revokedBodyFingerprint == null || record.revokedBodyFingerprint == bodyFingerprint(original)) {
            "Revoked body key does not match exact source"
        }
    }

    private data class Blocked(val exact: Set<String> = emptySet(), val bodies: Set<String> = emptySet()) {
        fun excludes(section: String): Boolean = fingerprint(section) in exact || bodyFingerprint(section) in bodies
    }

    /** Current entries override saved rows by id, including a pending -> active preview. */
    private fun blocked(snapshot: Snapshot, today: LocalDate, entries: List<Entry> = snapshot.entries): Blocked {
        val records = snapshot.preservingHistory(snapshot.sidecarBytes?.let(::decode).orEmpty(), entries.map { it.record })
        return Blocked(records.filter { inactive(it, today) }.mapTo(mutableSetOf()) { it.fingerprint },
            records.mapNotNullTo(mutableSetOf()) { it.revokedBodyFingerprint })
    }

    private fun view(entry: Entry, today: LocalDate, blocked: Blocked = Blocked()): MemoryRecordView {
        val r = entry.record
        val outside = r.validFrom?.let { today < it } == true || r.validUntil?.let { today > it } == true
        val historical = r.fingerprint in blocked.exact && !inactive(r, today)
        val bodyRevoked = bodyFingerprint(entry.original) in blocked.bodies && !inactive(r, today)
        val effective = r.state == MemoryState.ACTIVE && !outside && !historical && !bodyRevoked
        val invalidation = when {
            outside -> MemoryInvalidation.OUTSIDE_VALIDITY_WINDOW
            historical -> MemoryInvalidation.INACTIVE_IDENTICAL_SOURCE
            bodyRevoked -> MemoryInvalidation.REVOKED_IDENTICAL_BODY
            else -> MemoryInvalidation.NONE
        }
        val effectiveRecord = r.copy(invalidation = invalidation)
        val label = "state=${r.state}; effective=$effective; confidence=${r.confidence}; confirmation=${r.confirmation}" +
            (if (invalidation != MemoryInvalidation.NONE) "; invalidation=$invalidation" else "") +
            (if (r.state == MemoryState.REVOKED) {
                if (r.revokedBodyFingerprint == null) "; revocation=exact source only" else "; revocation=$BODY_KEY_ALGORITHM (same body, current scope)"
            } else "")
        val summary = entry.original.lineSequence().filter { it.isNotBlank() && !it.trimStart().startsWith("<!--") }
            .joinToString(" ").take(160)
        return MemoryRecordView(effectiveRecord, entry.original, summary, effective, label)
    }

    fun list(today: LocalDate = LocalDate.now()): List<MemoryRecordView> = locked {
        val snapshot = readSnapshot()
        val blocked = blocked(snapshot, today)
        snapshot.entries.map { view(it, today, blocked) }
    }

    /** Pin inferred legacy identity without changing confidence, confirmation or lifecycle state.
     * Called under the project snapshot lock immediately before saving a human naming approval.
     * A later file deletion/reinsertion cannot create a same-id unmanaged fallback.
     */
    fun pinBinding(binding: com.openminis.app.conversation.RecordBinding): Boolean = locked {
        val snapshot = readSnapshot()
        val blocked = blocked(snapshot, LocalDate.now())
        val entry = snapshot.entries.singleOrNull { it.record.id == binding.recordId } ?: return@locked false
        if (!binding.matches(view(entry, LocalDate.now(), blocked)) || fingerprint(entry.original) != binding.fingerprint) return@locked false
        // Whole-file editors are file-scoped: preserve all locators in the selected file,
        // but do not turn unrelated legacy files into managed history as a side effect.
        val records = snapshot.preservingHistory(snapshot.sidecarBytes?.let(::decode).orEmpty(),
            snapshot.entries.filter { it.record.file == entry.record.file }.map { it.record })
        val bytes = encode(records)
        if (snapshot.sidecarBytes?.contentEquals(bytes) != true)
            FileTransactions.commit(listOf(FileTransactions.Change(sidecar, snapshot.sidecarBytes, bytes)))
        true
    }

    /** No trustworthy provenance links in legacy rollups: never inject while any source is inactive. */
    fun rollupSafe(today: LocalDate = LocalDate.now()): Boolean = try {
        locked {
            val snapshot = readSnapshot()
            val saved = snapshot.sidecarBytes?.let(::decode).orEmpty()
            val blocked = blocked(snapshot, today)
            snapshot.entries.all { view(it, today, blocked).effective } && saved.all {
                it.state == MemoryState.ACTIVE && it.validFrom?.let { from -> today < from } != true &&
                    it.validUntil?.let { until -> today > until } != true
            }
        }
    } catch (_: Exception) { false }

    /** Fails closed on unreadable/invalid metadata; an unavailable scope must not revive revoked entries. */
    fun exclusion(today: LocalDate = LocalDate.now()): (String) -> Boolean = try {
        val blocked = locked { blocked(readSnapshot(), today) }
        // Both exact history and explicitly approved body tombstones survive missing originals.
        val predicate: (String) -> Boolean = { section -> blocked.excludes(section) }
        predicate
    } catch (_: Exception) { { _: String -> true } }

    /** Called only from the repository's unverified write path, with log + metadata committed together. */
    fun append(file: File, entry: String, options: MemoryWriteOptions) {
        require(options.validFrom == null || options.validUntil == null || options.validFrom <= options.validUntil) {
            "validFrom must not be later than validUntil"
        }
        require(options.sourceReference == null || options.sourceReference.length <= 512) { "sourceReference too long" }
        locked(listOf(file)) {
            val snapshot = readSnapshot()
            val before = readBounded(file, MAX_DAILY_BYTES)
            val current = before?.toString(Charsets.UTF_8).orEmpty()
            // Separate an existing unterminated legacy log from the new stamped entry.
            val separator = if (current.isNotEmpty() && !current.endsWith('\n') && !current.endsWith('\r')) "\n" else ""
            val next = current + separator + entry
            require(entry.toByteArray().size <= 65_000) { "Lifecycle original byte limit" }
            require(next.toByteArray().size <= MAX_DAILY_BYTES && snapshot.entries.size < MAX_RECORDS) { "Lifecycle storage limit" }
            val hash = fingerprint(entry)
            val occurrence = sections(current).count { fingerprint(it) == hash }
            val now = System.currentTimeMillis()
            val record = MemoryRecord(UUID.randomUUID().toString(), scope, file.name, hash,
                MemorySource.ASSISTANT_NOTE, options.sourceReference, now, now,
                MemoryConfidence.UNVERIFIED, MemoryConfirmation.UNCONFIRMED,
                if (options.pending) MemoryState.PENDING else MemoryState.ACTIVE,
                validFrom = options.validFrom, validUntil = options.validUntil, occurrence = occurrence)
            FileTransactions.commit(listOf(
                FileTransactions.Change(file, before, next.toByteArray()),
                FileTransactions.Change(sidecar, snapshot.sidecarBytes, encode(snapshot.preservingHistory(snapshot.sidecarBytes?.let(::decode).orEmpty(), snapshot.entries.map { it.record } + record))),
            ))
        }
    }

    /** Old per-entry editor: replace/remove one complete source under the metadata lock.
     * An edit creates a new UNCONFIRMED record, inherits applicability, and tombstones
     * the old bytes. It is not an Activate, Confirm or semantic Supersede gesture.
     */
    fun mutateEntry(file: File, transform: (String) -> String?): Boolean? = locked(listOf(file)) {
        require(file.parentFile.canonicalFile == directory.canonicalFile && daily.matches(file.name))
        val snapshot = readSnapshot()
        val before = readBounded(file, MAX_DAILY_BYTES) ?: return@locked null
        val current = before.toString(Charsets.UTF_8)
        val next = transform(current) ?: return@locked null
        if (next == current) return@locked true
        require(next.toByteArray().size <= MAX_DAILY_BYTES)
        val previous = snapshot.entries.filter { it.record.file == file.name }
        val occurrences = mutableMapOf<String, Int>()
        val newParts = sections(next).map { original ->
            val hash = fingerprint(original)
            val occurrence = occurrences.getOrDefault(hash, 0)
            occurrences[hash] = occurrence + 1
            Triple(hash, occurrence, original)
        }
        val byLocator = previous.associateBy { it.record.fingerprint to it.record.occurrence }
        val kept = newParts.map { it.first to it.second }.toSet()
        val removed = previous.filter { (it.record.fingerprint to it.record.occurrence) !in kept }
        val inserted = newParts.filter { (it.first to it.second) !in byLocator }
        require(removed.size == 1 && inserted.size <= 1) { "Use the record editor for one complete source at a time" }
        val old = removed.single().record
        require(previous.count { it.record.fingerprint == old.fingerprint } == 1) { "Identical source is ambiguous; use lifecycle management" }
        require(old.state == MemoryState.ACTIVE || old.state == MemoryState.PENDING) { "Inactive history cannot be edited into a new active record" }
        require(!blocked(snapshot, LocalDate.now()).excludes(removed.single().original) || old.state == MemoryState.PENDING ||
            old.validFrom != null || old.validUntil != null) { "Identical inactive history cannot be revived by editing" }
        val now = System.currentTimeMillis()
        val oldHistory = old.copy(state = MemoryState.REVOKED, updatedAt = now)
        val records = snapshot.preservingHistory(snapshot.sidecarBytes?.let(::decode).orEmpty(), snapshot.entries.map { it.record })
            .associateBy { it.id }.toMutableMap()
        records[old.id] = oldHistory
        inserted.singleOrNull()?.let { (hash, occurrence, original) ->
            require(original.toByteArray().size <= MAX_ORIGINAL_BYTES)
            val fresh = old.copy(id = UUID.randomUUID().toString(), fingerprint = hash, occurrence = occurrence,
                createdAt = now, updatedAt = now, confidence = MemoryConfidence.UNVERIFIED,
                confirmation = MemoryConfirmation.UNCONFIRMED, replaces = null, replacedBy = null,
                invalidation = MemoryInvalidation.NONE)
            records[fresh.id] = fresh
        }
        FileTransactions.commit(listOf(FileTransactions.Change(file, before, next.toByteArray()),
            FileTransactions.Change(sidecar, snapshot.sidecarBytes, encode(records.values.toList()))))
        true
    }

    /** Whole-file legacy editors cannot drop a managed record's state or validity.
     * They remain usable for untracked imports; managed sources use the per-entry editor.
     */
    fun saveUnmanaged(file: File, expected: String?, content: String): Boolean = locked(listOf(file)) {
        require(file.parentFile.canonicalFile == directory.canonicalFile && daily.matches(file.name))
        val snapshot = readSnapshot()
        val before = readBounded(file, MAX_DAILY_BYTES)
        val current = before?.toString(Charsets.UTF_8).orEmpty()
        if (expected != null && current != expected) return@locked false
        if (current == content) return@locked true
        val managed = snapshot.sidecarBytes?.let(::decode).orEmpty().any { it.file == file.name }
        if (managed) return@locked false
        require(content.toByteArray().size <= MAX_DAILY_BYTES)
        FileTransactions.commit(listOf(FileTransactions.Change(file, before, content.toByteArray())))
        true
    }

    /** Preserve inactive tombstones even when the old file-delete UI removes all originals. */
    fun delete(file: File): Boolean = locked(listOf(file)) {
        require(file.parentFile.canonicalFile == directory.canonicalFile && daily.matches(file.name))
        if (!file.exists()) return@locked false
        val snapshot = readSnapshot()
        val now = System.currentTimeMillis()
        val rows = snapshot.entries.map { entry ->
            val r = entry.record
            if (r.file == file.name && (r.state == MemoryState.ACTIVE || r.state == MemoryState.PENDING))
                r.copy(state = MemoryState.REVOKED, updatedAt = now) else r
        }
        val records = snapshot.preservingHistory(snapshot.sidecarBytes?.let(::decode).orEmpty(), rows)
        FileTransactions.commit(listOf(FileTransactions.Change(sidecar, snapshot.sidecarBytes, encode(records))))
        file.delete()
    }

    /** Preview both full originals and before/after metadata; no state changes until a human approves. */
    fun prepare(change: MemoryChange, today: LocalDate = LocalDate.now()): MemoryApproval = locked {
        val snapshot = readSnapshot()
        val changed = transform(snapshot.entries, change, System.currentTimeMillis())
        val beforeBlocked = blocked(snapshot, today)
        val afterBlocked = blocked(snapshot, today, changed)
        val deltas = snapshot.entries.zip(changed).map { (a, b) ->
            MemoryRecordDelta(view(a, today, beforeBlocked), view(b, today, afterBlocked))
        }.filter { it.before != it.after }
        require(deltas.isNotEmpty()) { "No lifecycle change" }
        MemoryApproval(owner, scope, snapshot.revision, change, deltas).also { approvals[it] = true }
    }

    /** Cancellation releases the capability without a mutation; another repository cannot cancel it. */
    fun cancel(approval: MemoryApproval): Boolean =
        approval.owner === owner && approval.scope == scope && approvals.remove(approval) == true

    /** UI confirm callback only. Consumed even on stale/rejected attempts; prepare a new preview to retry. */
    fun apply(approval: MemoryApproval): MemoryApprovalResult {
        if (approval.owner !== owner || approval.scope != scope || approvals.remove(approval) != true) {
            return MemoryApprovalResult.Rejected("Unknown, wrong-scope, or already used approval")
        }
        return try {
            locked {
                val snapshot = readSnapshot()
                if (snapshot.revision != approval.revision) return@locked MemoryApprovalResult.Rejected("Memory changed; review again")
                val changed = transform(snapshot.entries, approval.change, System.currentTimeMillis())
                // Persist real metadata deltas only. Effective invalidations are derived, never stored.
                val proposed = approval.changes.filter {
                    it.before.record.copy(invalidation = MemoryInvalidation.NONE) != it.after.record.copy(invalidation = MemoryInvalidation.NONE)
                }.associate { it.after.record.id to it.after.record.copy(invalidation = MemoryInvalidation.NONE) }
                val actual = snapshot.entries.zip(changed).filter { (a, b) -> a.record != b.record }.map { it.second.record.id }.toSet()
                check(actual == proposed.keys)
                val records = snapshot.preservingHistory(snapshot.sidecarBytes?.let(::decode).orEmpty(), changed.map { proposed[it.record.id] ?: it.record })
                FileTransactions.commit(listOf(FileTransactions.Change(sidecar, snapshot.sidecarBytes, encode(records))))
                MemoryApprovalResult.Applied
            }
        } catch (_: Exception) { MemoryApprovalResult.Rejected("Lifecycle storage unavailable; nothing approved") }
    }

    private fun transform(entries: List<Entry>, change: MemoryChange, now: Long): List<Entry> {
        val records = entries.associate { it.record.id to it.record }
        val target = requireNotNull(records[change.id]) { "Record is missing from this scope" }
        require(target.scope == scope)
        val updates: Map<String, MemoryRecord> = when (change) {
            is MemoryChange.Confirm -> {
                require(target.state == MemoryState.ACTIVE || target.state == MemoryState.PENDING) { "Cannot confirm inactive history" }
                mapOf(target.id to target.copy(confidence = MemoryConfidence.USER_ATTESTED,
                    confirmation = MemoryConfirmation.USER_CONFIRMED, updatedAt = now))
            }
            is MemoryChange.Revoke -> {
                require(target.state == MemoryState.ACTIVE || target.state == MemoryState.PENDING) { "Already inactive" }
                val original = entries.single { it.record.id == target.id }.original
                mapOf(target.id to target.copy(state = MemoryState.REVOKED, updatedAt = now,
                    revokedBodyFingerprint = bodyFingerprint(original)))
            }
            is MemoryChange.Activate -> {
                require(target.state == MemoryState.PENDING) { "Only pending records can be activated; write a new record instead of reviving history" }
                mapOf(target.id to target.copy(state = MemoryState.ACTIVE, updatedAt = now))
            }
            is MemoryChange.Supersede -> {
                val old = requireNotNull(records[change.oldId]) { "Old record is missing from this scope" }
                require(old.id != target.id && old.scope == scope)
                require(target.state == MemoryState.ACTIVE && old.state == MemoryState.ACTIVE) { "Replacement requires two active records" }
                require(target.confirmation == MemoryConfirmation.USER_CONFIRMED) { "Confirm the new record separately before superseding" }
                require(target.replaces == null && old.replacedBy == null) { "Replacement relation already exists" }
                mapOf(old.id to old.copy(state = MemoryState.SUPERSEDED, replacedBy = target.id, updatedAt = now),
                    target.id to target.copy(replaces = old.id, updatedAt = now))
            }
        }
        return entries.map { e -> updates[e.record.id]?.let { e.copy(record = it) } ?: e }
    }

    /** Portable export validates UTF-8 instead of silently rewriting malformed source bytes. */
    private fun strictText(bytes: ByteArray): String = Charsets.UTF_8.newDecoder()
        .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
        .decode(java.nio.ByteBuffer.wrap(bytes)).toString()

    /** A consistent portable snapshot, including inferred legacy rows and detached tombstones. */
    internal fun exportBackup(): Map<String, String> = locked {
        val snapshot = readSnapshot()
        val records = snapshot.preservingHistory(snapshot.sidecarBytes?.let(::decode).orEmpty(), snapshot.entries.map { it.record })
        val result = linkedMapOf<String, String>()
        for (file in files()) result[file.name] = strictText(requireNotNull(readBounded(file, MAX_DAILY_BYTES)))
        result[SIDECAR] = encode(records).toString(Charsets.UTF_8)
        result
    }

    /**
     * Manual restore only. Rebind a fully validated source snapshot, never merge sidecars.
     * A populated managed target accepts only exact replay. Divergent histories require a
     * separate human reconciliation UI; guessing here could undo a local revoke/expiry.
     * Legacy backups may populate unmanaged targets, but cannot overwrite any managed scope.
     * Metadata is committed first: interrupted fresh restores retain inactive tombstones.
     * FileTransactions supplies cooperative isolation and rollback, not a crash journal.
     */
    internal fun restoreBackup(payload: Map<String, String>, mover: FileTransactions.Mover? = null) {
        require(payload.size <= MAX_FILES + 1) { "Lifecycle backup file limit" }
        require(payload.keys.all { it == SIDECAR || daily.matches(it) }) { "Invalid lifecycle backup file" }
        val incoming = payload.filterKeys { it != SIDECAR }.mapValues { (_, text) ->
            require(text.length <= MAX_DAILY_BYTES) { "Lifecycle daily byte limit" }
            text.toByteArray(Charsets.UTF_8).also { require(it.size <= MAX_DAILY_BYTES) }
        }
        require(incoming.values.sumOf { it.size.toLong() } <= MAX_SCAN_BYTES) { "Lifecycle backup scan byte limit" }
        val metadata = payload[SIDECAR]?.let { text ->
            require(text.length <= MAX_SIDECAR_BYTES) { "Lifecycle sidecar byte limit" }
            val bytes = text.toByteArray(Charsets.UTF_8)
            require(bytes.size <= MAX_SIDECAR_BYTES) { "Lifecycle sidecar byte limit" }
            val root = MemoryLifecycleJson.parse(text)
            val sourceScope = root["scope"] as? String ?: error("Missing lifecycle scope")
            require(Regex("[0-9a-f]{64}").matches(sourceScope)) { "Invalid lifecycle scope" }
            val records = decode(bytes, sourceScope)
            // Require metadata for EVERY incoming section; an omitted pending/revoked row
            // must not silently become a new ACTIVE legacy import on the receiving device.
            val locators = records.associateBy { Triple(it.file, it.fingerprint, it.occurrence) }
            var count = 0
            for ((name, raw) in incoming) {
                val occurrences = mutableMapOf<String, Int>()
                for (section in sections(raw.toString(Charsets.UTF_8))) {
                    require(++count <= MAX_RECORDS && section.toByteArray().size <= MAX_ORIGINAL_BYTES)
                    val hash = fingerprint(section)
                    val occurrence = occurrences.getOrDefault(hash, 0)
                    occurrences[hash] = occurrence + 1
                    val record = requireNotNull(locators[Triple(name, hash, occurrence)]) { "Backup source missing lifecycle metadata" }
                    validateBodyKey(record, section)
                }
            }
            encode(records.map { it.copy(scope = scope) })
        }
        locked(incoming.keys.map { File(directory, it) }) {
            require((listOf(sidecar) + incoming.keys.map { File(directory, it) }).all {
                !java.nio.file.Files.isSymbolicLink(it.toPath()) && it.canonicalFile.parentFile == directory.canonicalFile
            }) { "Lifecycle backup skipped: symlink or escaped destination" }
            val snapshot = readSnapshot() // Invalid/wrong-scope target metadata is never overwritten.
            val before = incoming.keys.associateWith { readBounded(File(directory, it), MAX_DAILY_BYTES) }
            val existing = files()
            require((existing.map { it.name } + incoming.keys).distinct().size <= MAX_FILES)
            val finalBytes = existing.filter { it.name !in incoming }.sumOf { it.length() } + incoming.values.sumOf { it.size.toLong() }
            require(finalBytes <= MAX_SCAN_BYTES)
            if (snapshot.sidecarBytes != null) {
                require(metadata != null) { "Legacy backup skipped: target has lifecycle history" }
                val canonical = encode(decode(snapshot.sidecarBytes))
                require(canonical.contentEquals(metadata) && incoming.all { (name, bytes) -> before[name]?.contentEquals(bytes) == true }) {
                    "Lifecycle backup skipped: target history differs; no sidecar merge allowed"
                }
                return@locked // Safe re-entry; no timestamps, approvals or bytes change.
            }
            if (metadata != null) {
                require(existing.all { file -> incoming[file.name]?.contentEquals(requireNotNull(readBounded(file, MAX_DAILY_BYTES))) == true }) {
                    "Lifecycle backup skipped: target contains different unmanaged sources"
                }
            }
            // Even legacy backups must satisfy the same section/record bounds as normal reads.
            var total = snapshot.entries.count { it.record.file !in incoming }
            for ((_, raw) in incoming) for (section in sections(raw.toString(Charsets.UTF_8))) {
                require(++total <= MAX_RECORDS && section.toByteArray().size <= MAX_ORIGINAL_BYTES)
            }
            val changes = mutableListOf<FileTransactions.Change>()
            if (metadata != null) changes += FileTransactions.Change(sidecar, null, metadata)
            incoming.forEach { (name, bytes) -> changes += FileTransactions.Change(File(directory, name), before[name], bytes) }
            if (mover == null) FileTransactions.commit(changes) else FileTransactions.commit(changes, mover)
        }
    }

    private fun encode(records: List<MemoryRecord>): ByteArray {
        require(records.size <= MAX_RECORDS) { "Lifecycle record limit" }
        val rows = JSONArray()
        for (r in records) rows.put(JSONObject().apply {
            put("id", r.id); put("scope", r.scope); put("file", r.file); put("fingerprint", r.fingerprint)
            put("occurrence", r.occurrence); put("source", r.source.name); put("sourceReference", r.sourceReference)
            put("createdAt", r.createdAt); put("updatedAt", r.updatedAt); put("confidence", r.confidence.name)
            put("confirmation", r.confirmation.name); put("state", r.state.name)
            put("replaces", r.replaces); put("replacedBy", r.replacedBy)
            put("validFrom", r.validFrom?.toString()); put("validUntil", r.validUntil?.toString())
            put("revokedBodyFingerprint", r.revokedBodyFingerprint ?: JSONObject.NULL)
        })
        val bytes = JSONObject().put("version", 2).put("scope", scope).put("bodyKeyAlgorithm", BODY_KEY_ALGORITHM)
            .put("records", rows).toString(2).toByteArray()
        require(bytes.size <= MAX_SIDECAR_BYTES) { "Lifecycle sidecar byte limit" }
        decode(bytes) // Never persist state which this version cannot strictly read.
        return bytes
    }

    private fun decode(bytes: ByteArray, expectedScope: String = scope): List<MemoryRecord> {
        require(bytes.size <= MAX_SIDECAR_BYTES)
        val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
        val root = MemoryLifecycleJson.parse(decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString())
        val v2 = when (root["version"]) {
            1L -> false
            2L -> true
            else -> error("Invalid lifecycle version")
        }
        val rootKeys = setOf("version", "scope", "records") + if (v2) setOf("bodyKeyAlgorithm") else emptySet()
        require(root.keys == rootKeys) { "Unknown or missing lifecycle fields" }
        require(root["scope"] == expectedScope) { "Invalid lifecycle scope" }
        if (v2) require(root["bodyKeyAlgorithm"] == BODY_KEY_ALGORITHM) { "Unknown body key algorithm" }
        val rows = root["records"] as? List<*> ?: error("records must be an array")
        require(rows.size <= MAX_RECORDS)
        val required = setOf("id", "scope", "file", "fingerprint", "occurrence", "source", "createdAt", "updatedAt", "confidence", "confirmation", "state") +
            if (v2) setOf("revokedBodyFingerprint") else emptySet()
        val allowed = required + setOf("sourceReference", "replaces", "replacedBy", "validFrom", "validUntil")
        val uuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        val hash = Regex("[0-9a-f]{64}")
        val result = rows.map { row ->
            val r = row as? Map<*, *> ?: error("record must be an object")
            require(r.keys.containsAll(required) && r.keys.all { it in allowed }) { "Unknown or missing record fields" }
            fun text(key: String): String = r[key] as? String ?: error("$key must be a string")
            fun optional(key: String): String? = if (r[key] == null) null else text(key)
            fun number(key: String): Long = r[key] as? Long ?: error("$key must be an integer")
            val source = when (text("source")) {
                "ASSISTANT_NOTE" -> MemorySource.ASSISTANT_NOTE
                "LEGACY_IMPORT" -> MemorySource.LEGACY_IMPORT
                else -> error("Unknown source")
            }
            val confidence = when (text("confidence")) {
                "UNVERIFIED" -> MemoryConfidence.UNVERIFIED
                "USER_ATTESTED" -> MemoryConfidence.USER_ATTESTED
                else -> error("Unknown confidence")
            }
            val confirmation = when (text("confirmation")) {
                "UNCONFIRMED" -> MemoryConfirmation.UNCONFIRMED
                "USER_CONFIRMED" -> MemoryConfirmation.USER_CONFIRMED
                else -> error("Unknown confirmation")
            }
            val state = when (text("state")) {
                "ACTIVE" -> MemoryState.ACTIVE
                "PENDING" -> MemoryState.PENDING
                "REVOKED" -> MemoryState.REVOKED
                "SUPERSEDED" -> MemoryState.SUPERSEDED
                else -> error("Unknown state")
            }
            val occurrence = number("occurrence")
            require(occurrence in 0L..MAX_RECORDS.toLong())
            MemoryRecord(text("id"), text("scope"), text("file"), text("fingerprint"), source,
                optional("sourceReference"), number("createdAt"), number("updatedAt"), confidence, confirmation, state,
                optional("replaces"), optional("replacedBy"), optional("validFrom")?.let(LocalDate::parse),
                optional("validUntil")?.let(LocalDate::parse), occurrence = occurrence.toInt(),
                revokedBodyFingerprint = if (v2) optional("revokedBodyFingerprint") else null)
        }
        require(result.map { it.id }.distinct().size == result.size) { "Duplicate lifecycle ids" }
        require(result.map { Triple(it.file, it.fingerprint, it.occurrence) }.distinct().size == result.size) { "Duplicate record locator" }
        require(result.all { uuid.matches(it.id) && hash.matches(it.fingerprint) && it.scope == expectedScope && daily.matches(it.file) &&
            (it.revokedBodyFingerprint == null || (it.state == MemoryState.REVOKED && hash.matches(it.revokedBodyFingerprint))) &&
            it.createdAt >= 0 && it.updatedAt >= it.createdAt && (it.sourceReference?.length ?: 0) <= 512 &&
            (it.replaces == null || uuid.matches(it.replaces)) && (it.replacedBy == null || uuid.matches(it.replacedBy)) &&
            (it.confirmation == MemoryConfirmation.USER_CONFIRMED) == (it.confidence == MemoryConfidence.USER_ATTESTED) &&
            (it.validFrom == null || it.validUntil == null || it.validFrom <= it.validUntil) }) { "Invalid lifecycle record" }
        val byId = result.associateBy { it.id }
        for (r in result) {
            require((r.state == MemoryState.SUPERSEDED) == (r.replacedBy != null)) { "Invalid superseded state" }
            r.replaces?.let { id ->
                val old = requireNotNull(byId[id]) { "Missing replaced record" }
                require(id != r.id && old.replacedBy == r.id && old.state == MemoryState.SUPERSEDED &&
                    r.confirmation == MemoryConfirmation.USER_CONFIRMED) { "Invalid replacement edge" }
            }
            r.replacedBy?.let { id -> require(id != r.id && byId[id]?.replaces == r.id) { "Missing inverse replacement edge" } }
            val visited = mutableSetOf<String>()
            var cursor: MemoryRecord? = r
            while (cursor != null) {
                require(visited.add(cursor.id)) { "Replacement cycle" }
                cursor = cursor.replaces?.let(byId::get)
            }
        }
        return result
    }
}
