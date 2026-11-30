// SPDX-License-Identifier: GPL-3.0-only
package app.van.timetable.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AssistantApiTest {
    @Test fun validatesEndpointAndLeavesUnspecifiedFieldsBlank() {
        for (address in listOf("https://provider.example", "https://provider.example/v1/",
            "https://provider.example/v1/chat/completions")) {
            assertEquals("https://provider.example/v1/chat/completions", ApiConfig(address, "model", "").endpoint().toString())
        }
        for (bad in listOf("http://provider.example", "https://key@provider.example", "https://provider.example?token=x")) {
            assertTrue(runCatching { ApiConfig(bad, "model", "").endpoint() }.isFailure)
        }
        val first = JSONArray(AiApi.draft("""{"rows":[{"name":"数学","day":2}]}""")).getJSONObject(0)
        assertEquals("2", first.getString("day"))
        assertEquals("", first.getString("weeks"))
        assertEquals("", first.getString("endSection"))
        assertTrue(runCatching { AiApi.draft("""{"rows":[]}""") }.isFailure)
        assertTrue(runCatching { AiApi.draft("""{"rows":[{}]}""") }.isFailure)
    }

    @Test fun configurationUsesEncryptedPreferencesAndCanBeCleared() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = ConfigStore(context)
        val previous = store.read()
        try {
            val sample = ApiConfig("https://example.invalid/v1", "sample-model", "synthetic-api-token")
            store.save(sample)
            assertEquals(sample.key, ConfigStore(context).read()?.key)
            val raw = context.getSharedPreferences("api", 0).getString("config", null)!!
            assertFalse(raw.contains(sample.key))
            assertFalse(raw.contains(sample.address))
            store.clear()
            assertNull(store.read())
        } finally {
            if (previous != null) store.save(previous)
        }
    }
}
