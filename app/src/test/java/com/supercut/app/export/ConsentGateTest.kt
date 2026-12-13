package com.supercut.app.export

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ConsentGateTest {

    @Test
    fun `request is shown by the attached launcher and returns the answer`() = runTest {
        val gate = ConsentGate<String>()
        val shown = mutableListOf<String>()
        gate.attach { shown += it }

        val answer = async { gate.request("replace clip.mp4") }
        runCurrent()
        assertEquals(listOf("replace clip.mp4"), shown)

        gate.onResult(true)
        assertTrue(answer.await())
    }

    @Test
    fun `request waits for an Activity and the new Activity's result reaches it`() = runTest {
        val gate = ConsentGate<String>()
        val first: (String) -> Unit = { }
        gate.attach(first)
        gate.detach(first) // Activity destroyed for recreation

        val answer = async { gate.request("replace") }
        runCurrent()
        assertFalse(answer.isCompleted)

        val shown = mutableListOf<String>()
        gate.attach { shown += it } // recreated Activity
        runCurrent()
        assertEquals(listOf("replace"), shown)

        gate.onResult(false)
        assertFalse(answer.await())
    }

    @Test
    fun `detaching an older launcher keeps the current one`() = runTest {
        val gate = ConsentGate<String>()
        val old: (String) -> Unit = { }
        val shown = mutableListOf<String>()
        val current: (String) -> Unit = { shown += it }
        gate.attach(old)
        gate.attach(current)
        gate.detach(old) // old Activity's onDestroy runs after the new onCreate

        val answer = async { gate.request("x") }
        runCurrent()
        assertEquals(listOf("x"), shown)
        gate.onResult(true)
        assertTrue(answer.await())
    }

    @Test
    fun `a launcher that throws counts as not granted`() = runTest {
        val gate = ConsentGate<String>()
        gate.attach { throw IllegalStateException("no activity") }
        assertFalse(gate.request("x"))
    }
}
