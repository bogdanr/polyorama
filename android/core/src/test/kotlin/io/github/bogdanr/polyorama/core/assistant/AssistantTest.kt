package io.github.bogdanr.polyorama.core.assistant

import io.github.bogdanr.polyorama.core.cluster.SettingDef
import io.github.bogdanr.polyorama.core.cluster.SettingsRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AssistantTest {
    @Test
    fun theSettingOffersEveryProviderAndNone() {
        val d = SettingsRegistry.byKey(Assistant.SETTING)!!
        assertEquals(SettingDef.Type.ENUM, d.type)
        assertEquals(Assistant.IDS, d.options)
        assertEquals(Assistant.NONE, d.default)
        assertTrue(d.hidden, "chosen in Connections, not a row in Settings")
        for (k in Assistant.MODEL_KEYS) assertTrue(SettingsRegistry.byKey(k)!!.hidden, k)
        assertEquals(SettingDef.Type.URLS, SettingsRegistry.byKey(Assistant.URL)!!.type)
        assertNull(Assistant.provider(Assistant.NONE))
        assertNull(Assistant.provider(null))
        for (id in Assistant.IDS - Assistant.NONE) assertEquals(id, Assistant.provider(id)!!.id)
    }

    @Test
    fun eachProviderKeepsItsOwnModel() {
        // Owner 2026-12-05: "the model should be specific per provider".
        assertEquals("assistant_model_groq", Assistant.GROQ.modelSetting)
        assertEquals(Assistant.modelKey("openrouter"), Assistant.OPENROUTER.modelSetting)
        assertNull(Assistant.FONO.modelSetting, "fono serves its own model: nothing to choose")
        assertEquals(Assistant.PROVIDERS.size - 1, Assistant.MODEL_KEYS.toSet().size)
        for (k in Assistant.MODEL_KEYS) {
            val d = SettingsRegistry.byKey(k)!!
            assertEquals("", d.default, "$k: empty means the provider's usual model")
            assertEquals("qwen/qwen3.8-27b", d.normalize("qwen/qwen3.8-27b"))
            assertEquals("", d.normalize(""), "$k may be emptied")
        }
        // The one setting they shared is gone: a call that still sends it is taken and ignored.
        assertNull(SettingsRegistry.byKey(Assistant.MODEL_RETIRED))
        assertTrue(Assistant.MODEL_RETIRED in SettingsRegistry.RETIRED)
        // The usual model of each: an id as that provider writes them; a local server has none.
        for (p in Assistant.PROVIDERS) if (p.host != null) assertTrue(Assistant.modelOk(p.model), p.id) else assertEquals("", p.model, p.id)
        assertNotNull(Assistant.chat(Assistant.GEMINI, "AIza" + "x".repeat(30), null, Assistant.GEMINI.model), "Gemini's usual model fits its address")
    }

    @Test
    fun groqHasAKeyOfItsOwnAndSpeaksOpenAIsFormat() {
        // Owner 2026-12-05: "separately allow connecting a groq key ... default should be qwen/qwen3.8-27b".
        val p = Assistant.provider("groq")!!
        assertTrue(p === Assistant.GROQ && p.ownKey && !p.keyless && "groq" in Assistant.IDS)
        assertEquals(Assistant.Format.OPENAI, p.format)
        assertEquals("qwen/qwen3.8-27b", p.model)
        val k = "gsk_" + "aB3".repeat(17)
        assertTrue(Assistant.keyOk(k))
        val c = Assistant.chat(p, k, null, null)!!
        assertEquals("https://api.groq.com/openai/v1/chat/completions", c.url)
        assertEquals(listOf("Authorization" to "Bearer $k"), c.headers)
        assertEquals("https://api.groq.com/openai/v1/models", Assistant.check(p, k, null)!!.url)
        assertEquals(true, Assistant.keyVerdict(p, 200))
        assertEquals(false, Assistant.keyVerdict(p, 401))
        assertNull(Assistant.keyVerdict(p, 429), "busy says nothing about the key")
        assertTrue(Assistant.mayRelay(p, "https://api.groq.com/openai/v1/audio/speech"))
        assertFalse(Assistant.mayRelay(p, "https://api.groq.com.evil.example/openai/v1/x"))
        assertFalse(Assistant.mayRelay(Assistant.OPENROUTER, "https://api.groq.com/openai/v1/x"), "another provider's key never goes to Groq")
    }

    @Test
    fun theKeyGoesOnlyToTheProvidersOwnHost() {
        for (p in Assistant.PROVIDERS) {
            val host = p.host ?: continue
            val c = Assistant.chat(p, "k".repeat(20), null, "some-model")!!
            assertEquals(host, java.net.URI(c.url).host, p.id)
            assertTrue(c.url.startsWith("https://"), p.id)
            assertEquals(host, java.net.URI(Assistant.check(p, "k".repeat(20), null)!!.url).host, p.id)
        }
    }

    @Test
    fun eachProviderCarriesItsKeyItsOwnWay() {
        val k = "sk-test-0123456789abcdef"
        assertEquals(listOf("Authorization" to "Bearer $k"), Assistant.chat(Assistant.OPENAI, k, null, null)!!.headers)
        assertEquals(listOf("x-api-key" to k, "anthropic-version" to "2023-06-01"), Assistant.chat(Assistant.ANTHROPIC, k, null, null)!!.headers)
        assertEquals(listOf("x-goog-api-key" to k), Assistant.chat(Assistant.GEMINI, k, null, "gemini-flash-latest")!!.headers)
        assertTrue(("Authorization" to "Bearer $k") in Assistant.chat(Assistant.OPENROUTER, k, null, null)!!.headers)
        assertEquals(emptyList(), Assistant.chat(Assistant.OLLAMA, null, "http://192.168.0.10:11434", null)!!.headers)
    }

    @Test
    fun aCloudProviderWithoutItsKeyHasNoCall() {
        for (p in listOf(Assistant.OPENROUTER, Assistant.GROQ, Assistant.ANTHROPIC, Assistant.OPENAI, Assistant.GEMINI, Assistant.FONO)) {
            assertNull(Assistant.chat(p, null, "http://192.168.0.10:11434", "m"), p.id)
            assertNull(Assistant.check(p, null, "http://192.168.0.10:11434"), p.id)
        }
    }

    @Test
    fun aLocalOneNeedsTheHomesAddress() {
        assertNull(Assistant.chat(Assistant.OLLAMA, null, null, null))
        assertNull(Assistant.chat(Assistant.OLLAMA, null, "", null))
        assertNull(Assistant.chat(Assistant.OLLAMA, null, "ftp://x", null))
        assertEquals("http://192.168.0.10:11434/api/chat", Assistant.chat(Assistant.OLLAMA, null, "http://192.168.0.10:11434/", null)!!.url)
        assertEquals("http://192.168.0.10:11434/api/tags", Assistant.check(Assistant.OLLAMA, null, "http://192.168.0.10:11434")!!.url)
        assertEquals("http://fono.lan:11434/v1/chat/completions", Assistant.chat(Assistant.FONO, "k".repeat(20), "http://fono.lan:11434", null)!!.url)
    }

    @Test
    fun fonoFoundByItsVoiceProtocolHasItsAssistantBesideIt() {
        assertEquals("http://192.168.0.50:11434", Assistant.fonoBeside("tcp://192.168.0.50:10300"))
        assertEquals("http://homeassistant.local:11434", Assistant.fonoBeside("tcp://homeassistant.local:10300"))
        for (bad in listOf("", "192.168.0.50:10300", "http://192.168.0.50:10300", "tcp://:10300", "tcp://a b:10300", "tcp://evil.example/x?:10300", "tcp://user@host:10300")) {
            assertNull(Assistant.fonoBeside(bad), bad)
        }
        val base = Assistant.fonoBeside("tcp://192.168.0.50:10300")
        assertEquals("http://192.168.0.50:11434/v1/chat/completions", Assistant.chat(Assistant.FONO, "k".repeat(20), base, null)!!.url)
        assertEquals("http://192.168.0.50:11434/v1/models", Assistant.check(Assistant.FONO, "k".repeat(20), base)!!.url)
    }

    @Test
    fun geminisModelIsInTheAddressAndCannotLeaveIt() {
        val k = "AIza" + "x".repeat(30)
        assertEquals("https://generativelanguage.googleapis.com/v1beta/models/gemini-flash-latest:streamGenerateContent?alt=sse",
            Assistant.chat(Assistant.GEMINI, k, null, "gemini-flash-latest")!!.url)
        for (bad in listOf(null, "", "../x", "a/b", "a?b", "a b", "a#b", "~x", "x".repeat(200))) {
            assertNull(Assistant.chat(Assistant.GEMINI, k, null, bad), "model $bad")
        }
    }

    @Test
    fun modelIdsAsTheProvidersWriteThem() {
        for (m in listOf("claude-sonnet-5-5", "gpt-6-astra", "deepseek/deepseek-v4.1-flash-1017", "~anthropic/claude-sonnet-latest", "llama3.2:3b", "qwen2.5-coder:14b-instruct-q4_K_M")) {
            assertTrue(Assistant.modelOk(m), m)
        }
        for (m in listOf(null, "", " ", "a b", "a\"b", "a\nb", "a?b", "a&b", "<m>", "x".repeat(121))) assertFalse(Assistant.modelOk(m), "$m")
    }

    @Test
    fun whatTheCheckSaysAboutTheKey() {
        assertEquals(true, Assistant.keyVerdict(Assistant.OPENAI, 200))
        assertEquals(false, Assistant.keyVerdict(Assistant.OPENAI, 401))
        assertEquals(false, Assistant.keyVerdict(Assistant.ANTHROPIC, 403))
        assertNull(Assistant.keyVerdict(Assistant.OPENAI, 500))
        assertNull(Assistant.keyVerdict(Assistant.OPENAI, 400), "a bad request is not a refused key")
        assertEquals(false, Assistant.keyVerdict(Assistant.GEMINI, 400), "Gemini: API_KEY_INVALID is a 400")
        assertNull(Assistant.keyVerdict(Assistant.OLLAMA, 200), "no key to judge")
    }

    @Test
    fun theKeyIsBorrowedOnlyForTheSameHostOverHttps() {
        val p = Assistant.OPENAI
        assertTrue(Assistant.mayRelay(p, "https://api.openai.com/v1/images/generations"))
        assertTrue(Assistant.mayRelay(p, "https://api.openai.com:443/v1/audio/speech"))
        for (bad in listOf(
            "http://api.openai.com/v1/images/generations", "https://api.openai.com.evil.example/v1/x", "https://evil.example/?u=api.openai.com",
            "https://api.openai.com@evil.example/x", "https://user:pw@api.openai.com/x", "https://api.openai.com:8443/x", "https://openrouter.ai/api/v1/x",
            "not a url", "", "file:///etc/hosts",
        )) assertFalse(Assistant.mayRelay(p, bad), bad)
        assertFalse(Assistant.mayRelay(Assistant.OLLAMA, "https://api.openai.com/v1/x"), "a local one has no key to lend")
        assertFalse(Assistant.mayRelay(Assistant.FONO, "https://api.openai.com/v1/x"))
        assertNotNull(Assistant.keyHeaders(p, "k".repeat(20)))
        assertNull(Assistant.keyHeaders(p, null))
    }

    @Test
    fun aCallerNeverSetsAHeaderThatCarriesAKey() {
        for (h in listOf("Content-Type", "content-type", "Accept", "anthropic-version", "anthropic-beta", "X-Title")) assertTrue(Assistant.headerAllowed(h), h)
        for (h in listOf("Authorization", "authorization", "x-api-key", "X-Goog-Api-Key", "Host", "Cookie", "Proxy-Authorization", "anthropic-dangerous-direct-browser-access", "X-Forwarded-For")) {
            assertFalse(Assistant.headerAllowed(h), h)
        }
    }

    @Test
    fun whatItCanDoIsKeptForTheProviderAndModelItWasFoundFor() {
        val v = Assistant.canValue("openrouter", "deepseek/deepseek-v4.1-flash-1017", Assistant.Can(tools = true, sees = false))
        assertEquals("openrouter|deepseek/deepseek-v4.1-flash-1017|1|0", v)
        assertEquals(Assistant.Can(true, false), Assistant.can(v, "openrouter", "deepseek/deepseek-v4.1-flash-1017"))
        assertNull(Assistant.can(v, "openrouter", "another-model"), "another model: found out again")
        assertNull(Assistant.can(v, "openai", "deepseek/deepseek-v4.1-flash-1017"), "another provider: found out again")
        assertEquals(Assistant.Can(true, null), Assistant.can(Assistant.canValue("fono", "", Assistant.Can(true, null)), "fono", ""))
        assertEquals(Assistant.Can(false, null), Assistant.can("ollama|llama3.2:3b|0|?", "ollama", "llama3.2:3b"))
        for (bad in listOf(null, "", "fono", "fono||1", "fono||x|1", "fono||1|1|extra")) assertNull(Assistant.can(bad, "fono", ""), "$bad")
        assertTrue(SettingsRegistry.byKey(Assistant.CAN)!!.hidden)
        assertTrue(SettingsRegistry.byKey(Assistant.CAN)!!.normalize(v) == v, "the setting takes a value as written")
    }

    @Test
    fun keysAsTheProvidersIssueThem() {
        for (k in listOf("sk-or-v1-" + "a".repeat(64), "sk-ant-api03-" + "aB_-".repeat(20), "sk-proj-" + "x".repeat(40), "AIza" + "x".repeat(35))) assertTrue(Assistant.keyOk(k), k.take(12))
        for (k in listOf("", "short", "has space " + "x".repeat(20), "quote\"" + "x".repeat(20), "line\n" + "x".repeat(20), "x".repeat(600))) assertFalse(Assistant.keyOk(k))
    }
}
