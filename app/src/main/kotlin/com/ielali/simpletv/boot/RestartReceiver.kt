package com.ielali.simpletv.boot

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * The alarm Telly sets before it restarts for a restored backup while its own screen is not in
 * front (ADR-037). Receiving it is the point: it starts the process, whose Application puts the
 * backup in place and starts the page again. Nothing is brought to the front, so the YouTube app
 * or whatever else was showing stays.
 */
class RestartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = Unit
}
