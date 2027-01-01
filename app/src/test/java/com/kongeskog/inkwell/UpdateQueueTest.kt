package com.kongeskog.inkwell

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateQueueTest {
    private val state = MutableStateFlow<InstallState>(InstallState.Idle)
    private val started = ArrayList<String>()
    private val failed = LinkedHashMap<String, String>()
    private var waiting: List<String>? = null

    private fun run(vararg keys: String) = CoroutineScope(Dispatchers.Unconfined).launch {
        runUpdateQueue(
            keys = keys.toList(),
            states = state,
            start = {
                started += it
                state.value = InstallState.Downloading(it, 0, -1, null)
            },
            onWaiting = { waiting = it },
            onFailed = { key, message -> failed[key] = message },
        )
    }

    @Test
    fun theNextStartsOnlyWhenTheOneBeforeHasEnded() {
        val job = run("a", "b")
        assertEquals(listOf("a"), started)
        assertEquals(listOf("b"), waiting)
        state.value = InstallState.Verifying("a")
        state.value = InstallState.Installing("a")
        assertEquals(listOf("a"), started)
        state.value = InstallState.Succeeded("a", "pkg.a", "1.0")
        assertEquals(listOf("a", "b"), started)
        assertEquals(emptyList<String>(), waiting)
        assertFalse(job.isCompleted)
        state.value = InstallState.Idle
        assertTrue(job.isCompleted)
    }

    @Test
    fun aFailedOrCancelledOneIsLeftBehind() {
        val job = run("a", "b", "c")
        state.value = InstallState.Failed("a", "No network")
        state.value = InstallState.Cancelled("b")
        assertEquals(listOf("a", "b", "c"), started)
        state.value = InstallState.Succeeded("c", "pkg.c", "1.0")
        assertTrue(job.isCompleted)
        assertEquals(mapOf("a" to "No network"), failed)
    }

    @Test
    fun aQuestionIsWaitedFor() {
        run("a", "b")
        state.value = InstallState.SignatureConflict("a", "pkg.a", "Different signature")
        assertEquals(listOf("a"), started)
        state.value = InstallState.Idle
        assertEquals(listOf("a", "b"), started)
    }

    @Test
    fun withoutThePermissionNothingElseIsStarted() {
        val job = run("a", "b")
        state.value = InstallState.NeedsInstallPermission("a")
        assertTrue(job.isCompleted)
        assertEquals(listOf("a"), started)
        assertEquals(emptyList<String>(), waiting)
    }
}
