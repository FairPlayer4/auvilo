package com.avlreminder

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowLooper

/** The helpers of the glue tests themselves. */
@RunWith(AndroidJUnit4::class)
class TestClockTest {
    // A screen holds the engine and needs the main thread to go on, while work of the graph waits for the
    // engine: settle must keep the main thread going, or the build hangs for good (2026-12-24).
    @Test
    fun `settle haengt nicht, wenn ein Bildschirm die Engine haelt`() {
        val graph = ApplicationProvider.getApplicationContext<Context>().graph
        graph.settle()
        val done = mutableListOf<String>()
        CoroutineScope(Dispatchers.Main).launch {
            graph.withEngine {
                withContext(Dispatchers.Default) { delay(200) }
                done += "screen"
            }
        }
        ShadowLooper.idleMainLooper()
        graph.scope.launch { graph.withEngine { done += "graph" } }
        graph.settle()
        assertEquals(listOf("screen", "graph"), done)
    }
}
