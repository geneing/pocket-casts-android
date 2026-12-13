package au.com.shiftyjelly.pocketcasts.repositories.ads.text.remote

import android.content.Context
import android.content.SharedPreferences
import au.com.shiftyjelly.pocketcasts.utils.log.LogBuffer
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Why one remote request failed, as the banner treats it.
 *
 * The split is not cosmetic: a model that is gone and an account with no credit will not fix
 * themselves, so one such failure is already consistent enough to alert on, while a network or
 * API refusal has to repeat before the app decides the service is down rather than that one
 * request was unlucky.
 */
enum class RemoteSttFailureKind {
    /** OpenRouter no longer serves the model: retired, renamed, or no provider for it left. */
    ModelUnavailable,

    /** The account behind the key has no credit left. */
    OutOfFunds,

    /** The request never reached the provider, timed out, or the provider was too busy. */
    Network,

    /** Any other refusal; [RemoteAsrAlert.status] carries the HTTP status to report the type. */
    Api,
}

/**
 * A remote-transcription problem the app tells the user about: what failed, in what way, and when.
 *
 * It is shown in the same bottom bar the player uses for its own problems, and it stays there until
 * it is dismissed — a pass runs in the background, so the failure may be hours old by the time the
 * app is open. [status] is the HTTP status where there was one, which is what makes an [Api] failure
 * report its type instead of only its message.
 */
data class RemoteAsrAlert(
    val kind: RemoteSttFailureKind,
    val status: Int?,
    val detail: String,
    val atMs: Long,
)

/**
 * What to tell the user when remote transcription keeps failing.
 *
 * Failures never take the remote engine away: every episode gets its own remote attempts, and
 * after [au.com.shiftyjelly.pocketcasts.repositories.ads.text.OnDeviceTranscriptGenerator] has
 * retried that episode enough times it falls back to Parakeet for that episode only. The next
 * episode tries the API again, because the failure that stopped the last one — a dropped
 * connection, a busy provider, an account that has since been topped up — may have nothing to do
 * with it.
 *
 * What this class does instead is count consecutive failures and raise [alert] once they are
 * consistent, so the user learns about a dead model or an empty account instead of only noticing
 * slow transcripts. The alert is persisted, so a failure found by a background pass is still shown
 * on the next launch; failures themselves are counted in memory only.
 */
@Singleton
class RemoteAsrHealth @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val preferences: SharedPreferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    private val _alert = MutableStateFlow(readAlert())
    val alert: StateFlow<RemoteAsrAlert?> = _alert.asStateFlow()

    init {
        // Builds that suspended the engine persistently left this behind; it means nothing now
        // that failures are handled per episode, so drop it rather than let it linger in prefs.
        if (preferences.contains(KEY_SUSPENDED)) {
            preferences.edit().remove(KEY_SUSPENDED).apply()
        }
    }

    /** Requests that failed in a row; a success means the engine works and resets the count. */
    private var consecutiveFailures = 0

    /** The failure kind the user dismissed; it stays quiet until a request succeeds again. */
    private var suppressedKind: RemoteSttFailureKind? = null

    /** One request went through, so the engine is working whatever happened before it. */
    @Synchronized
    fun recordSuccess() {
        consecutiveFailures = 0
        suppressedKind = null
    }

    /**
     * Records one failed request and raises [alert] once the failure is consistent: immediately
     * for a kind that cannot fix itself, after [CONSISTENT_FAILURES] in a row otherwise. The
     * engine itself is never suspended; the caller retries the episode, and only that episode
     * falls back to the device.
     */
    @Synchronized
    fun recordFailure(kind: RemoteSttFailureKind, status: Int?, detail: String) {
        if (kind == suppressedKind) return
        consecutiveFailures++
        val threshold = when (kind) {
            RemoteSttFailureKind.ModelUnavailable, RemoteSttFailureKind.OutOfFunds -> 1
            RemoteSttFailureKind.Network, RemoteSttFailureKind.Api -> CONSISTENT_FAILURES
        }
        if (consecutiveFailures < threshold) {
            LogBuffer.w(TAG, "Remote transcription request failed ($kind, ${consecutiveFailures}x): $detail")
            return
        }
        preferences.edit()
            .putString(KEY_ALERT_KIND, kind.name)
            .putInt(KEY_ALERT_STATUS, status ?: NO_STATUS)
            .putString(KEY_ALERT_DETAIL, detail.take(DETAIL_CHARS))
            .putLong(KEY_ALERT_AT, System.currentTimeMillis())
            .apply()
        val alert = RemoteAsrAlert(
            kind = kind,
            status = status,
            detail = detail.take(DETAIL_CHARS),
            atMs = System.currentTimeMillis(),
        )
        _alert.value = alert
        LogBuffer.w(
            TAG,
            "Remote transcription is failing consistently after $consecutiveFailures failure(s): $kind ${status ?: ""} $detail.",
        )
    }

    /**
     * Hides the banner and keeps that failure kind quiet until a request succeeds; remote
     * attempts continue either way, per episode.
     */
    @Synchronized
    fun dismiss() {
        val current = _alert.value ?: return
        suppressedKind = current.kind
        _alert.value = null
        preferences.edit()
            .remove(KEY_ALERT_KIND)
            .remove(KEY_ALERT_STATUS)
            .remove(KEY_ALERT_DETAIL)
            .remove(KEY_ALERT_AT)
            .apply()
    }

    /** Forgets the failure count and the alert, so the banner's retry starts clean. */
    @Synchronized
    fun resumeRemote() {
        consecutiveFailures = 0
        suppressedKind = null
        _alert.value = null
        preferences.edit()
            .remove(KEY_SUSPENDED)
            .remove(KEY_ALERT_KIND)
            .remove(KEY_ALERT_STATUS)
            .remove(KEY_ALERT_DETAIL)
            .remove(KEY_ALERT_AT)
            .apply()
        LogBuffer.i(TAG, "Remote transcription resumed by the user")
    }

    private fun readAlert(): RemoteAsrAlert? {
        val kind = preferences.getString(KEY_ALERT_KIND, null)
            ?.let { name -> RemoteSttFailureKind.entries.firstOrNull { it.name == name } }
            ?: return null
        val status = preferences.getInt(KEY_ALERT_STATUS, NO_STATUS).takeIf { it != NO_STATUS }
        return RemoteAsrAlert(
            kind = kind,
            status = status,
            detail = preferences.getString(KEY_ALERT_DETAIL, "").orEmpty(),
            atMs = preferences.getLong(KEY_ALERT_AT, 0L),
        )
    }

    private companion object {
        const val TAG = "RemoteAsr"
        const val PREFERENCES = "POCKETCASTS_REMOTE_ASR"
        const val KEY_SUSPENDED = "suspended"
        const val KEY_ALERT_KIND = "alert_kind"
        const val KEY_ALERT_STATUS = "alert_status"
        const val KEY_ALERT_DETAIL = "alert_detail"
        const val KEY_ALERT_AT = "alert_at"

        /** Two refusals in a row is a service that is down, not one request that was unlucky. */
        const val CONSISTENT_FAILURES = 2

        const val NO_STATUS = 0
        const val DETAIL_CHARS = 300
    }
}
