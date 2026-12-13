package au.com.shiftyjelly.pocketcasts.repositories.ads.text

import au.com.shiftyjelly.pocketcasts.repositories.ads.text.parakeet.ParakeetEpisodeTranscriber
import au.com.shiftyjelly.pocketcasts.repositories.ads.text.remote.RemoteEpisodeTranscriber
import au.com.shiftyjelly.pocketcasts.utils.featureflag.Feature
import au.com.shiftyjelly.pocketcasts.utils.featureflag.FeatureFlag
import au.com.shiftyjelly.pocketcasts.utils.log.LogBuffer
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The recogniser the app actually uses: remote whenever [Feature.REMOTE_TRANSCRIPTION] is on and
 * the build has an OpenRouter key, Parakeet otherwise.
 *
 * The choice is made per call rather than at injection so a dev toggle takes effect on the next
 * pass without restarting. Because [version] follows the active engine, flipping the toggle
 * invalidates every transcript recognised by the other one and the queue recognises those episodes
 * again; the ad analysis built on the old cues is reset with them.
 *
 * Remote failures never change this choice. Every episode is offered to the API first; the
 * generator retries that episode a bounded number of times and only then recognises it on the
 * device, through [transcribeOnDevice] with [onDeviceVersion] as its stamp. The next episode
 * starts with the API again, so one episode's failure cannot take the cloud engine away from the
 * rest of the queue.
 */
@Singleton
class SelectingEpisodeTranscriber @Inject constructor(
    private val parakeet: ParakeetEpisodeTranscriber,
    private val remote: RemoteEpisodeTranscriber,
) : EpisodeTranscriber {
    override val version: String get() = active().version

    /** The identity [transcribeOnDevice] stamps its transcripts with. */
    val onDeviceVersion: String get() = parakeet.version

    override fun isAvailable(): Boolean = active().isAvailable()

    override fun availability(podcastLanguage: String?): TranscriptAvailability = active().availability(podcastLanguage)

    /** Whether the on-device engine could start a pass for [podcastLanguage] now. */
    fun availabilityOnDevice(podcastLanguage: String?): TranscriptAvailability = parakeet.availability(podcastLanguage)

    /** True when a pass would upload the audio instead of recognising it on the device. */
    fun isRemoteActive(): Boolean = FeatureFlag.isEnabled(Feature.REMOTE_TRANSCRIPTION) && remote.isAvailable()

    /**
     * Recognises on the device whatever the flag says. Used by the fallback, which has already
     * thrown the remote pass's cues away and must not ask for the remote engine again.
     */
    suspend fun transcribeOnDevice(
        request: TranscriptRequest,
        onModelProgress: (ModelDownloadProgress) -> Unit = {},
        onPartialCues: suspend (List<TranscriptCue>) -> Unit = {},
    ): TranscriptResult = parakeet.transcribe(request, onModelProgress, onPartialCues)

    override suspend fun transcribe(
        request: TranscriptRequest,
        onModelProgress: (ModelDownloadProgress) -> Unit,
        onPartialCues: suspend (List<TranscriptCue>) -> Unit,
    ): TranscriptResult = active().transcribe(request, onModelProgress, onPartialCues)

    private fun active(): EpisodeTranscriber {
        if (!FeatureFlag.isEnabled(Feature.REMOTE_TRANSCRIPTION)) return parakeet
        if (!remote.isAvailable()) {
            if (!reportedMissingKey) {
                reportedMissingKey = true
                LogBuffer.w(TAG, "Remote transcription is on but no OpenRouter key is configured; recognising on device")
            }
            return parakeet
        }
        return remote
    }

    @Volatile
    private var reportedMissingKey = false

    private companion object {
        const val TAG = "RemoteAsr"
    }
}
