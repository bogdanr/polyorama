package io.github.bogdanr.polyorama.core.text

import java.net.URLDecoder
import kotlin.test.Test
import kotlin.test.assertEquals

class FastTextTest {
    @Test
    fun linesMatchKotlinForOurFiles() {
        for (s in listOf("", "a", "a\n", "a\nb", "a\r\nb\r\n", "\n\n", "@@ x 1 l\nbody\n@@ y 2\n", "e k 1.0.- v\ne k2 2.0.- ~")) {
            assertEquals(s.lines(), FastText.lines(s), "for ${s.replace("\n", "\\n")}")
        }
    }

    @Test
    fun doubleMatchesToDoubleOrNull() {
        for (s in listOf("0", "-1.5", "3e2", "1E-3", "+2", "", "abc", "1.2.3", "-", "12px", "0.000001")) {
            assertEquals(s.toDoubleOrNull(), FastText.double(s), "for '$s'")
        }
    }

    @Test
    fun urlDecodeMatches() {
        for (s in listOf("plain", "a%20b", "a+b", "%E2%9C%93", "")) assertEquals(URLDecoder.decode(s, "UTF-8"), FastText.urlDecode(s))
    }
}
