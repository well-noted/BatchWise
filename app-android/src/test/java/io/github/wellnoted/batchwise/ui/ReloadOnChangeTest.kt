package io.github.wellnoted.batchwise.ui

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class ReloadOnChangeTest {
    @Test
    fun aBurstOfChangesWaitsForTheLoadAndFoldsIntoOneReload() = runTest {
        val changes = MutableStateFlow(0L)
        val loads = mutableListOf<Long>()
        var running = 0
        var most = 0
        backgroundScope.launch {
            reloadOnChange(changes) { v ->
                running++
                most = maxOf(most, running)
                loads += v
                delay(100)
                running--
            }
        }
        runCurrent()
        // A sync applies forty batches while the first load runs.
        repeat(40) { changes.value++ }
        advanceTimeBy(150)
        runCurrent()
        assertEquals(listOf(0L, 40L), loads)

        // A lone change later reloads straight away.
        advanceTimeBy(500)
        changes.value++
        runCurrent()
        assertEquals(listOf(0L, 40L, 41L), loads)
        assertEquals(1, most)
    }
}
