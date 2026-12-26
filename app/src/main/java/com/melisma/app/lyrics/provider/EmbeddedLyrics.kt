package com.melisma.app.lyrics.provider

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import java.io.EOFException
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.text.Normalizer
import kotlin.math.abs

/**
 * Synced lyrics stored inside the song's own file, or in a `.lrc` file of the same name beside it.
 *
 * A media session does not say which file is playing, so the file is found in the phone's music
 * library by length, title and artist. Untimed lyrics are ignored: an online source may have the
 * same words with timings.
 *
 * The permission for music does not cover a `.lrc`, so those are read only in folders the listener
 * picked, which Android remembers as persisted grants.
 */
object EmbeddedLyrics {

    /** What has to be granted before the library shows files other apps put there. */
    val PERMISSION: String =
        if (Build.VERSION.SDK_INT >= 33) android.Manifest.permission.READ_MEDIA_AUDIO
        else android.Manifest.permission.READ_EXTERNAL_STORAGE

    private const val TAG = "EmbeddedLyrics"
    private const val STORAGE_DOCUMENTS = "com.android.externalstorage.documents"
    private const val DURATION_TOLERANCE_MS = 2_000L
    private const val VORBIS_COMMENT = 4
    private val VORBIS_KEYS = setOf("LYRICS", "SYNCEDLYRICS", "UNSYNCEDLYRICS")
    private val TIMESTAMP = Regex("""\[\d+:\d""")

    /** @property lrc the document id of the `.lrc` that would sit beside [uri], if its place is known. */
    private class Song(val uri: Uri, val lrc: String?)

    /** The LRC text in or beside the file being played, or null. */
    fun find(context: Context, request: LyricsRequest): String? =
        candidates(context, request).firstNotNullOfOrNull { song ->
            // One unreadable or damaged file must not hide a good copy of the same song.
            runCatching {
                context.contentResolver.openFileDescriptor(song.uri, "r")?.use { descriptor ->
                    FileInputStream(descriptor.fileDescriptor).use { read(it.channel) }
                }
            }.onFailure { Log.w(TAG, "could not read ${song.uri}", it) }.getOrNull()
                ?: song.lrc?.let { beside(context, it) }
        }

    private fun beside(context: Context, lrc: String): String? =
        context.contentResolver.persistedUriPermissions
            .map { it.uri }
            .filter { it.authority == STORAGE_DOCUMENTS && DocumentsContract.isTreeUri(it) }
            .filter { lrc.startsWith(DocumentsContract.getTreeDocumentId(it).let { id -> if (id.endsWith(":")) id else "$id/" }) }
            .firstNotNullOfOrNull { folder ->
                // Most songs have no such file, which arrives here as an exception.
                runCatching {
                    context.contentResolver
                        .openInputStream(DocumentsContract.buildDocumentUriUsingTree(folder, lrc))
                        ?.use { it.readBytes().toString(Charsets.UTF_8).removePrefix("\uFEFF") }
                }.getOrNull()?.takeIf { TIMESTAMP in it }
            }

    /** `primary:Music/Album/Song.lrc`, the way Android's storage provider names files. */
    private fun lrcBeside(volume: String?, folder: String?, name: String?): String? {
        if (volume == null || folder == null || name == null) return null
        val root = if (volume == MediaStore.VOLUME_EXTERNAL_PRIMARY) "primary" else volume.uppercase()
        return "$root:$folder${name.substringBeforeLast('.')}.lrc"
    }

    private fun candidates(context: Context, request: LyricsRequest): List<Song> {
        if (request.durationMs <= 0) return emptyList()
        val library = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val title = comparable(cleanTrackTitle(request.title))
        val artists = request.allArtists.map(::comparable)
        val found = mutableListOf<Pair<Long, Song>>()
        runCatching {
            context.contentResolver.query(
                library,
                arrayOf(
                    MediaStore.Audio.Media._ID,
                    MediaStore.Audio.Media.TITLE,
                    MediaStore.Audio.Media.ARTIST,
                    MediaStore.Audio.Media.DURATION,
                    MediaStore.Audio.Media.VOLUME_NAME,
                    MediaStore.Audio.Media.RELATIVE_PATH,
                    MediaStore.Audio.Media.DISPLAY_NAME,
                ),
                "${MediaStore.Audio.Media.DURATION} BETWEEN ? AND ?",
                arrayOf(
                    (request.durationMs - DURATION_TOLERANCE_MS).toString(),
                    (request.durationMs + DURATION_TOLERANCE_MS).toString(),
                ),
                null,
            )?.use { rows ->
                while (rows.moveToNext()) {
                    if (comparable(cleanTrackTitle(rows.getString(1).orEmpty())) != title) continue
                    // Covers share a title and often a length, so the artist has to agree too.
                    // Either way round: of several artists the library may keep only the first,
                    // while a player may join them all with a separator we do not split on.
                    val artist = comparable(rows.getString(2).orEmpty())
                    if (artist.isEmpty() || artists.none { it in artist || artist in it }) continue
                    found += abs(rows.getLong(3) - request.durationMs) to Song(
                        uri = ContentUris.withAppendedId(library, rows.getLong(0)),
                        lrc = lrcBeside(rows.getString(4), rows.getString(5), rows.getString(6)),
                    )
                }
            }
        }.onFailure { Log.w(TAG, "could not search the music library", it) }
        return found.sortedBy { it.first }.map { it.second }
    }

    private fun comparable(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase().trim()

    // ponytail: FLAC and MP3 only; add Ogg/Opus and M4A when a library has lyrics in them.
    internal fun read(file: FileChannel): String? {
        val magic = file.bytes(0, 4)
        return when {
            String(magic, Charsets.ISO_8859_1) == "fLaC" -> fromFlac(file)
            String(magic, 0, 3, Charsets.ISO_8859_1) == "ID3" -> fromId3(file)
            else -> null
        }
    }

    private fun fromFlac(file: FileChannel): String? {
        var position = 4L
        while (true) {
            val header = ByteBuffer.wrap(file.bytes(position, 4)).int
            val length = header and 0xFFFFFF
            position += 4
            if ((header ushr 24) and 0x7F == VORBIS_COMMENT) {
                val block = ByteBuffer.wrap(file.bytes(position, length)).order(ByteOrder.LITTLE_ENDIAN)
                block.text()
                repeat(block.int) {
                    val comment = block.text()
                    val value = comment.substringAfter('=', "")
                    if (comment.substringBefore('=').uppercase() in VORBIS_KEYS && TIMESTAMP in value) return value
                }
                return null
            }
            if (header < 0) return null // The top bit marks the last block.
            position += length
        }
    }

    private fun ByteBuffer.text(): String {
        val length = int
        if (length < 0 || length > remaining()) throw EOFException()
        return ByteArray(length).also(::get).toString(Charsets.UTF_8)
    }

    private fun fromId3(file: FileChannel): String? {
        val header = file.bytes(0, 10)
        val version = header[3].toInt()
        // ponytail: ID3v2.3/2.4 without unsynchronisation or an extended header, which is what
        // taggers write today; support the flags if a file that sets one turns up.
        if (version !in 3..4 || header[5].toInt() != 0) return null
        val end = 10 + syncSafe(header, 6)
        var position = 10L
        while (position + 10 <= end) {
            val frame = file.bytes(position, 10)
            if (frame[0].toInt() == 0) return null // Padding.
            val size = if (version == 4) syncSafe(frame, 4) else ByteBuffer.wrap(frame, 4, 4).int
            position += 10
            if (size < 0 || position + size > end) return null
            if (String(frame, 0, 4, Charsets.ISO_8859_1) == "USLT" && size > 4) {
                val lyrics = uslt(file.bytes(position, size))
                if (TIMESTAMP in lyrics) return lyrics
            }
            position += size
        }
        return null
    }

    /** Encoding byte, three-letter language, a terminated description, then the lyrics. */
    private fun uslt(body: ByteArray): String {
        val charset = when (body[0].toInt()) {
            1 -> Charsets.UTF_16
            2 -> Charsets.UTF_16BE
            3 -> Charsets.UTF_8
            else -> Charsets.ISO_8859_1
        }
        val width = if (body[0].toInt() in 1..2) 2 else 1
        var start = 4
        while (start + width <= body.size && (0 until width).any { body[start + it].toInt() != 0 }) start += width
        start = minOf(start + width, body.size)
        return String(body, start, body.size - start, charset).trimEnd('\u0000')
    }

    private fun syncSafe(bytes: ByteArray, at: Int): Int =
        (0 until 4).fold(0) { value, i -> (value shl 7) or (bytes[at + i].toInt() and 0x7F) }

    private fun FileChannel.bytes(position: Long, length: Int): ByteArray {
        // Checked first, so a damaged length cannot ask for more memory than the file is long.
        if (position + length > size()) throw EOFException()
        val buffer = ByteBuffer.allocate(length)
        while (buffer.hasRemaining()) {
            if (read(buffer, position + buffer.position()) < 0) throw EOFException()
        }
        return buffer.array()
    }
}
