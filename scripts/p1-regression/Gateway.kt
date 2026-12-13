package com.openminis.app.sandbox.offload
import com.openminis.app.data.model.LLMMessage
import kotlinx.coroutines.*
object ProviderExecutionGateway {
 data class Reply(val text:String)
 sealed class SendResult {class Success(val response:Reply):SendResult();class RemoteFailure(val message:String,val code:Int):SendResult(); class Unavailable(val reason:String):SendResult()}
 data class Request(val query: String, val response: CompletableDeferred<String> = CompletableDeferred())
 val requests = kotlinx.coroutines.channels.Channel<Request>(kotlinx.coroutines.channels.Channel.UNLIMITED)
 suspend fun send(context:android.content.Context,instance:String,model:String,messages:List<LLMMessage>,systemPrompt:String,maxTokens:Int,temperature:Double):SendResult {
   val request = Request(messages.single().content)
   requests.send(request)
   return SendResult.Success(Reply(request.response.await()))
 }
}
