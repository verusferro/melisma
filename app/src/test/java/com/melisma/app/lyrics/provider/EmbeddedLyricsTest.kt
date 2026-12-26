package com.melisma.app.lyrics.provider

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import com.melisma.app.lyrics.model.LyricsKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Finding the playing song in the phone's library, and the lyrics in its tags. Words invented. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EmbeddedLyricsTest {

    @get:Rule
    val folder = TemporaryFolder()

    private data class Song(val title: String, val artist: String, val durationMs: Long, val file: File)

    private class Library : ContentProvider() {
        val songs = mutableListOf<Song>()
        override fun onCreate() = true
        override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor =
            MatrixCursor(p!!).apply {
                songs.forEachIndexed { id, song ->
                    if (song.durationMs in a!![0].toLong()..a[1].toLong()) {
                        newRow()
                            .add(MediaStore.Audio.Media._ID, id.toLong())
                            .add(MediaStore.Audio.Media.TITLE, song.title)
                            .add(MediaStore.Audio.Media.ARTIST, song.artist)
                            .add(MediaStore.Audio.Media.DURATION, song.durationMs)
                            .add(MediaStore.Audio.Media.VOLUME_NAME, "external_primary")
                            .add(MediaStore.Audio.Media.RELATIVE_PATH, "Music/Paper Fleet/")
                            .add(MediaStore.Audio.Media.DISPLAY_NAME, "01. Tin River.flac")
                    }
                }
            }
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
            ParcelFileDescriptor.open(songs[ContentUris.parseId(uri).toInt()].file, ParcelFileDescriptor.MODE_READ_ONLY)
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<String>?) = 0
    }

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val library = Library()
    private val synced = "[00:01.00]paper boats\n[00:03.50]on a tin river"

    @Before
    fun library() {
        File(context.filesDir, "local-lyrics").deleteRecursively()
        library.attachInfo(context, ProviderInfo().apply { authority = MediaStore.AUTHORITY })
        ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, library)
    }

    private fun flac(vararg comments: String): ByteArray {
        fun le(value: Int) = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()
        fun block(type: Int, body: ByteArray) = ByteBuffer.allocate(4).putInt((type shl 24) or body.size).array() + body
        val tags = ByteArrayOutputStream().apply {
            write(le(4)); write("test".toByteArray())
            write(le(comments.size))
            comments.forEach { it.toByteArray().let { bytes -> write(le(bytes.size)); write(bytes) } }
        }.toByteArray()
        // Cover art first, as many taggers write it.
        return "fLaC".toByteArray() + block(0, ByteArray(34)) + block(6, ByteArray(5_000)) +
            block(4, tags) + block(0x81, ByteArray(8))
    }

    private fun mp3(version: Int, body: ByteArray): ByteArray {
        fun size(value: Int) = ByteArray(4) { (value shr (7 * (3 - it)) and 0x7F).toByte() }
        fun frame(id: String, data: ByteArray) = id.toByteArray() +
            (if (version == 4) size(data.size) else ByteBuffer.allocate(4).putInt(data.size).array()) +
            ByteArray(2) + data
        val frames = frame("APIC", ByteArray(300)) + frame("USLT", body) + ByteArray(64)
        return "ID3".toByteArray() + byteArrayOf(version.toByte(), 0, 0) + size(frames.size) + frames
    }

    private fun read(bytes: ByteArray): String? =
        folder.newFile().apply { writeBytes(bytes) }.inputStream().use { EmbeddedLyrics.read(it.channel) }

    private fun add(title: String, artist: String, durationMs: Long, bytes: ByteArray) {
        library.songs += Song(title, artist, durationMs, folder.newFile().apply { writeBytes(bytes) })
    }

    private fun shown(title: String, artist: String, durationMs: Long = 60_000) = runBlocking {
        LocalLyricsStore(context).fetch(LyricsRequest(title, artist, "", durationMs))
    }

    @Test
    fun `synced lyrics are read from each kind of tag`() {
        assertEquals(synced, read(flac("TITLE=Tin River", "lyrics=$synced")))
        assertEquals(synced, read(mp3(3, byteArrayOf(1) + "eng".toByteArray() + "\u0000".toByteArray(Charsets.UTF_16LE).let {
            byteArrayOf(-1, -2) + it + byteArrayOf(-1, -2) + synced.toByteArray(Charsets.UTF_16LE)
        })))
        assertEquals(synced, read(mp3(4, byteArrayOf(3) + "eng".toByteArray() + byteArrayOf(0) + synced.toByteArray())))
    }

    @Test
    fun `untimed lyrics and files without any are passed over`() {
        assertNull(read(flac("LYRICS=paper boats\non a tin river")))
        assertNull(read(flac("LYRICIST=Somebody")))
        assertNull(read("RIFFxxxxWAVE".toByteArray()))
    }

    @Test
    fun `the playing song is found by title, artist and length`() {
        add("Tin River", "Paper Fleet;Ada Quill", 61_200, flac("LYRICS=$synced"))
        val document = shown("Tin River (feat. Ada Quill)", "Paper Fleet, Ada Quill")
        assertEquals(LyricsKind.LINE, document?.kind)
        assertEquals("paper boats", document?.lines?.first { it.text.isNotBlank() }?.text)

        assertNull("a cover by someone else", shown("Tin River", "Other Band"))
        assertNull("a different cut", shown("Tin River", "Paper Fleet", 90_000))
        assertNull("another song", shown("Tin Rivers", "Paper Fleet"))
    }

    @Test
    fun `a library that keeps only the first artist still matches`() {
        add("Tin River", "Paper Fleet", 60_000, flac("LYRICS=$synced"))
        for (artist in listOf("Paper Fleet/Ada Quill", "Paper Fleet;Ada Quill", "Paper Fleet, Ada Quill", "Paper Fleet")) {
            assertEquals(artist, LyricsKind.LINE, shown("Tin River", artist)?.kind)
        }
    }

    @Test
    fun `a file with no artist is not taken for anyone's`() {
        add("Tin River", "", 60_000, flac("LYRICS=$synced"))
        assertNull(shown("Tin River", "Paper Fleet"))
    }

    @Test
    fun `a lrc beside the song is read once its folder is picked`() {
        add("Tin River", "Paper Fleet", 60_000, flac("TITLE=Tin River"))
        val authority = "com.android.externalstorage.documents"
        val folder = DocumentsContract.buildTreeDocumentUri(authority, "primary:Music")
        val lrc = DocumentsContract.buildDocumentUriUsingTree(folder, "primary:Music/Paper Fleet/01. Tin River.lrc")
        shadowOf(context.contentResolver).registerInputStream(lrc, "\uFEFF$synced".byteInputStream())
        assertNull("no folder picked", shown("Tin River", "Paper Fleet"))

        context.contentResolver.takePersistableUriPermission(
            DocumentsContract.buildTreeDocumentUri(authority, "primary:Mus"), Intent.FLAG_GRANT_READ_URI_PERMISSION,
        )
        assertNull("another folder", shown("Tin River", "Paper Fleet"))

        context.contentResolver.takePersistableUriPermission(folder, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        assertEquals(LyricsKind.LINE, shown("Tin River", "Paper Fleet")?.kind)
    }

    @Test
    fun `a damaged copy does not hide a good one`() {
        add("Tin River", "Paper Fleet", 60_000, flac("LYRICS=$synced").copyOf(5_060))
        add("Tin River", "Paper Fleet", 60_500, flac("LYRICS=$synced"))
        assertEquals(LyricsKind.LINE, shown("Tin River", "Paper Fleet")?.kind)
    }
}
