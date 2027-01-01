package com.kongeskog.inkwell

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first

/**
 * "Update all": starts the install of each of [keys] in turn, and the next one only when the one
 * before has ended, since there is one installer and Android shows one prompt at a time.
 *
 * One that fails, or that is cancelled, is left behind and the rest go on. A question in a dialog
 * (checksum or signature mismatch) is waited for. Without the permission to install, nothing would
 * work, so it ends there.
 *
 * [onWaiting] is told what is still to come after the one being installed.
 */
internal suspend fun runUpdateQueue(
    keys: List<String>,
    states: Flow<InstallState>,
    start: (String) -> Unit,
    onWaiting: (List<String>) -> Unit,
    onFailed: (appKey: String, message: String) -> Unit,
) {
    keys.forEachIndexed { i, key ->
        onWaiting(keys.drop(i + 1))
        start(key)
        when (val end = states.first { hasEnded(it) }) {
            is InstallState.NeedsInstallPermission -> {
                onWaiting(emptyList())
                return
            }
            is InstallState.Failed -> onFailed(key, end.message)
            else -> Unit
        }
    }
}

private fun hasEnded(s: InstallState): Boolean =
    !Installer.isBusy(s) && s !is InstallState.ChecksumMismatch && s !is InstallState.SignatureConflict
