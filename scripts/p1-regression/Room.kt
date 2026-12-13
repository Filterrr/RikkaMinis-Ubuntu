package androidx.room
@Target(AnnotationTarget.FIELD) annotation class ColumnInfo(val name:String)
annotation class Entity(val tableName:String,val indices:Array<Index> = [],val primaryKeys:Array<String> = [])
annotation class Index(val value:Array<String>,val unique:Boolean=false,val name:String="")
annotation class PrimaryKey
annotation class Dao
annotation class Query(val value:String)
annotation class Insert(val onConflict:Int)
annotation class Update
object OnConflictStrategy { const val ABORT=0; const val REPLACE=1 }
