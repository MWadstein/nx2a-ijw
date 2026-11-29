package com.nx.android.agent.runtime

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException

/**
 * Endpoint probe: ask the endpoint two things—which models it has and whether this key works.
 *
 * The probe sends requests from the App side: the App process has network access, while the engine runs in the guest (which has no DNS and must use the App's proxy).
 * Address handling, parsing, and classification are pure JVM logic with no Android dependency, so unit tests can drive them directly.
 */
object AgentModelProbe {

    /** Probe result: reachable (with latency), or unreachable (with a reason). */
    sealed interface Outcome<out T> {
        data class Ok<T>(val value: T, val millis: Long) : Outcome<T>
        data class Failed(val why: Why, val detail: String = "") : Outcome<Nothing>
    }

    /** Reason for failure. */
    enum class Why {
        /** Invalid key or insufficient permissions. */
        BadKey,

        /** This endpoint does not expose the API. */
        NoSuchApi,

        /** The endpoint does not recognize this request. */
        NotAccepted,

        /** This model is unavailable on the endpoint. */
        ModelUnavailable,

        /** The endpoint itself failed. */
        ServerSide,

        /** Network unreachable. */
        Network,

        /** Cleartext http was blocked by the system: this endpoint must use https. */
        CleartextBlocked,

        /** It responded, but the model list could not be parsed. */
        Unreadable,

        /** It returned something unintelligible. */
        Unexpected,
    }

    /** The fetched list. */
    data class Catalog(val ids: List<String>)

    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val MODEL_LIMIT = 200

    /** Model-list URL: strip the trailing slash from the API URL, then append /models. */
    fun modelsUrl(baseUrl: String): String = baseUrl.trim().trimEnd('/') + "/models"

    /** Chat URL: strip the trailing slash from the API URL, then append /chat/completions. */
    fun chatUrl(baseUrl: String): String = baseUrl.trim().trimEnd('/') + "/chat/completions"

    /**
     * Model names in the list: look for the data array first, then the models array; for each element, use id, or name if id is absent.
     *
     * null = this is not a model list (it could not be parsed); an empty list = the endpoint says it has no models.
     */
    fun parseModels(text: String, limit: Int = MODEL_LIMIT): List<String>? {
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return null
        val array = root.optJSONArray("data") ?: root.optJSONArray("models") ?: return null
        val ids = LinkedHashSet<String>()
        for (i in 0 until array.length()) {
            val id = when (val item = array.opt(i)) {
                is JSONObject -> item.optString("id").trim().ifEmpty { item.optString("name").trim() }
                is String -> item.trim()
                else -> ""
            }
            if (id.isNotEmpty()) ids.add(id)
            if (ids.size >= limit) break
        }
        return ids.toList()
    }

    /** Classify by status code. */
    fun whyFor(code: Int): Why = when (code) {
        401, 403 -> Why.BadKey
        404 -> Why.NoSuchApi
        400 -> Why.NotAccepted
        in 500..599 -> Why.ServerSide
        else -> Why.Unexpected
    }

    /** Fetch the list: return model names on success, or a reason on failure. */
    fun models(baseUrl: String, apiKey: String): Outcome<Catalog> {
        val answer = call(modelsUrl(baseUrl), apiKey, "GET", null)
        return when (answer) {
            is Outcome.Failed -> answer
            is Outcome.Ok -> {
                val ids = parseModels(answer.value.body)
                if (ids == null) Outcome.Failed(Why.Unreadable) else Outcome.Ok(Catalog(ids), answer.millis)
            }
        }
    }

    /** Deep probe: send a minimal chat request to the endpoint; any response counts as success. */
    fun test(baseUrl: String, apiKey: String, model: String): Outcome<Unit> {
        val body = JSONObject()
            .put("model", model)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", "ping")))
            .put("max_tokens", 1)
            .put("stream", false)
            .toString()
        val answer = call(chatUrl(baseUrl), apiKey, "POST", body)
        return when (answer) {
            is Outcome.Ok -> Outcome.Ok(Unit, answer.millis)
            is Outcome.Failed ->
                // The endpoint accepted the request but does not recognize this model: that is a different issue.
                if (answer.why == Why.NotAccepted && answer.detail.contains("model", ignoreCase = true)) {
                    Outcome.Failed(Why.ModelUnavailable, answer.detail)
                } else {
                    answer
                }
        }
    }

    /** Response to a single request. */
    private data class Answer(val code: Int, val body: String)

    /** Send one request. */
    private fun call(url: String, apiKey: String, method: String, body: String?): Outcome<Answer> {
        val started = System.currentTimeMillis()
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "nx2android")
                if (apiKey.isNotBlank()) setRequestProperty("Authorization", "Bearer $apiKey")
                if (body != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                }
            }
            if (body != null) conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() }
                .orEmpty()
            val millis = System.currentTimeMillis() - started
            if (code in 200..299) {
                Outcome.Ok(Answer(code, text), millis)
            } else {
                Outcome.Failed(whyFor(code), text.take(300))
            }
        } catch (e: SocketTimeoutException) {
            Outcome.Failed(Why.Network, e.message.orEmpty())
        } catch (e: UnknownHostException) {
            Outcome.Failed(Why.Network, e.message.orEmpty())
        } catch (e: IOException) {
            // Cleartext http was blocked by the system: this is not a network failure; the endpoint must use https.
            val cleartext = e.message?.contains("Cleartext", ignoreCase = true) == true
            Outcome.Failed(if (cleartext) Why.CleartextBlocked else Why.Network, e.message.orEmpty())
        } finally {
            conn?.disconnect()
        }
    }
}
