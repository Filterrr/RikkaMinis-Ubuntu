package com.openminis.app.util

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * T-android-keystore-aead-fail: self-healing wrapper around
 * [EncryptedSharedPreferences.create].
 *
 * The default flow throws `AEADBadTagException` on open when the Tink keyset
 * stored inside the prefs file was wrapped by a different AndroidKeystore key
 * than the one now under the alias - e.g. the XML came back from a system
 * backup / device transfer, which never carries Keystore keys. Uncaught, that
 * killed the app in a relaunch loop (Samsung One UI / Android 16 reports).
 *
 * [T-android-keystore-no-cascade] The first version of this wrapper turned one
 * unreadable store into the loss of EVERY credential, repeatedly (user report:
 * API keys gone after an update, then env var values and the WebDAV password,
 * reproduced on a Pixel 4a by corrupting one keyset byte):
 *  - it deleted the master-key alias, which all seven stores share, so every
 *    other store became unreadable at its next open and did the same in turn;
 *  - it deleted the XML with File.delete(), which leaves the process-wide
 *    SharedPreferences cache holding the old keyset, so the rebuild re-read it
 *    and always failed, dropping to the empty plain-text fallback;
 *  - callers that construct a store per call (backup page, OAuth routing
 *    checks) re-ran the whole wipe on every call, and concurrent opens on
 *    startup threads deleted the key out from under each other.
 *
 * Strategy now:
 *  1. One open per file per process, under a lock ([cache]).
 *  2. Try the normal create, then once more (a Keystore hiccup must not cost
 *     data).
 *  3. Still failing: probe the master key with an encrypt/decrypt round trip.
 *     If it works, only THIS file's keyset is orphaned - drop just this file
 *     via deleteSharedPreferences (clears the in-memory cache too). Only a
 *     master key that cannot encrypt at all is recreated; every store under
 *     it is unreadable already, so that costs nothing extra.
 *  4. Rebuild failing even then: an empty plain-text store named
 *     "<file>_plain_fallback", so the app keeps running. Whatever the user
 *     enters there is moved into the encrypted store at the next successful
 *     open, so it is neither lost again nor left in plain text.
 */
object EncryptedPrefsFactory {
    private const val TAG = "EncryptedPrefsFactory"
    internal const val FALLBACK_SUFFIX = "_plain_fallback"

    /**
     * [fix-encrypted-prefs-wipe-multiprocess] Read-only access guard.
     *
     * EncryptedSharedPreferences is NOT multi-process safe: its Tink keyset
     * lives in AndroidKeystore, which is PER-PROCESS on Android (each process
     * gets its own key handle) and the androidx library documents single-
     * process use only. When the :modelservice worker process tried to read
     * the app process's encrypted store, the master key didn't match and
     * create() threw — and the previous self-healing logic treated that as
     * corruption and WIPED the encrypted XML + Tink keyset + Keystore alias,
     * silently destroying every freshly OAuthed credential. This is exactly
     * the "logged in fine, first test says missing_api_key" report: the
     * worker's read deleted the tokens.
     *
     * Callers that only READ prefs (worker-side credential resolution) must
     * pass [readOnly] = true. On a crypto failure in read-only mode the
     * factory returns an empty in-memory store and — critically — does NOT
     * wipe anything on disk; the app process's real store stays intact.
     */
    fun safeCreateReadOnly(context: Context, fileName: String): SharedPreferences =
        try {
            build(context, fileName)
        } catch (t: Throwable) {
            Log.w(TAG, "read-only create($fileName) failed (no wipe): ${t.message}")
            InMemorySharedPreferences()
        }

    fun safeCreate(context: Context, fileName: String): SharedPreferences {
        runCatching { return build(context, fileName) }
            .onFailure { Log.w(TAG, "first create($fileName) failed: ${it.message}") }

    fun safeCreate(context: Context, fileName: String): SharedPreferences =
        cached(fileName) { open(AndroidOps(context.applicationContext), fileName) }

    /** One instance per file per process; the lock also serialises every create. */
    internal fun cached(fileName: String, create: () -> SharedPreferences): SharedPreferences =
        synchronized(lock) { cache.getOrPut(fileName, create) }

    /** Test hook: forget opened stores. */
    internal fun resetCacheForTest() = synchronized(lock) { cache.clear() }

    /** Everything [open] needs from the platform; a fake drives it in unit tests. */
    internal interface Ops {
        fun build(fileName: String): SharedPreferences
        /** True when the shared master key can still encrypt and decrypt. */
        fun masterKeyWorks(): Boolean
        /** Delete this one store, on disk and in the process-wide prefs cache. */
        fun discardStore(fileName: String)
        fun deleteMasterKey()
        fun plainFallback(fileName: String): SharedPreferences
        /** Move entries left in this file's plain fallback into [into]. */
        fun adoptFallback(fileName: String, into: SharedPreferences)
        fun log(priority: Int, msg: String, t: Throwable? = null)
    }

    internal fun open(ops: Ops, fileName: String): SharedPreferences {
        fun attempt(label: String, priority: Int = Log.WARN): SharedPreferences? = try {
            ops.build(fileName)
        } catch (t: Throwable) {
            ops.log(priority, "$label($fileName) failed: ${t.javaClass.simpleName}: ${t.message}", t)
            null
        }
        fun ready(p: SharedPreferences) = p.also { ops.adoptFallback(fileName, it) }

        attempt("first create")?.let { return ready(it) }
        attempt("retry create")?.let { return ready(it) }

        if (ops.masterKeyWorks()) {
            ops.log(Log.WARN, "master key OK - discarding only $fileName (its keyset was wrapped by another key)")
            ops.discardStore(fileName)
        } else {
            ops.log(Log.ERROR, "master key unusable - recreating it; discarding $fileName")
            ops.deleteMasterKey()
            ops.discardStore(fileName)
        }

        attempt("rebuild", Log.ERROR)?.let { return ready(it) }

        ops.log(Log.WARN, "falling back to plain SharedPreferences for $fileName - credentials lost")
        return ops.plainFallback(fileName)
    }

    /**
     * Copy every entry of [plain] into [into], then clear [plain]. Returns how
     * many entries moved. Clears only after the copy is committed, so a failed
     * write keeps the values where they were.
     */
    internal fun moveEntries(plain: SharedPreferences, into: SharedPreferences): Int {
        val all = plain.all
        if (all.isEmpty()) return 0
        val ed = into.edit()
        for ((k, v) in all) {
            @Suppress("UNCHECKED_CAST")
            when (v) {
                is String -> ed.putString(k, v)
                is Boolean -> ed.putBoolean(k, v)
                is Int -> ed.putInt(k, v)
                is Long -> ed.putLong(k, v)
                is Float -> ed.putFloat(k, v)
                is Set<*> -> ed.putStringSet(k, v as Set<String>)
            }

        Log.w(TAG, "falling back to in-memory SharedPreferences for $fileName — credentials lost, nothing persisted")
        return InMemorySharedPreferences()
    }

    private class AndroidOps(private val context: Context) : Ops {
        override fun build(fileName: String): SharedPreferences {
            val masterKey = MasterKey.Builder(context, MasterKey.DEFAULT_MASTER_KEY_ALIAS)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            return EncryptedSharedPreferences.create(
                context,
                fileName,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        }

        override fun masterKeyWorks(): Boolean = (1..2).any { roundTrip() }

        private fun roundTrip(): Boolean = runCatching {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            // No key at all: nothing to recreate, and nothing to blame on it.
            val key = ks.getKey(MasterKey.DEFAULT_MASTER_KEY_ALIAS, null) as? SecretKey
                ?: return@runCatching true
            val probe = "minis-keystore-probe".toByteArray()
            val enc = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
            val sealed = enc.doFinal(probe)
            val dec = Cipher.getInstance("AES/GCM/NoPadding")
                .apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, enc.iv)) }
            dec.doFinal(sealed).contentEquals(probe)
        }.onFailure { log(Log.WARN, "master key probe failed: ${it.javaClass.simpleName}: ${it.message}") }
            .getOrDefault(false)

        override fun discardStore(fileName: String) {
            runCatching { context.deleteSharedPreferences(fileName) }
                .onFailure { log(Log.WARN, "discard $fileName failed: ${it.message}") }
        }

        override fun deleteMasterKey() {
            runCatching {
                val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                if (ks.containsAlias(MasterKey.DEFAULT_MASTER_KEY_ALIAS)) {
                    ks.deleteEntry(MasterKey.DEFAULT_MASTER_KEY_ALIAS)
                }
            }.onFailure { log(Log.WARN, "delete master key failed: ${it.message}") }
        }

        override fun plainFallback(fileName: String): SharedPreferences =
            context.getSharedPreferences(fileName + FALLBACK_SUFFIX, Context.MODE_PRIVATE)

        override fun adoptFallback(fileName: String, into: SharedPreferences) {
            runCatching {
                val name = fileName + FALLBACK_SUFFIX
                val dir = java.io.File(context.applicationInfo.dataDir, "shared_prefs")
                if (!java.io.File(dir, "$name.xml").exists()) return
                val plain = context.getSharedPreferences(name, Context.MODE_PRIVATE)
                val moved = moveEntries(plain, into)
                // Delete only once nothing is left in it: a failed copy keeps the values.
                if (plain.all.isEmpty()) context.deleteSharedPreferences(name)
                log(Log.INFO, "moved $moved entr(ies) from $name back into encrypted $fileName")
            }.onFailure { log(Log.WARN, "adopt fallback for $fileName failed: ${it.message}") }
        }

        override fun log(priority: Int, msg: String, t: Throwable?) {
            if (t != null && priority >= Log.ERROR) Log.println(priority, TAG, msg + "\n" + Log.getStackTraceString(t))
            else Log.println(priority, TAG, msg)
        }
    }
}

/**
 * Fail-closed in-memory [SharedPreferences] used when
 * [EncryptedSharedPreferences] can't be created after a wipe+rebuild.
 *
 * Every read returns the default; every write is kept only in process
 * memory and is never persisted to disk. This guarantees secrets can
 * never silently fall back to plaintext storage. The app continues to
 * work (users see "no credentials stored"), and the next launch retries
 * the encrypted path.
 */
class InMemorySharedPreferences : SharedPreferences {
    private val values = mutableMapOf<String, Any?>()

    override fun getAll(): MutableMap<String, *> = HashMap(values)
    override fun getString(key: String, defValue: String?): String? = values[key] as? String ?: defValue
    override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
        @Suppress("UNCHECKED_CAST") (values[key] as? MutableSet<String>) ?: defValues
    override fun getInt(key: String, defValue: Int): Int = values[key] as? Int ?: defValue
    override fun getLong(key: String, defValue: Long): Long = values[key] as? Long ?: defValue
    override fun getFloat(key: String, defValue: Float): Float = values[key] as? Float ?: defValue
    override fun getBoolean(key: String, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue
    override fun contains(key: String): Boolean = values.containsKey(key)
    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {}
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {}
    override fun edit(): SharedPreferences.Editor = InMemoryEditor(values)
}

class InMemoryEditor(
    private val values: MutableMap<String, Any?>,
) : SharedPreferences.Editor {
    private val staged = mutableMapOf<String, Any?>()
    private val removed = mutableSetOf<String>()

    override fun putString(key: String, value: String?): SharedPreferences.Editor { staged[key] = value; return this }
    override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor { staged[key] = values; return this }
    override fun putInt(key: String, value: Int): SharedPreferences.Editor { staged[key] = value; return this }
    override fun putLong(key: String, value: Long): SharedPreferences.Editor { staged[key] = value; return this }
    override fun putFloat(key: String, value: Float): SharedPreferences.Editor { staged[key] = value; return this }
    override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor { staged[key] = value; return this }
    override fun remove(key: String): SharedPreferences.Editor { removed.add(key); return this }
    override fun clear(): SharedPreferences.Editor { staged.clear(); removed.addAll(values.keys); return this }
    override fun commit(): Boolean {
        removed.forEach { values.remove(it) }
        staged.forEach { (k, v) -> values[k] = v }
        return true
    }
    override fun apply() { commit() }
}
