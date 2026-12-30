package com.melisma.app.car

import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import androidx.car.app.connection.CarConnection
import com.melisma.app.AppContainer
import com.melisma.app.media.MediaNotificationListener
import com.melisma.app.media.PlaybackPosition
import com.melisma.app.media.PlayerSnapshot
import com.melisma.app.media.Transport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The lyrics in the music card beside the map.
 *
 * A small car screen shows two things at once only on Android Auto's own dashboard: a map, and a card
 * for a music app. So this is one, as far as the car can tell: a session whose title is the line being
 * sung and whose artist is the line after it. It plays nothing. The buttons are passed on to the
 * player the lyrics follow, which goes on playing exactly as it was.
 *
 * The session is active only while a car is connected. Android Auto shows a
 * page of the card for any session that plays, so it needs no media service of ours.
 */
class CarCard(private val context: Context, private val container: AppContainer) {

    private val scope: CoroutineScope = MainScope()
    @Volatile
    private var showing: Job? = null

    private val session by lazy { MediaSession(context, "MelismaCarCard").apply { setCallback(Buttons()) } }

    /** What the card shows, compared so that it is only sent when it changes. */
    private data class Card(val title: String, val beneath: String, val track: PlayerSnapshot?)

    /** Follow the car for as long as the process lives. Main thread only. */
    fun watch() {
        CarConnection(context).type.observeForever { type ->
            if (type == CarConnection.CONNECTION_TYPE_PROJECTION) start() else stop()
        }
    }

    private fun start() {
        if (showing != null) return
        MediaNotificationListener.rebind(context)
        container.media.refresh()
        container.media.start()
        showing = scope.launch {
            var shown: Card? = null
            while (true) {
                val wanted = container.settings.current.carLyricsCard
                if (session.isActive != wanted) session.isActive = wanted
                val snapshot = container.media.snapshot.value
                val next = card(snapshot)
                if (next != shown) session.setMetadata(next.metadata(snapshot))
                shown = next
                publish(snapshot)
                delay(TICK_MS)
            }
        }
    }

    private fun stop() {
        showing?.cancel() ?: return
        showing = null
        published = null
        session.isActive = false
    }

    /** Whether a car is connected, which needs the notification listener kept. */
    val active: Boolean get() = showing != null

    private fun card(snapshot: PlayerSnapshot): Card {
        val track = snapshot.track
        val settings = container.settings.current
        val glance = CarGlance.of(
            state = container.lyrics.state.value,
            hasTrack = snapshot.hasTrack,
            permissionGranted = container.media.permissionGranted.value,
            positionMs = snapshot.playback.currentMs() + settings.carOffsetFor(track?.cacheKey),
            settings = settings,
        )
        // Everything but the position and the buttons, which are the state's business.
        val song = PlayerSnapshot(track = track, artwork = snapshot.artwork)
        if (glance is CarGlance.Now) {
            return Card(glance.line ?: INSTRUMENTAL, glance.beneath ?: glance.next.orEmpty(), song)
        }
        return Card(track?.title.orEmpty(), track?.artist.orEmpty(), song)
    }

    private fun Card.metadata(snapshot: PlayerSnapshot): MediaMetadata = MediaMetadata.Builder()
        .putString(MediaMetadata.METADATA_KEY_TITLE, title)
        .putString(MediaMetadata.METADATA_KEY_ARTIST, beneath)
        .putLong(MediaMetadata.METADATA_KEY_DURATION, snapshot.playback.durationMs)
        .apply { snapshot.artwork?.let { putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it) } }
        .build()

    private var published: Triple<PlaybackPosition, Transport, Boolean>? = null

    /** Sent when the player has reported something new. */
    private fun publish(snapshot: PlayerSnapshot) {
        val playback = snapshot.playback
        val next = Triple(playback, snapshot.transport, snapshot.hasTrack)
        if (next == published) return
        published = next

        // No seeking: Android Auto swaps previous and next for ten-second jumps when it is offered.
        var actions = 0L
        if (snapshot.transport.playPause) {
            actions = actions or PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE
        }
        if (snapshot.transport.skipNext) actions = actions or PlaybackState.ACTION_SKIP_TO_NEXT
        if (snapshot.transport.skipPrevious) actions = actions or PlaybackState.ACTION_SKIP_TO_PREVIOUS
        val state = when {
            !snapshot.hasTrack -> PlaybackState.STATE_NONE
            playback.isPlaying -> PlaybackState.STATE_PLAYING
            else -> PlaybackState.STATE_PAUSED
        }
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(actions)
                .setState(state, playback.currentMs(), if (playback.isPlaying) playback.speed else 0f)
                .build(),
        )
    }

    private inner class Buttons : MediaSession.Callback() {
        override fun onPlay() {
            if (!container.media.snapshot.value.playback.isPlaying) container.media.togglePlayPause()
        }

        override fun onPause() {
            if (container.media.snapshot.value.playback.isPlaying) container.media.togglePlayPause()
        }

        override fun onSkipToNext() = container.media.skipNext()
        override fun onSkipToPrevious() = container.media.skipPrevious()
    }

    private companion object {
        const val INSTRUMENTAL = "♪"
        const val TICK_MS = 250L
    }
}
