package androidx.lifecycle
import kotlinx.coroutines.*
open class ViewModel { val scope=CoroutineScope(SupervisorJob()+Dispatchers.Unconfined) }
val ViewModel.viewModelScope get()=scope
