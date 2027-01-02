package com.nik.voiceassistant.data.macro

import android.content.Context
import android.util.Log
import com.nik.voiceassistant.tools.DeviceToolExecutor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Runs a macro a sensor trigger matched (notification, call, charger, Wi-Fi…), shared by every
 * listener so none of them duplicates this. A Replay macro runs off the AI entirely (fast, offline).
 * One with nothing recorded yet (AlwaysAsk, or an empty Replay) needs a live AI turn, which only
 * VoiceSession can drive (it owns the model connection and the UI); onAgentGoalRequested is how a
 * background listener hands that off without depending on VoiceSession directly.
 */
object MacroDispatch {
    private const val TAG = "MacroDispatch"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Set once by VoiceSession. Runs `instruction` live (the same as the user having said it). */
    @Volatile var onAgentGoalRequested: ((instruction: String) -> Unit)? = null

    /** Optional lazy initializer (wired in ShivApplication) to wake VoiceSession in background runs. */
    @Volatile var ensureSessionReady: ((Context) -> Unit)? = null

    private const val MAX_PENDING_GOALS = 16
    private val pendingGoals = java.util.concurrent.ConcurrentLinkedQueue<String>()

    // A burst of events for the same macro (several notifications from one app, a flaky call-state
    // callback firing twice) only runs it once
    private val lastRunAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private const val DEBOUNCE_MS = 30_000L

    /** True once per macro per DEBOUNCE_MS window; false (and does nothing else) the rest of the time. */
    private fun shouldRun(macroId: String): Boolean {
        val now = System.currentTimeMillis()
        val last = lastRunAt.put(macroId, now) ?: 0L
        return now - last >= DEBOUNCE_MS
    }

    fun run(context: Context, macro: Macro, executor: DeviceToolExecutor, triggerData: Map<String, String> = emptyMap()) {
        if (!shouldRun(macro.id)) return
        val unmet = macro.constraints.firstOrNull { !it.isMet(context) }
        if (unmet != null) {
            Log.i(TAG, "Macro '${macro.title}' skipped: constraint not met (${unmet.describe()})")
            return
        }
        val instruction = if (triggerData.isEmpty()) macro.instruction else buildString {
            appendLine(macro.instruction)
            appendLine()
            appendLine("--- Trigger context ---")
            triggerData.forEach { (k, v) -> appendLine("$k: $v") }
            if (triggerData.containsKey("from") || triggerData.containsKey("app")) {
                appendLine("Tip: To reply to this message headlessly without opening the app or waking the screen, call reply_notification.")
            }
        }
        when (val action = macro.action) {
            is Action.Replay -> if (action.steps.isNotEmpty()) {
                scope.launch {
                    val result = MacroEngine.replay(context, macro, executor)
                    if (!result.ok) {
                        Log.i(TAG, "Replay of a triggered macro failed; asking the AI to do it live")
                        askAi(context, instruction)
                    }
                }
            } else askAi(context, instruction)
            Action.AlwaysAsk -> askAi(context, instruction)
        }
    }

    internal fun askAi(context: Context?, instruction: String) {
        val handler = onAgentGoalRequested
        if (handler != null) {
            handler(instruction)
            return
        }
        while (pendingGoals.size >= MAX_PENDING_GOALS) {
            pendingGoals.poll()
        }
        pendingGoals.offer(instruction)
        if (context != null) {
            runCatching { ensureSessionReady?.invoke(context.applicationContext) }
                .onFailure { logWarn("Failed waking VoiceSession for macro: ${it.message}") }
        }
        if (onAgentGoalRequested != null) {
            drainPendingGoals()
        } else {
            logWarn("Queued live macro goal (${pendingGoals.size} pending) until VoiceSession is ready")
        }
    }

    private fun logWarn(msg: String) {
        runCatching { Log.w(TAG, msg) }
    }

    fun drainPendingGoals(): Int {
        val handler = onAgentGoalRequested ?: return 0
        var drained = 0
        while (true) {
            val next = pendingGoals.poll() ?: break
            handler(next)
            drained++
        }
        return drained
    }

    internal fun pendingGoalCount(): Int = pendingGoals.size

    internal fun clearPendingGoalsForTest() {
        pendingGoals.clear()
    }
}
