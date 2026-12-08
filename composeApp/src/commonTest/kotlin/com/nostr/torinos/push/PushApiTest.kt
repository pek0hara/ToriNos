package com.nostr.torinos.push

import com.nostr.torinos.crypto.sha256
import com.nostr.torinos.crypto.toHex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class PushApiTest {
    @Test
    fun authTagsCarryUrlMethodAndBodyHash() {
        val body = """{"deviceId":"d"}"""
        assertEquals(
            listOf(
                listOf("u", "https://push.example/v1/devices"),
                listOf("method", "POST"),
                listOf("payload", sha256(body.encodeToByteArray()).toHex()),
            ),
            nip98Tags("https://push.example/v1/devices", "POST", body),
        )
        assertEquals(
            listOf(listOf("u", "https://push.example/v1/devices/d"), listOf("method", "DELETE")),
            nip98Tags("https://push.example/v1/devices/d", "DELETE", null),
        )
    }

    @Test
    fun responsesMapToResults() {
        assertEquals(PushApiResult.Ok, pushApiResult(200, """{"deviceId":"d"}"""))
        assertEquals(PushApiResult.Ok, pushApiResult(201, ""))
        assertEquals(PushApiResult.Replay, pushApiResult(401, """{"error":"replay"}"""))
        assertEquals(PushApiResult.TooManyDevices, pushApiResult(409, """{"error":"too_many_devices"}"""))
        assertEquals(PushApiResult.NotFound, pushApiResult(404, """{"error":"not_found"}"""))
        assertIs<PushApiResult.Failed>(pushApiResult(401, """{"error":"time"}"""))
        assertIs<PushApiResult.Failed>(pushApiResult(409, """{"error":"device_owned_by_another_pubkey"}"""))
        assertIs<PushApiResult.Failed>(pushApiResult(503, "<html>"))
    }

    @Test
    fun theRegistrationBodyMatchesTheServer() {
        assertEquals(
            """{"deviceId":"d","platform":"ios","pushToken":"t","locale":"ja-JP",""" +
                """"notifications":{"mentions":true,"replies":false,"reactions":true,"reposts":true}}""",
            registrationBody(PushRegistration("d", "ios", "t", "ja-JP", PushPrefs(replies = false))),
        )
    }
}
