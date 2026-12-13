package de.falkloewert.cameraapp.v2.agent

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import de.falkloewert.cameraapp.v2.PreferencesDeveloperStore

/**
 * Receives the agent control's adb broadcasts (#151, docs/agent-steuerung.md). The manifest guards it with
 * `android.permission.DUMP`, which the adb shell holds and normal apps cannot get; on top it answers nothing but
 * „entwickler-aus“ while the switch in Info & Hilfe is off.
 */
class AgentSteuerung : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val cmd = intent.getStringExtra("cmd")
        val value = intent.getStringExtra("wert")
        val answer = when {
            !PreferencesDeveloperStore(context).load().agentControlOn -> AgentAnswer.developerOff
            // On the main thread: an exception would end the app, maybe in the middle of a recording.
            else -> runCatching { AgentBridge.target?.handle(cmd, value) ?: AgentAnswer.notOpen }
                .getOrElse { AgentAnswer.error("intern", "grund" to it.toString()) }
        }
        Log.i(TAG, "$cmd ${value.orEmpty()} -> ${answer.json}")
        // RESULT_OK (-1), not 0: `am broadcast` prints result=0 also when no receiver answered at all.
        resultCode = if (answer.ok) Activity.RESULT_OK else 1
        resultData = answer.json
    }

    private companion object {
        const val TAG = "AgentSteuerung"
    }
}

/** The visible activity's [AgentControl]; set between its onStart and onStop, else commands find the app not open. */
object AgentBridge {
    @Volatile
    var target: AgentControl? = null
}
