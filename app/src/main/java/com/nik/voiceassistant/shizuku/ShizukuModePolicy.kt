package com.nik.voiceassistant.shizuku

/**
 * Tracks whether this UID-2000 Shizuku process holds an active AudioService mode lock.
 *
 * Android's AudioService maintains a per-(PID, IBinder) mode stack. Restoring a saved
 * `prevMode` like MODE_IN_CALL or MODE_IN_COMMUNICATION pushes UID 2000 onto that stack
 * permanently, pinning the phone in earpiece routing even after calls finish.
 * A caller MUST pass MODE_NORMAL (0) to pop its own mode entry cleanly.
 */
class ShizukuModePolicy {
    companion object {
        const val MODE_NORMAL = 0
    }

    @Volatile
    var modeLockHeld: Boolean = false
        private set

    /** Call whenever AudioService.setMode(mode, ...) is invoked by this process. */
    fun onModeRequested(mode: Int) {
        modeLockHeld = mode != MODE_NORMAL
    }

    /**
     * Returns MODE_NORMAL (0) when a release call to AudioService.setMode should be made
     * (and clears internal state), or null if no release call is necessary.
     */
    fun releaseModeTarget(force: Boolean = false): Int? {
        if (!modeLockHeld && !force) return null
        modeLockHeld = false
        return MODE_NORMAL
    }
}
