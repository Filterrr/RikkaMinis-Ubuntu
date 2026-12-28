package com.openminis.app.data.repository

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.InputStream
import java.nio.LongBuffer
import java.security.MessageDigest
import kotlin.math.sqrt

/** WordPiece for the fixed, case-sensitive BERT tokenizer. No user vocabulary or special-token expansion. */
internal class RecallTokenizer(private val ids: Map<String, Int>) {
    private fun word(piece: String): List<Int> {
        ids[piece]?.let { return listOf(it) }
        if (piece.length > 100) return listOf(100)
        val tokens = mutableListOf<Int>()
        var from = 0
        while (from < piece.length) {
            val prefix = if (from == 0) "" else "##"
            val end = (piece.length downTo from + 1).firstOrNull {
                prefix + piece.substring(from, it) in ids
            } ?: return listOf(100)
            tokens += ids.getValue(prefix + piece.substring(from, end))
            from = end
        }
        return tokens
    }

    fun encode(text: String): LongArray {
        val result = mutableListOf(101)
        val pending = StringBuilder()
        fun flush() {
            if (pending.isNotEmpty()) {
                result.addAll(word(pending.toString()))
                pending.clear()
            }
        }
        var i = 0
        while (i < text.length) {
            val c = text.codePointAt(i)
            i += Character.charCount(c)
            val type = Character.getType(c)
            when {
                Character.isWhitespace(c) || Character.isSpaceChar(c) -> flush()
                c == 0xfffd || type == Character.CONTROL.toInt() || type == Character.FORMAT.toInt() -> Unit
                c in 0x3400..0x4dbf || c in 0x4e00..0x9fff || c in 0xf900..0xfaff || c in 0x20000..0x2fa1f ||
                    c in 33..47 || c in 58..64 || c in 91..96 || c in 123..126 ||
                    type in Character.DASH_PUNCTUATION.toInt()..Character.OTHER_PUNCTUATION.toInt() ||
                    type == Character.INITIAL_QUOTE_PUNCTUATION.toInt() || type == Character.FINAL_QUOTE_PUNCTUATION.toInt() -> {
                    flush()
                    result += ids[String(Character.toChars(c))] ?: 100
                }
                else -> pending.appendCodePoint(c)
            }
        }
        flush()
        // Never score a prefix as evidence for an omitted tail.
        require(result.size in 2..127)
        result += 102
        return LongArray(result.size) { result[it].toLong() }
    }
}

/** CPU-only BGE. Only the model survives a call: no query, record, embedding or project cache. */
internal class LocalBge private constructor(
    private val env: OrtEnvironment,
    private val session: OrtSession,
    private val tokenizer: RecallTokenizer,
) : RecallSimilarity, AutoCloseable {
    companion object {
        const val SHA = "b9837c19ce154ff0726d398ee77abbc03a7faf0476c6f93016c84e531be7ebb5"

        fun load(open: (String) -> InputStream): LocalBge {
            val vocab = open("vocab.txt").bufferedReader().useLines { lines ->
                lines.withIndex().associate { it.value to it.index }
            }
            check(vocab.size == 21128 && vocab["[UNK]"] == 100 && vocab["[CLS]"] == 101 && vocab["[SEP]"] == 102)
            val model = ByteArray(23_903_394)
            java.io.DataInputStream(open("model.onnx")).use {
                it.readFully(model)
                check(it.read() == -1)
            }
            val hash = MessageDigest.getInstance("SHA-256").digest(model).joinToString("") { "%02x".format(it) }
            check(hash == SHA)
            val env = OrtEnvironment.getEnvironment()
            val session = OrtSession.SessionOptions().use {
                it.setIntraOpNumThreads(2)
                it.setInterOpNumThreads(1)
                it.setCPUArenaAllocator(false)
                env.createSession(model, it)
            }
            return LocalBge(env, session, RecallTokenizer(vocab))
        }
    }

    private fun encode(text: String): FloatArray {
        val tokens = tokenizer.encode(text)
        fun tensor(data: LongArray) = OnnxTensor.createTensor(env, LongBuffer.wrap(data), longArrayOf(1, data.size.toLong()))
        val vector = FloatArray(512)
        tensor(tokens).use { ids ->
            tensor(LongArray(tokens.size) { 1 }).use { mask ->
                tensor(LongArray(tokens.size)).use { types ->
                    session.run(mapOf("input_ids" to ids, "attention_mask" to mask, "token_type_ids" to types)).use { out ->
                        // Row zero is [CLS], not a mean across all token vectors.
                        (out[0] as OnnxTensor).floatBuffer.get(vector)
                    }
                }
            }
        }
        val norm = sqrt(vector.sumOf { it.toDouble() * it }).toFloat()
        check(norm.isFinite() && norm > 0f)
        for (i in vector.indices) vector[i] /= norm
        return vector
    }

    override fun scores(query: String, records: List<String>): FloatArray {
        require(records.size in 1..RecallLens.LIMIT)
        val start = System.nanoTime()
        val target = encode(query)
        return FloatArray(records.size) { index ->
            // Cooperative budget: an in-flight native inference may finish; never use a partial batch.
            check(System.nanoTime() - start < 350_000_000L)
            val v = encode(records[index])
            var sum = 0f
            for (i in v.indices) sum += target[i] * v[i]
            sum.coerceIn(-1f, 1f)
        }
    }

    override fun close() = session.close()
}
