package com.robustbluetoothheadsetvoicenotes.router

import android.media.AudioDeviceInfo
import android.media.AudioManager
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.concurrent.Executor

/** JVM tests with a mocked [AudioManager]; the callback executor is injected (no Handler/Looper). */
@OptIn(ExperimentalCoroutinesApi::class)
public class CommunicationRouteControllerTest {
    private val savedMode = AudioManager.MODE_RINGTONE
    private val audioManager: AudioManager = mock()
    private val listeners = mutableListOf<AudioManager.OnCommunicationDeviceChangedListener>()
    private var current: AudioDeviceInfo? = null
    private lateinit var controller: CommunicationRouteController

    private val deviceA = fakeDevice(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, "AA", "A")
    private val deviceB = fakeDevice(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, "BB", "B")

    @Before
    public fun setUp() {
        whenever(audioManager.mode).thenReturn(savedMode)
        whenever(audioManager.communicationDevice).thenAnswer { current }
        doAnswer { invocation ->
            listeners += invocation.getArgument<AudioManager.OnCommunicationDeviceChangedListener>(1)
            Unit
        }.whenever(audioManager).addOnCommunicationDeviceChangedListener(any(), any())
        whenever(audioManager.setCommunicationDevice(any())).thenReturn(true)
        controller = CommunicationRouteController(audioManager, Executor { it.run() })
    }

    @Test
    public fun confirmsWhenCallbackReportsTargetEvenIfDeliveredTwice(): Unit = runTest {
        doAnswer {
            current = deviceA
            // Deliver the matching callback twice: only one completion may win.
            listeners.toList().forEach {
                it.onCommunicationDeviceChanged(deviceA)
                it.onCommunicationDeviceChanged(deviceA)
            }
            true
        }.whenever(audioManager).setCommunicationDevice(deviceA)

        val result = controller.requestRoute(deviceA, timeoutMs = 1_000)

        assertTrue(result is CommunicationRouteController.Result.Confirmed)
        assertEquals(
            "AA",
            (result as CommunicationRouteController.Result.Confirmed).device.address,
        )
        verify(audioManager).setMode(AudioManager.MODE_IN_COMMUNICATION)
        verify(audioManager, never()).setMode(savedMode)
    }

    @Test
    public fun timeoutRestoresModeAndClearsPendingDevice(): Unit = runTest {
        val result = controller.requestRoute(deviceA, timeoutMs = 1_000)

        assertEquals(CommunicationRouteController.Result.Timeout, result)
        verify(audioManager).setMode(AudioManager.MODE_IN_COMMUNICATION)
        verify(audioManager, times(1)).setMode(savedMode)
        verify(audioManager).clearCommunicationDevice()
        verify(audioManager).removeOnCommunicationDeviceChangedListener(any())

        // clear() after a failed request is safe and does not restore twice.
        controller.clear()
        verify(audioManager, times(1)).setMode(savedMode)
    }

    @Test
    public fun requestRejectedRestoresModeWithoutWaiting(): Unit = runTest {
        whenever(audioManager.setCommunicationDevice(any())).thenReturn(false)

        val result = controller.requestRoute(deviceA, timeoutMs = 60_000)

        assertEquals(CommunicationRouteController.Result.RequestRejected, result)
        verify(audioManager, times(1)).setMode(savedMode)
        verify(audioManager).clearCommunicationDevice()
        verify(audioManager).removeOnCommunicationDeviceChangedListener(any())
    }

    @Test
    public fun unreadableTargetIsDeviceUnavailableAndRestoresMode(): Unit = runTest {
        val broken = mock<AudioDeviceInfo>()
        whenever(broken.type).thenThrow(IllegalStateException("device gone"))

        val result = controller.requestRoute(broken, timeoutMs = 1_000)

        assertEquals(CommunicationRouteController.Result.DeviceUnavailable, result)
        verify(audioManager, never()).setCommunicationDevice(any())
        verify(audioManager, times(1)).setMode(savedMode)
    }

    @Test
    public fun alreadyConfirmedShortCircuitsWithoutRequestOrListener(): Unit = runTest {
        current = deviceA

        val result = controller.requestRoute(deviceA, timeoutMs = 1_000)

        assertTrue(result is CommunicationRouteController.Result.Confirmed)
        verify(audioManager, never()).setCommunicationDevice(any())
        verify(audioManager, never()).addOnCommunicationDeviceChangedListener(any(), any())
        // A successful result keeps the communication mode until clear().
        verify(audioManager, never()).setMode(savedMode)
    }

    @Test
    public fun builtInMicClearsDeviceAndKeepsModeUntilClear(): Unit = runTest {
        val result = controller.requestRoute(null, timeoutMs = 1_000)

        assertEquals(CommunicationRouteController.Result.BuiltInMic, result)
        verify(audioManager).clearCommunicationDevice()
        verify(audioManager, never()).setMode(savedMode)
    }

    @Test
    public fun clearRestoresSavedModeExactlyOnce(): Unit = runTest {
        controller.requestRoute(null, timeoutMs = 1_000)
        controller.requestRoute(null, timeoutMs = 1_000) // second request must not re-save the mode

        controller.clear()
        controller.clear()

        verify(audioManager, times(1)).mode // saved once (the getter)
        verify(audioManager, times(1)).setMode(savedMode)
    }

    @Test
    public fun concurrentRequestsAreSerialized(): Unit = runTest {
        val first = async { controller.requestRoute(deviceA, timeoutMs = 1_000) }
        val second = async { controller.requestRoute(deviceB, timeoutMs = 1_000) }

        runCurrent()
        verify(audioManager).setCommunicationDevice(deviceA)
        verify(audioManager, never()).setCommunicationDevice(deviceB)

        advanceTimeBy(1_001)
        runCurrent()
        verify(audioManager).setCommunicationDevice(deviceB)

        assertEquals(CommunicationRouteController.Result.Timeout, first.await())
        assertEquals(CommunicationRouteController.Result.Timeout, second.await())
    }
}
