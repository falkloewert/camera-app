package de.falkloewert.cameraapp.v2.agent

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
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
        // Any `mal` goes to the series, which refuses 0, negatives and a `--es` instead of `--ei` (read as 0 here).
        val series = intent.hasExtra("mal")
        val control = AgentBridge.target
        val answer = when {
            !PreferencesDeveloperStore(context).load().agentControlOn -> AgentAnswer.developerOff
            control == null -> AgentAnswer.notOpen
            // Series and waiting (#188) run over several main-thread steps; the broadcast stays open until the answer.
            cmd == "warte" || series -> return later(control, cmd, value, intent)
            // On the main thread: an exception would end the app, maybe in the middle of a recording.
            else -> runCatching { control.handle(cmd, value) }.getOrElse { AgentAnswer.error("intern", "grund" to it.toString()) }
        }
        log(cmd, value, answer)
        // RESULT_OK (-1), not 0: `am broadcast` prints result=0 also when no receiver answered at all.
        resultCode = answer.code
        resultData = answer.json
    }

    private fun later(control: AgentControl, cmd: String?, value: String?, intent: Intent) {
        val pending = goAsync()
        var sent = false
        val reply = { answer: AgentAnswer ->
            if (!sent) {
                sent = true
                try {
                    log(cmd, value, answer)
                    pending.resultCode = answer.code
                    pending.resultData = answer.json
                } finally {
                    pending.finish()
                }
            }
        }
        val ticker = MainTicker { reply(AgentAnswer.error("intern", "grund" to it.toString())) }
        val open = { AgentBridge.target === control }
        // The first step too goes through the ticker, behind the same catch as the later ones.
        ticker.after(0) {
            if (cmd == "warte") {
                control.await(intent.getStringExtra("auf"), intent.getIntExtra("max", DEFAULT_WAIT_MS), ticker, open, reply)
            } else {
                control.series(cmd, value, intent.getIntExtra("mal", 0), intent.getIntExtra("abstand", 0), ticker, open, reply)
            }
        }
    }

    private fun log(cmd: String?, value: String?, answer: AgentAnswer) = Log.i(TAG, "$cmd ${value.orEmpty()} -> ${answer.json}")

    private val AgentAnswer.code get() = if (ok) Activity.RESULT_OK else 1

    /** Steps on the main thread, so the camera works on between them; an exception answers „intern“ instead of ending the app. */
    private class MainTicker(private val onError: (Throwable) -> Unit) : AgentTicker {
        private val handler = Handler(Looper.getMainLooper())

        override fun now() = SystemClock.uptimeMillis()

        override fun after(delayMs: Long, block: () -> Unit) {
            handler.postDelayed({ runCatching(block).onFailure(onError) }, delayMs)
        }
    }

    private companion object {
        const val TAG = "AgentSteuerung"
        const val DEFAULT_WAIT_MS = 5_000
    }
}

/** The visible activity's [AgentControl]; set between its onStart and onStop, else commands find the app not open. */
object AgentBridge {
    @Volatile
    var target: AgentControl? = null
}
