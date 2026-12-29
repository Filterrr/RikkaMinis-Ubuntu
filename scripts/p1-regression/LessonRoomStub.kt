package com.openminis.app.data.db

import android.content.Context

/** Only for the standalone JVM harnesses. Room transactions use Android instrumentation. */
internal object ProjectLessonDatabase {
    fun purge(context: Context, projectId: String) = Unit
}
