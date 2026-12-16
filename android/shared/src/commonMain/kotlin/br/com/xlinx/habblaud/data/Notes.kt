package br.com.xlinx.habblaud.data

import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.http.encodeURLPathPart
import io.ktor.http.isSuccess
import kotlinx.serialization.json.*

internal data class Note(val id: String, val text: String, val source: String, val createdAt: Long, val updatedAt: Long)

internal const val NOTE_MAX_TEXT = 20_000

private fun JsonObject.note() = Note(
    getValue("id").jsonPrimitive.content,
    getValue("text").jsonPrimitive.content,
    getValue("source").jsonPrimitive.content,
    getValue("createdAt").jsonPrimitive.long,
    getValue("updatedAt").jsonPrimitive.long,
)

internal suspend fun HabblaudApi.notes(): List<Note> =
    wireJson.parseToJsonElement(request("/api/notes")).jsonObject.getValue("notes").jsonArray.map { it.jsonObject.note() }

internal suspend fun HabblaudApi.createNote(text: String, spoken: Boolean): Note =
    wireJson.parseToJsonElement(request("/api/notes",
        buildJsonObject { put("text", text); put("source", if (spoken) "spoken" else "typed") })).jsonObject.note()

internal suspend fun HabblaudApi.editNote(id: String, text: String): Note =
    wireJson.parseToJsonElement(changeNote(id, HttpMethod.Put, buildJsonObject { put("text", text) }.toString())).jsonObject.note()

internal suspend fun HabblaudApi.deleteNote(id: String) { changeNote(id, HttpMethod.Delete) }

private suspend fun HabblaudApi.changeNote(id: String, verb: HttpMethod, json: String = "{}"): String =
    client().prepareRequest("$origin/api/notes/${id.encodeURLPathPart()}") {
        authorize(this)
        method = verb
        contentType(ContentType.Application.Json)
        setBody(json)
    }.execute { response ->
        receive(response)
        val body = response.bodyAsText()
        if (!response.status.isSuccess()) throw apiError(response.status.value, response.headers[HttpHeaders.RetryAfter], body)
        body
    }
