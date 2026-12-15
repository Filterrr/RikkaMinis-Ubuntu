package android.content

// android.jar constructors throw Stub!; no Android service is needed.
open class Context {
    val applicationContext: Context get() = this
    fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
        error("Unexpected Android preference access in Runner harness")
    companion object { const val MODE_PRIVATE = 0 }
}
