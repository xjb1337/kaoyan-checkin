package com.xjb.kaoyancheckin

import android.content.Context

internal object WidgetNotice {
    private const val PREFERENCES = "widget_notice"
    internal const val MESSAGE = "message"
    private const val MESSAGE_TS = "message_ts"
    private const val EXPIRY_MS = 2 * 60_000L

    fun preferences(context: Context) = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    fun peek(context: Context): String? {
        val prefs = preferences(context)
        val msg = prefs.getString(MESSAGE, null) ?: return null
        val ts = prefs.getLong(MESSAGE_TS, 0L)
        if (ts > 0L && System.currentTimeMillis() - ts > EXPIRY_MS) {
            clear(context)
            return null
        }
        return msg
    }

    fun post(context: Context, message: String) {
        preferences(context).edit()
            .putString(MESSAGE, message)
            .putLong(MESSAGE_TS, System.currentTimeMillis())
            .apply()
    }

    fun clear(context: Context) {
        preferences(context).edit().remove(MESSAGE).remove(MESSAGE_TS).apply()
    }

    fun take(context: Context): String? = peek(context)?.also { clear(context) }
}
