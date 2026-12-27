package com.nostr.torinos.model

import com.nostr.torinos.crypto.isValidEvent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

private val json = Json { ignoreUnknownKeys = true }

sealed class RelayMessage {
    data class Event(val subscriptionId: String, val event: NostrEvent) : RelayMessage()
    data class EndOfStoredEvents(val subscriptionId: String) : RelayMessage()
    data class Closed(val subscriptionId: String, val message: String) : RelayMessage()
    data class Ok(val eventId: String, val accepted: Boolean, val message: String) : RelayMessage()
    data class Notice(val message: String) : RelayMessage()
    /** NIP-42 のチャレンジ。 */
    data class Auth(val challenge: String) : RelayMessage()
    /** NIP-45 の件数。 */
    data class Count(val subscriptionId: String, val count: Long) : RelayMessage()
    data class Unknown(val raw: String) : RelayMessage()
}

/** NIP-42 の ["AUTH", <署名済み kind 22242>] メッセージを構築する。 */
fun buildAuthMessage(event: NostrEvent): String {
    val array = buildJsonArray {
        add(kotlinx.serialization.json.JsonPrimitive("AUTH"))
        add(json.encodeToJsonElement(event))
    }
    return json.encodeToString(kotlinx.serialization.json.JsonArray.serializer(), array)
}

/** NIP-45 の ["COUNT", <id>, <filter>] メッセージを構築する。 */
fun buildCountMessage(id: String, filter: NostrFilter): String {
    val array = buildJsonArray {
        add(kotlinx.serialization.json.JsonPrimitive("COUNT"))
        add(kotlinx.serialization.json.JsonPrimitive(id))
        add(json.encodeToJsonElement(filter))
    }
    return json.encodeToString(kotlinx.serialization.json.JsonArray.serializer(), array)
}

/** ["EVENT", <event>] メッセージを構築 */
fun buildEventMessage(event: NostrEvent): String {
    val array = buildJsonArray {
        add(kotlinx.serialization.json.JsonPrimitive("EVENT"))
        add(json.encodeToJsonElement(event))
    }
    return json.encodeToString(kotlinx.serialization.json.JsonArray.serializer(), array)
}

fun parseRelayMessage(raw: String): RelayMessage = try {
    val array = json.parseToJsonElement(raw).jsonArray
    when (array[0].jsonPrimitive.content) {
        "EVENT" -> {
            val event = json.decodeFromJsonElement<NostrEvent>(array[2])
            if (isValidEvent(event)) {
                RelayMessage.Event(
                    subscriptionId = array[1].jsonPrimitive.content,
                    event = event,
                )
            } else {
                RelayMessage.Unknown(raw)
            }
        }
        "EOSE" -> RelayMessage.EndOfStoredEvents(array[1].jsonPrimitive.content)
        "CLOSED" -> RelayMessage.Closed(
            subscriptionId = array[1].jsonPrimitive.content,
            message = array.getOrNull(2)?.jsonPrimitive?.content ?: "",
        )
        "OK" -> RelayMessage.Ok(
            eventId = array[1].jsonPrimitive.content,
            accepted = array[2].jsonPrimitive.content.toBooleanStrict(),
            message = array.getOrNull(3)?.jsonPrimitive?.content ?: "",
        )
        "COUNT" -> RelayMessage.Count(
            subscriptionId = array[1].jsonPrimitive.content,
            count = array[2].jsonObject.getValue("count").jsonPrimitive.long.also { require(it >= 0) },
        )
        "NOTICE" -> RelayMessage.Notice(array[1].jsonPrimitive.content)
        "AUTH" -> {
            val challenge = array.getOrNull(1) as? kotlinx.serialization.json.JsonPrimitive
            if (challenge != null && challenge.isString) RelayMessage.Auth(challenge.content) else RelayMessage.Unknown(raw)
        }
        else -> RelayMessage.Unknown(raw)
    }
} catch (_: Exception) {
    RelayMessage.Unknown(raw)
}
