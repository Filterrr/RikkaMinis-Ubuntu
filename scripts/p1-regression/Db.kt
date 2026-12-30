package com.openminis.app.data.db

import com.openminis.app.artifacts.ArtifactSchema
import com.openminis.app.project.ProjectSchema
import com.openminis.app.workflow.WorkflowSchema
import androidx.room.*
import java.sql.*
import java.lang.reflect.Proxy
import kotlin.reflect.*
import kotlin.reflect.jvm.*
import kotlin.reflect.full.*
import java.util.concurrent.CountDownLatch

// Thin JDBC fixture. Invoke SQL from the real @Query attributes and the real migration DDL,
// not a reimplementation of which records should be returned. No app or live data.
class AppDatabase private constructor() {
    companion object { private val instance by lazy {AppDatabase()}; fun getInstance(c:android.content.Context)=instance }
    val sql=DriverManager.getConnection("jdbc:sqlite::memory:")
    init {
        sql.createStatement().use { st ->
            st.execute("CREATE TABLE sessions (id TEXT PRIMARY KEY,title TEXT,category TEXT)")
            for(q in ProjectSchema.statements+ProjectSchema.v22Statements+ArtifactSchema.statements+WorkflowSchema.statements) st.execute(q)
            st.execute(ProjectSchema.addBindingEpoch)
        }
    }
    private val project=proxy(ProjectDao::class.java)
    private val artifact=proxy(ArtifactDao::class.java)
    private val workflow=proxy(WorkflowDao::class.java)
    private val chat=ChatDao(sql,project)
    fun projectDao()=project
    fun artifactDao()=artifact
    fun workflowDao()=workflow
    fun chatDao()=chat
    @Volatile var pauseVersion=false
    val inserting=CountDownLatch(1); val resume=CountDownLatch(1)
    private fun col(k:KClass<*>,n:String):String=k.java.getDeclaredField(n).getAnnotation(ColumnInfo::class.java)?.name ?: n
    private fun fromRow(k:KClass<*>,rs:ResultSet):Any {
        if(k==Int::class) return rs.getInt(1)
        if(k==String::class) return rs.getString(1)
        val ctor=k.primaryConstructor!!
        return ctor.callBy(ctor.parameters.associateWith { p ->
            val v=rs.getObject(col(k,p.name!!))
            if(v==null) null else when(p.type.classifier){
                Long::class -> (v as Number).toLong()
                Int::class -> (v as Number).toInt()
                Boolean::class -> (v as Number).toInt()!=0
                else -> v
            }
        })
    }
    // The barrier runs before SQL and never changes the database response.
    @Volatile var beforeFailedRun: (() -> Unit)? = null
    private fun <T> proxy(iface:Class<T>):T=iface.cast(Proxy.newProxyInstance(iface.classLoader, arrayOf(iface)){ _,method,args ->
        if(method.name=="toString") return@newProxyInstance iface.name
        if (iface == WorkflowDao::class.java && method.name == "updateRun" && args[1] == "FAILED") {
            beforeFailedRun?.invoke()
        }
        val insert=method.getAnnotation(Insert::class.java)
        val fn=method.kotlinFunction!!
        val bindings=mutableListOf<Any?>()
        val query=if(insert!=null){
            val entity=args[0]!!; val k=entity::class
            if(pauseVersion && k==ArtifactVersionEntity::class) {inserting.countDown(); check(resume.await(10,java.util.concurrent.TimeUnit.SECONDS))}
            val cols=k.primaryConstructor!!.parameters.map { p ->
                val n=p.name!!; bindings+=k.java.getDeclaredField(n).let{it.isAccessible=true;it.get(entity)}; col(k,n)
            }
            val modifier=if(insert.onConflict==OnConflictStrategy.REPLACE) "OR REPLACE" else "OR ABORT"
            "INSERT $modifier INTO ${k.java.getAnnotation(Entity::class.java).tableName} (${cols.joinToString()}) VALUES (${cols.joinToString { "?" }})"
        }else{
            val expr=method.getAnnotation(Query::class.java)?.value ?: error("Unexpected method $method")
            val names=fn.valueParameters.map{it.name}
            Regex(":([A-Za-z0-9_]+)").replace(expr) { m -> bindings.add(args[names.indexOf(m.groupValues[1])]); "?" }
        }
        synchronized(sql){
            sql.prepareStatement(query).use { stmt ->
                bindings.forEachIndexed { idx,v->stmt.setObject(idx+1,v) }
                val type=fn.returnType
                if(query.startsWith("SELECT")) stmt.executeQuery().use { rs ->
                    if(type.classifier==List::class) buildList<Any> {while(rs.next())add(fromRow(type.arguments.single().type!!.classifier as KClass<*>,rs))}
                    else if(rs.next()) fromRow(type.classifier as KClass<*>,rs) else null
                } else {
                    val n=stmt.executeUpdate()
                    if(type.classifier==Int::class) n else Unit
                }
            }
        }
    })
}

data class ChatSessionEntity(val id:String,val title:String?,val projectId:String?)
class ChatDao(val sql:Connection,val projectDao:ProjectDao) {
    fun createEmpty():String { val id=java.util.UUID.randomUUID().toString();sql.prepareStatement("INSERT INTO sessions(id) VALUES(?)").use{it.setString(1,id);it.executeUpdate()};return id }
    fun updateSessionTitleAndCategory(id:String,title:String,category:String?){sql.prepareStatement("UPDATE sessions SET title=?, category=? WHERE id=?").use{it.setString(1,title);it.setString(2,category);it.setString(3,id);it.executeUpdate()}}
    fun getSession(id:String):ChatSessionEntity?=sql.prepareStatement("SELECT * FROM sessions WHERE id=?").use{it.setString(1,id);it.executeQuery().use{rs->if(rs.next())ChatSessionEntity(id,rs.getString("title"),rs.getString("project_id")) else null}}
}
