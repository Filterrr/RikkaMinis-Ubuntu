package com.openminis.app.data.db

import android.content.Context

/** Host-only retirement dependency. Actual Room is compiled by the API35 database gate. */
internal object ProjectReplyDatabase {
    fun purge(context: Context, projectId: String) = Unit
}
