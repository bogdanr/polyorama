package io.github.bogdanr.polyorama.remote

import java.io.File
import org.junit.Test
import kotlin.test.*

class InstrumentAssetsTest {
    @Test fun everyDependencyOfTheActualInstrumentPageCanLoadOffline() {
        val html=File(System.getProperty("instrument.webRoot"),"index.html").readText()
        val dependencies=Regex("(?:src|href)=\"([^\"]+)\"").findAll(html).map { it.groupValues[1] }.toList()
        assertTrue(dependencies.isNotEmpty())
        for(page in listOf("instrument","instrument-preview"))for(file in dependencies)
            assertTrue(InstrumentAssets.allows("$page/$file",page),"Offline page blocks its dependency: $page/$file")
    }
    @Test fun unknownFilesAndTraversalRemainBlocked() {
        for(path in listOf("instrument-preview/../secrets","instrument-preview/extra.js","instrument-preview/%2e%2e/app.js","instrument/app.js","https://example.org/flow.js"))
            assertFalse(InstrumentAssets.allows(path,"instrument-preview"),path)
        assertFalse(InstrumentAssets.allows("other/flow.js","other"))
    }
}
