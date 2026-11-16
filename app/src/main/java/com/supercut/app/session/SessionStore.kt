package com.supercut.app.session

import android.content.Context
import android.content.SharedPreferences

interface SessionRepository {
    fun save(snapshot: SessionSnapshot)
    fun load(): SessionSnapshot?
    fun clear()
}

class SessionStore(context: Context) : SessionRepository {

    private val prefs: SharedPreferences = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun save(snapshot: SessionSnapshot) {
        prefs.edit()
            .putString(KEY_SNAPSHOT, SessionCodec.encode(snapshot))
            .apply()
    }

    override fun load(): SessionSnapshot? {
        val raw = prefs.getString(KEY_SNAPSHOT, null)
        return SessionCodec.decode(raw)
    }

    override fun clear() {
        prefs.edit().remove(KEY_SNAPSHOT).apply()
    }

    companion object {
        private const val PREFS_NAME = "supercut_session"
        private const val KEY_SNAPSHOT = "active_snapshot"
    }
}
