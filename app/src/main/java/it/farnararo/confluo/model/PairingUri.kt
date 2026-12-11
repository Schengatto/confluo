package it.farnararo.confluo.model

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

data class PairingPayload(
    val homeserver: String,
    val username: String,
    val loginToken: String? = null,
    val pushUrl: String? = null,
    val recoveryKey: String? = null,
    val expiresAt: Long? = null,
)

object PairingUri {
    const val DEFAULT_TTL_SECONDS: Long = 300L

    fun build(
        homeserver: String,
        username: String,
        loginToken: String? = null,
        pushUrl: String? = null,
        recoveryKey: String? = null,
        ttlSeconds: Long = DEFAULT_TTL_SECONDS,
        nowEpochSec: Long = System.currentTimeMillis() / 1000L,
    ): String {
        val hs = homeserver.trim().trimEnd('/')
        val user = username.trim()
        require(hs.isNotEmpty() && user.isNotEmpty()) {
            "homeserver e username sono obbligatori"
        }
        require(isAllowedHomeserver(hs)) {
            "Homeserver non sicuro nel pairing URI (richiesto https://)"
        }

        val params = mutableListOf(
            "v" to "1",
            "hs" to hs,
            "u" to user,
        )
        loginToken?.trim()?.takeIf { it.isNotEmpty() }?.let { params += "t" to it }
        pushUrl?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }?.let { params += "p" to it }
        recoveryKey?.trim()?.takeIf { it.isNotEmpty() }?.let { params += "rk" to it }
        if (ttlSeconds > 0L) {
            params += "exp" to (nowEpochSec + ttlSeconds).toString()
        }

        val query = params.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }
        return "confluo://pair?$query"
    }

    fun parse(
        raw: String,
        nowEpochSec: Long = System.currentTimeMillis() / 1000L,
    ): Result<PairingPayload> = runCatching {
        val uri = URI(raw.trim())
        require(uri.scheme == "confluo" && uri.host == "pair") {
            "URI di pairing non valido (atteso confluo://pair?...)"
        }
        val query = parseQuery(uri.rawQuery.orEmpty())
        val version = query["v"] ?: "1"
        require(version == "1") { "Versione pairing non supportata: $version" }

        val hs = query["hs"]?.trim()?.trimEnd('/').orEmpty()
        val user = query["u"]?.trim().orEmpty()
        require(hs.isNotEmpty() && user.isNotEmpty()) {
            "URI di pairing incompleto: mancano homeserver o username"
        }
        require(isAllowedHomeserver(hs)) {
            "Homeserver non sicuro nel pairing URI (richiesto https://)"
        }

        val exp = query["exp"]?.trim()?.takeIf { it.isNotEmpty() }?.let { rawExp ->
            rawExp.toLongOrNull() ?: throw IllegalArgumentException("Timestamp exp non valido")
        }
        if (exp != null && nowEpochSec > exp) {
            throw IllegalArgumentException("Link di pairing scaduto: generane uno nuovo dal client desktop")
        }

        PairingPayload(
            homeserver = hs,
            username = user,
            loginToken = query["t"]?.trim()?.takeIf { it.isNotEmpty() },
            pushUrl = query["p"]?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() },
            recoveryKey = query["rk"]?.trim()?.takeIf { it.isNotEmpty() },
            expiresAt = exp,
        )
    }

    private fun isAllowedHomeserver(raw: String): Boolean {
        val parsed = runCatching { URI(raw) }.getOrNull() ?: return false
        val scheme = parsed.scheme?.lowercase() ?: return false
        val host = parsed.host?.lowercase() ?: return false
        if (scheme == "https") return true
        return scheme == "http" && (host == "127.0.0.1" || host == "localhost")
    }

    private fun parseQuery(rawQuery: String): Map<String, String> {
        if (rawQuery.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (pair in rawQuery.split('&')) {
            if (pair.isEmpty()) continue
            val idx = pair.indexOf('=')
            if (idx <= 0) continue
            val key = URLDecoder.decode(pair.substring(0, idx), "UTF-8")
            val value = URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
            out[key] = value
        }
        return out
    }
}
