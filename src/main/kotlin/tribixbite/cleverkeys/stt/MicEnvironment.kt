package tribixbite.cleverkeys.stt

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi

/** Asks other apps to be quiet while the microphone listens ([MicrophoneCapture]). */
interface MicFocus {
    /** Before the recorder starts. A refusal changes nothing: dictation goes on over the sound. */
    fun take()

    /** Once per [take], from any thread. */
    fun release()

    object None : MicFocus {
        override fun take() = Unit
        override fun release() = Unit
    }
}

/**
 * Audio focus, exclusive and transient: music and podcasts pause and notification sounds wait, so
 * the recogniser does not hear them, and they resume afterwards. Needs no permission. Losing the
 * focus does not end a dictation; a call that takes the microphone does ([MicSilenceWatch]).
 *
 * One instance per listening period.
 */
class AudioManagerMicFocus(context: Context) : MicFocus {

    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    /** The platform identifies a focus holder by its listener. */
    private val listener = AudioManager.OnAudioFocusChangeListener { }

    /** The [AudioFocusRequest] to give back (API 26+). */
    private var request: Any? = null

    @Synchronized
    override fun take() {
        val manager = audio ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                request = requestExclusive(manager)
            } else {
                @Suppress("DEPRECATION")
                manager.requestAudioFocus(listener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Audio focus not requested: ${e.message}")
        }
    }

    @Synchronized
    override fun release() {
        val manager = audio ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                (request as? AudioFocusRequest)?.let(manager::abandonAudioFocusRequest)
                request = null
            } else {
                @Suppress("DEPRECATION")
                manager.abandonAudioFocus(listener)
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Audio focus not given back: ${e.message}")
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun requestExclusive(manager: AudioManager): AudioFocusRequest {
        val r = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setOnAudioFocusChangeListener(listener)
            .build()
        manager.requestAudioFocus(r)
        return r
    }

    private companion object {
        const val TAG = "VoiceInput"
    }
}

/** Tells when the system feeds a recorder zeros because something else has the microphone. */
fun interface MicSilenceWatch {
    /**
     * Report to [onSilenced], on any thread, whenever [record] starts (true) or stops (false)
     * being silenced, until the result is closed. Null when the platform does not tell.
     */
    fun watch(record: AudioRecord, onSilenced: (Boolean) -> Unit): AutoCloseable?

    /** [AudioRecord.registerAudioRecordingCallback] (API 29); nothing below that. */
    object Platform : MicSilenceWatch {
        override fun watch(record: AudioRecord, onSilenced: (Boolean) -> Unit): AutoCloseable? =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) register(record, onSilenced) else null

        @RequiresApi(Build.VERSION_CODES.Q)
        private fun register(record: AudioRecord, onSilenced: (Boolean) -> Unit): AutoCloseable? {
            val callback = object : AudioManager.AudioRecordingCallback() {
                // A recorder's own callback lists that recorder only.
                override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) =
                    onSilenced(configs.any { it.isClientSilenced })
            }
            return try {
                record.registerAudioRecordingCallback(Runnable::run, callback)
                AutoCloseable {
                    try {
                        record.unregisterAudioRecordingCallback(callback)
                    } catch (e: RuntimeException) {
                        Log.w("VoiceInput", "Recording callback not removed: ${e.message}")
                    }
                }
            } catch (e: RuntimeException) {
                Log.w("VoiceInput", "No recording callback: ${e.message}")
                null
            }
        }
    }
}
