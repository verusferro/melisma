package com.melisma.app.lyrics

import com.melisma.app.lyrics.model.LyricsDocument
import com.melisma.app.lyrics.model.LyricsKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Lyrics in the song's own file give way to word-timed ones from online, and to nothing else. */
class WordTimedFirstTest {

    private fun document(kind: LyricsKind, from: String) =
        LyricsDocument(kind = kind, lines = emptyList(), providerId = from, providerName = from)

    private val own = document(LyricsKind.LINE, "file")
    private val words = document(LyricsKind.SYLLABLE, "online")
    private val lines = document(LyricsKind.LINE, "online")

    @Test
    fun `word-timed lyrics from online come before the file's`() = assertEquals(words, wordTimedFirst(own, words))

    @Test
    fun `line-timed ones do not`() = assertEquals(own, wordTimedFirst(own, lines))

    @Test
    fun `the file is what is left when online has nothing`() = assertEquals(own, wordTimedFirst(own, null))

    @Test
    fun `without lyrics in the file online ones are used as they are`() {
        assertEquals(lines, wordTimedFirst(null, lines))
        assertNull(wordTimedFirst(null, null))
    }
}
