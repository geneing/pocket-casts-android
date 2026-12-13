package au.com.shiftyjelly.pocketcasts.repositories.ads.text.remote

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class RemoteAsrHealthTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        preferences().edit().clear().commit()
    }

    @Test
    fun `one network failure does not raise the banner`() {
        val health = RemoteAsrHealth(context)

        health.recordFailure(RemoteSttFailureKind.Network, null, "could not reach OpenRouter")

        assertNull(health.alert.value)
    }

    @Test
    fun `two network failures in a row raise the banner`() {
        val health = RemoteAsrHealth(context)

        health.recordFailure(RemoteSttFailureKind.Network, null, "could not reach OpenRouter")
        health.recordFailure(RemoteSttFailureKind.Network, null, "could not reach OpenRouter")

        assertEquals(RemoteSttFailureKind.Network, health.alert.value?.kind)
    }

    @Test
    fun `a success between failures keeps the banner down`() {
        val health = RemoteAsrHealth(context)

        health.recordFailure(RemoteSttFailureKind.Network, null, "timeout")
        health.recordSuccess()
        health.recordFailure(RemoteSttFailureKind.Network, null, "timeout")

        assertNull(health.alert.value)
    }

    @Test
    fun `a retired model raises the banner on the first failure`() {
        val health = RemoteAsrHealth(context)

        health.recordFailure(RemoteSttFailureKind.ModelUnavailable, 404, "No endpoints found for model")

        assertEquals(RemoteSttFailureKind.ModelUnavailable, health.alert.value?.kind)
        assertEquals(404, health.alert.value?.status)
    }

    @Test
    fun `an empty account raises the banner on the first failure`() {
        val health = RemoteAsrHealth(context)

        health.recordFailure(RemoteSttFailureKind.OutOfFunds, 402, "Insufficient credits")

        assertEquals(RemoteSttFailureKind.OutOfFunds, health.alert.value?.kind)
    }

    @Test
    fun `the banner survives a restart`() {
        RemoteAsrHealth(context).recordFailure(RemoteSttFailureKind.OutOfFunds, 402, "Insufficient credits")

        val restarted = RemoteAsrHealth(context)

        assertEquals(RemoteSttFailureKind.OutOfFunds, restarted.alert.value?.kind)
        assertEquals(402, restarted.alert.value?.status)
        assertEquals("Insufficient credits", restarted.alert.value?.detail)
    }

    @Test
    fun `a legacy suspension flag is cleared on startup`() {
        preferences().edit().putBoolean("suspended", true).commit()

        RemoteAsrHealth(context)

        assertFalse(preferences().contains("suspended"))
    }

    @Test
    fun `dismissing the banner keeps that failure kind quiet until a success`() {
        val health = RemoteAsrHealth(context)
        health.recordFailure(RemoteSttFailureKind.OutOfFunds, 402, "Insufficient credits")

        health.dismiss()

        assertNull(health.alert.value)
        assertNull(RemoteAsrHealth(context).alert.value)
        health.recordFailure(RemoteSttFailureKind.OutOfFunds, 402, "Insufficient credits")
        assertNull(health.alert.value)

        health.recordSuccess()
        health.recordFailure(RemoteSttFailureKind.OutOfFunds, 402, "Insufficient credits")
        assertEquals(RemoteSttFailureKind.OutOfFunds, health.alert.value?.kind)
    }

    @Test
    fun `retrying remote clears the failure count and the banner`() {
        val health = RemoteAsrHealth(context)
        health.recordFailure(RemoteSttFailureKind.Network, null, "could not reach OpenRouter")
        health.recordFailure(RemoteSttFailureKind.Network, null, "could not reach OpenRouter")

        health.resumeRemote()

        assertNull(health.alert.value)
        assertNull(RemoteAsrHealth(context).alert.value)
        health.recordFailure(RemoteSttFailureKind.Network, null, "could not reach OpenRouter")
        assertNull(health.alert.value)
    }

    private fun preferences() = context.getSharedPreferences("POCKETCASTS_REMOTE_ASR", Context.MODE_PRIVATE)
}
