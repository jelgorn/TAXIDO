package eu.taxido.mobile.feature.offers

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import eu.taxido.mobile.R
import eu.taxido.mobile.core.location.LocationClock
import java.util.UUID

/** Which offers of one signed-in session were already announced, whatever transport delivered them. */
internal class OfferAnnouncements(private val clock: LocationClock) {
    private val announced = mutableSetOf<UUID>()

    /** True when [offers] holds one the driver can answer now and has not heard yet. */
    fun admit(offers: List<OfferView>): Boolean {
        val open = offers.filter { it.canRespond(clock.now(), clock.elapsedNanos()) }
        // Every element has to be recorded, so no short-circuiting here.
        return open.count { announced.add(it.offerId) } > 0
    }
}

/** One short local sound on the notification stream. Main-thread confined; silence is never an error. */
class OfferSound(private val context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attributes).setOnAudioFocusChangeListener { if (it < 0) release() }.build()
    private var player: MediaPlayer? = null

    fun play() {
        // The phone's own silent, vibrate and Do Not Disturb choices win; a call keeps the focus.
        if (audio.ringerMode != AudioManager.RINGER_MODE_NORMAL ||
            notifications.currentInterruptionFilter > NotificationManager.INTERRUPTION_FILTER_ALL) return
        release()
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return
        player = try {
            MediaPlayer.create(context, R.raw.new_offer, attributes, AudioManager.AUDIO_SESSION_ID_GENERATE)
        } catch (_: RuntimeException) { null }
        val current = player ?: return release()
        current.setOnCompletionListener { release() }
        current.setOnErrorListener { _, _, _ -> release(); true }
        try { current.start() } catch (_: IllegalStateException) { release() }
    }

    fun release() {
        player?.release()
        player = null
        audio.abandonAudioFocusRequest(focus)
    }
}
