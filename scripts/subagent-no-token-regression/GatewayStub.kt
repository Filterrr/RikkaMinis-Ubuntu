package com.openminis.app.sandbox.offload

import android.content.Context
import com.openminis.app.data.model.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList

object ProviderExecutionGateway {
    data class Request(val messages: List<LLMMessage>, val systemPrompt: String?, val maxTokens: Int)
    val requests = CopyOnWriteArrayList<Request>()
    val scripts = ConcurrentLinkedQueue<suspend kotlinx.coroutines.flow.FlowCollector<LLMStreamChunk>.() -> Unit>()
    fun reset() { requests.clear(); scripts.clear() }
    fun enqueue(vararg chunks: LLMStreamChunk) { scripts.add { chunks.forEach { emit(it) } } }
    fun stream(context: Context, instance: ProviderInstance, model: LLMModel,
               messages: List<LLMMessage>, systemPrompt: String?, maxTokens: Int,
               temperature: Double?, tools: List<AgentToolDefinition>, thinkingLevel: ThinkingLevel): Flow<LLMStreamChunk> = flow {
        requests += Request(messages, systemPrompt, maxTokens)
        val script = scripts.poll() ?: error("Unexpected extra provider request #${requests.size}")
        script()
    }
}
