package io.github.bogdanr.polyorama.core.assistant

import io.github.bogdanr.polyorama.core.assistant.AiList.Use
import io.github.bogdanr.polyorama.core.connections.Connections
import io.github.bogdanr.polyorama.core.connections.Connections.ServiceState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AiListTest {
    private val l = AiList.BUILT_IN

    @Test fun aHomeWithoutCreditIsNeverSentToAPaidModel() {
        for (u in Use.entries) assertTrue(l.of(u, false).all { it.id.endsWith(":free") }, u.id)
        val wrong = AiList.write(l).replace("nvidia/nemotron-3.5-super-vl:free", "nvidia/nemotron-3.5-super-vl")
        val p = assertNotNull(AiList.parse(wrong))
        for (u in Use.entries) assertTrue(p.of(u, false).all { it.id.endsWith(":free") }, "a mistake in the file: ${u.id}")
    }

    @Test fun listeningNeedsCreditAndEverythingElseWorksWithout() {
        assertEquals(listOf(Use.LISTEN), Use.entries.filter { l.of(it, false).isEmpty() })
        for (u in Use.entries) assertTrue(l.of(u, true).isNotEmpty(), u.id)
        assertEquals(l.of(Use.SPEAK, false)[0], l.of(Use.SPEAK, true)[0], "the home's voice stays the same when credit is added")
        for (u in listOf(Use.TALK, Use.STUDIO)) for (m in l.of(u, true)) if (!m.id.endsWith(":free")) assertTrue(m.maxIn > 0 && m.maxOut > 0, "${m.id} has no price ceiling")
    }

    @Test fun theFileReadsBackAndABadOneIsLeftAlone() {
        val p = assertNotNull(AiList.parse(AiList.write(l)))
        for (u in Use.entries) for (c in listOf(false, true)) assertEquals(l.of(u, c), p.of(u, c))
        for (bad in listOf("", "{}", "[1]", "{\"format\":2}", AiList.write(l).replace("\"format\":1", "\"format\":9"), AiList.write(l).replace("z-ai/glm-5.3:free", "https://evil.example/x"))) assertNull(AiList.parse(bad), bad.take(40))
    }

    @Test fun theAccountAsOpenRouterTellsIt() {
        val free = AiAccount.parse("""{"data":{"is_free_tier":true,"limit":1,"limit_remaining":1,"free_model_daily_requests":{"used":20,"limit":50,"remaining":30}}}""")!!
        assertEquals(AiAccount(false, 30, 1.0), free); assertTrue(!free.credit)
        assertTrue(AiAccount.parse("""{"data":{"is_free_tier":false,"limit":null,"limit_remaining":null}}""")!!.credit)
        assertTrue(!AiAccount.parse("""{"data":{"is_free_tier":false,"limit":5,"limit_remaining":0}}""")!!.credit, "the cap is reached")
        assertNull(AiAccount.parse("<html>"))
    }

    @Test fun anAnswerIsNotYetAWorkingService() {
        val s = Connections.service(Connections.ASSISTANT)!!
        fun state(code: Int) = Connections.state(s, Connections.Fact(address = true, keySet = true, ok = true, keyOk = Assistant.keyVerdict(Assistant.OPENROUTER, code), trouble = Assistant.trouble(code)), keyNeeded = true)
        assertEquals(listOf(ServiceState.CONNECTED, ServiceState.KEY_REFUSED, ServiceState.NO_CREDIT, ServiceState.BUSY, ServiceState.UNREACHABLE), listOf(200, 401, 402, 429, 503).map(::state))
        assertEquals(ServiceState.NO_CREDIT, Connections.room(listOf(ServiceState.CONNECTED, ServiceState.NO_CREDIT)).state)
    }

    /** What `tools/ai/publish.py` puts in the bucket can be read by the walls. */
    @Test fun thePublishedFileCanBeFollowed() {
        val f = generateSequence(java.io.File("").absoluteFile) { it.parentFile }.map { java.io.File(it, "tools/ai/models.json") }.first { it.isFile }
        val p = assertNotNull(AiList.parse(f.readText()))
        for (u in Use.entries) assertEquals(l.of(u, true).isEmpty(), p.of(u, true).isEmpty(), u.id)
    }

    /** The built-in list as a file: `AI_LIST=file`. */
    @Test fun dump() { System.getenv("AI_LIST")?.let { java.io.File(it).writeText(AiList.write(l) + "\n") } }
}
