from pathlib import Path
import sys
root=Path(__file__).resolve().parents[2]
out=Path(sys.argv[1])
s=(root/'src/android/app/src/main/java/com/openminis/app/ui/chat/ChatViewModel.kt').read_text()
def method(name):
 start=s.index('    '+name)
 brace=s.index('{',start);level=1;i=brace+1
 while level:
  if s[i]=='{':level+=1
  elif s[i]=='}':level-=1
  i+=1
 return s[start:i]
methods='\n'.join(method(x) for x in ['fun setInputText(', 'internal fun reviseProjectComposer(', 'private fun syncComposerDraft(', 'fun beginNewSessionFromThisChat(', 'suspend fun promoteDraftIfNeeded('])
# Execute the production restore block verbatim, with only the surrounding DB loader isolated.
a=s.index('            val restoreComposerRevision =');b=s.index('            _sessionTitle.value =',a)
restore=s[a:b].replace('return@launch','return')
header='''package audit
import android.content.Context
import com.openminis.app.data.ComposerDraftStore
import com.openminis.app.ui.chat.ComposerInputEffects
import com.openminis.app.data.SessionComposerDraft
import com.openminis.app.data.SessionTitleSanitizer
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import java.sql.DriverManager

class Repo {
 val db=DriverManager.getConnection("jdbc:sqlite::memory:")
 var failInsert=false
 var gate:CompletableDeferred<Unit>?=null
 var inserting=CompletableDeferred<Unit>()
 var updateGate:CompletableDeferred<Unit>?=null
 var updating=CompletableDeferred<Unit>()
 var failUpdate=false
 var rows=0
 init { db.createStatement().use { it.execute("CREATE TABLE sessions (id TEXT PRIMARY KEY, title TEXT, composer_draft TEXT)"); it.execute("CREATE TABLE messages (session_id TEXT, text TEXT)") } }
 data class Session(val composerDraft:String?)
 suspend fun create(text:String?):String {
  inserting.complete(Unit);gate?.await();check(!failInsert){"insert failed"}
  val id="real-${++rows}"
  db.prepareStatement("INSERT INTO sessions VALUES (?,NULL,?)").use {it.setString(1,id);it.setString(2,text);it.executeUpdate()}
  return id
 }
 suspend fun updateComposerDraft(id:String,text:String) {
  updating.complete(Unit);updateGate?.await();check(!failUpdate){"update failed"}
  db.prepareStatement(SessionComposerDraft.UPDATE.replace(":text","?").replace(":id","?")).use {it.setString(1,text);it.setString(2,id);it.executeUpdate()}
 }
 suspend fun getSession(id:String):Session?=db.prepareStatement("SELECT composer_draft FROM sessions WHERE id=?").use {it.setString(1,id);it.executeQuery().use {r->if(r.next())Session(r.getString(1)) else null}}
 suspend fun updateSessionTitleAndCategory(id:String,title:String,category:String?) {
  db.prepareStatement("UPDATE sessions SET title=? WHERE id=?").use {it.setString(1,title);it.setString(2,id);it.executeUpdate()}
 }
 fun messages()=db.createStatement().use {it.executeQuery("SELECT COUNT(*) FROM messages").use {r->r.next();r.getInt(1)}}
}
class DraftVM(val context:Context,val sessionId:String,val chatRepository:Repo) {
 val viewModelScope=CoroutineScope(SupervisorJob()+Dispatchers.Unconfined)
 val isDraft=sessionId.startsWith("__new__")
 var realSessionId=if(isDraft) "" else sessionId
 val _inputText=MutableStateFlow("")
 val _sessionTitle=MutableStateFlow("")
 val _error=MutableStateFlow<String?>(null)
 val _planMode=MutableStateFlow(false)
 val _pendingCaret=MutableStateFlow<Int?>(null)
 var composerRevision=0L
 val _projectComposerRevision=MutableStateFlow(0L)
 var sessionComposerDraftEnabled=false
 var composerWriteJob:Deferred<Unit>?=null
 var newSessionJob:Job?=null
 private val composerInputEffects=ComposerInputEffects(viewModelScope, { _inputText.value }, { text, _ -> syncComposerDraft(text) })
 val MAX_PERSISTED_DRAFT_CHARS=5000
 var modelUserSelected=false
 var thinkingLevelUserSelected=false
 var failMigration=false
 suspend fun ensureSession(composerDraft:String?=null):String {
  if(realSessionId.isNotEmpty())return realSessionId
  realSessionId=chatRepository.create(composerDraft)
  check(!failMigration){"migration failed"}
  return realSessionId
 }
 suspend fun restore() {
'''
footer='''
}
fun main()=runBlocking {
 val context=Context(java.io.File("/tmp"))
 val repo=Repo()
 fun newDraft():DraftVM {val id=ComposerDraftStore.nextDraftId(context);return DraftVM(context,id,repo)}
 val text="  前言\\n"+"完整中文🙂\\n".repeat(2000)+"末尾  "
 var vm=newDraft();vm.setInputText(text)
 var navigated=false
 vm.beginNewSessionFromThisChat {navigated=true}
 vm.newSessionJob!!.join()
 check(navigated);check(repo.messages()==0);check(vm._inputText.value==text)
 val first=vm.realSessionId
 check(repo.getSession(first)!!.composerDraft==text)
 var reopened=DraftVM(context,first,repo);reopened.restore()
 check(reopened._inputText.value==text)
 check(SessionComposerDraft.isVisible(false,0,repo.getSession(first)!!.composerDraft))
 println("PASS promotion + cached/cold VM restore full ${text.length} characters, zero messages, history visible")
 // Save-in-flight: change composer while the insert is blocked.
 vm=newDraft();vm.setInputText("first revision")
 repo.gate=CompletableDeferred();repo.inserting=CompletableDeferred();navigated=false
 vm.beginNewSessionFromThisChat {navigated=true};repo.inserting.await()
 check(!navigated);vm.setInputText(text+"typed during insert")
 repo.gate!!.complete(Unit);vm.newSessionJob!!.join();repo.gate=null
 check(repo.getSession(vm.realSessionId)!!.composerDraft==text+"typed during insert")
 reopened=DraftVM(context,vm.realSessionId,repo);reopened.restore()
 check(reopened._inputText.value==text+"typed during insert")
 println("PASS input during suspended promotion preserved on cold reopen")
 // No release and no navigation on insert failure; retry retains full body.
 vm=newDraft();vm.setInputText(text);repo.failInsert=true;navigated=false
 vm.beginNewSessionFromThisChat {navigated=true};vm.newSessionJob!!.join()
 check(!navigated);check(vm._inputText.value==text)
 check(ComposerDraftStore.restoreText(context,vm.sessionId).isNotEmpty())
 repo.failInsert=false;vm.beginNewSessionFromThisChat {navigated=true};vm.newSessionJob!!.join()
 check(navigated);check(repo.getSession(vm.realSessionId)!!.composerDraft==text)
 println("PASS insert failure retains slot/input and blocks navigation; retry saves full body")
 // Failure after DB insert must preserve body and be retryable without a duplicate row.
 vm=newDraft();vm.setInputText(text);vm.failMigration=true;navigated=false
 vm.beginNewSessionFromThisChat {navigated=true};vm.newSessionJob!!.join()
 check(!navigated);check(ComposerDraftStore.restoreText(context,vm.sessionId).isNotEmpty())
 val count=repo.rows;check(repo.getSession(vm.realSessionId)!!.composerDraft==text)
 vm.failMigration=false;vm.beginNewSessionFromThisChat {navigated=true};vm.newSessionJob!!.join()
 check(navigated);check(repo.rows==count)
 check(ComposerDraftStore.restoreText(context,vm.sessionId).isEmpty())
 println("PASS post-insert ensureSession failure retains slot/body; retry creates no duplicate")
 // Serial writes, followed by the UI send clear, cannot restore an older revision.
 repo.updateGate=CompletableDeferred();repo.updating=CompletableDeferred()
 vm.setInputText("earlier");repo.updating.await();vm.setInputText("later");vm.setInputText("")
 repo.updateGate!!.complete(Unit);vm.composerWriteJob!!.await();repo.updateGate=null
 reopened=DraftVM(context,vm.realSessionId,repo);reopened.restore();check(reopened._inputText.value=="")
 check(repo.getSession(vm.realSessionId)!!.composerDraft=="")
 println("PASS ordered edits + send clear leave no resurrected composer")
 // Failed async update must propagate to new-chat boundary and block navigation.
 vm.setInputText("last good");vm.composerWriteJob!!.await()
 repo.failUpdate=true;navigated=false;vm.beginNewSessionFromThisChat {navigated=true};vm.newSessionJob!!.join()
 check(!navigated);check(repo.getSession(vm.realSessionId)!!.composerDraft=="last good")
 repo.failUpdate=false;vm.beginNewSessionFromThisChat {navigated=true};vm.newSessionJob!!.join();check(navigated)
 println("PASS update failure blocks navigation; next attempt retries successfully")
 reopened=DraftVM(context,first,repo);reopened.setInputText("typed before load");reopened.restore();reopened.composerWriteJob!!.await()
 check(reopened._inputText.value=="typed before load");check(repo.getSession(first)!!.composerDraft=="typed before load")
 println("PASS typing before initial DB restore cannot be overwritten")
 println("All 7 production-method lifecycle regression groups passed")
}
'''
(out/'DraftLifecycle.kt').write_text(header+restore+"\n }\n"+methods+footer)
