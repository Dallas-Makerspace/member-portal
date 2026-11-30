package org.dallasmakerspace.server.routes

import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.origin
import io.ktor.server.request.host
import io.ktor.server.request.httpMethod
import io.ktor.server.request.receive
import io.ktor.server.request.userAgent
import io.ktor.server.response.respond
import io.ktor.server.sessions.get
import io.ktor.server.sessions.sessions
import java.io.IOException
import java.security.MessageDigest
import java.time.Instant
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch
import org.dallasmakerspace.server.common.logging.ElasticsearchClientManager
import org.dallasmakerspace.server.common.logging.LoggerFactory
import org.dallasmakerspace.server.plugins.UserSession

class ActionTrackingHandler @Inject constructor(loggerFactory: LoggerFactory) : IRouteHandler {
  private val log = loggerFactory.create(javaClass)

  @Suppress("TooGenericExceptionCaught", "SwallowedException")
  override suspend fun handle(call: ApplicationCall) {
    if (call.request.httpMethod != HttpMethod.Post) {
      call.respond(HttpStatusCode.MethodNotAllowed)
      return
    }

    val logEntry =
        try {
          buildLogEntry(call)
        } catch (e: Exception) {
          log.warn("Invalid tracking payload: ${e.message}")
          null
        }
    if (logEntry == null) {
      call.respond(HttpStatusCode.BadRequest)
      return
    }

    // Respond immediately, then log asynchronously
    call.respond(HttpStatusCode.NoContent)

    call.application.launch(Dispatchers.IO) {
      try {
        log.debug("Logging user action to Elasticsearch: $logEntry")
        ElasticsearchClientManager.client
            .index { i -> i.index("member-portal-logs").document(logEntry) }
            .await()
      } catch (e: IOException) {
        ElasticsearchClientManager.enqueueForRetry(logEntry)
      }
    }
  }

  /**
   * Builds the ES log entry for a POST /api/track payload, or null when the payload is
   * invalid. feature_usage events carry only allow-listed fields plus server-side identity
   * (see validateFeatureUsage); other events are sanitized as before.
   */
  private suspend fun buildLogEntry(call: ApplicationCall): Map<String, Any?>? {
    val payload = call.receive<Map<String, Any?>>()

    val actionType = payload["actionType"] as? String
    if (actionType.isNullOrBlank()) return null

    val session = call.sessions.get<UserSession>()
    return if (actionType == "feature_usage") {
      validateFeatureUsage(payload)?.let { usage ->
        buildMap {
          putAll(usage)
          put("@timestamp", Instant.now().toString())
          put("app", "member-profile-ui")
          put("host", call.request.host())
          put("sessionid", session?.sessionId ?: "NO_SESSION")
          put("member_id_hash", session?.userId?.let(::sha256Hex) ?: "NO_USER")
        }
      }
    } else {
      buildMap {
        putAll(sanitize(payload))
        put("@timestamp", Instant.now().toString())
        put("app", "member-profile-ui")
        put("host", call.request.host())
        put("ip", call.request.origin.remoteAddress)
        put("sessionid", session?.sessionId ?: "NO_SESSION")
        put("userid", session?.userId ?: "NO_USER")
        put("userAgent", call.request.userAgent())
      }
    }
  }

  companion object {
    private const val MAX_KEYS = 20
    private const val MAX_KEY_LENGTH = 64
    private const val MAX_VALUE_LENGTH = 1024

    /** Client fields only: scalars, capped in count and length. Server fields are added after. */
    internal fun sanitize(payload: Map<String, Any?>): Map<String, Any?> =
        payload.entries
            .filter { (k, v) -> k.length <= MAX_KEY_LENGTH && isScalar(v) }
            .take(MAX_KEYS)
            .associate { (k, v) -> k to if (v is String) v.take(MAX_VALUE_LENGTH) else v }

    private fun isScalar(v: Any?) = v == null || v is String || v is Number || v is Boolean

    /** v1 features, per the feature-usage logging spec (D2). */
    internal val FEATURES =
        setOf(
            "profile",
            "groups",
            "committees",
            "search",
            "interlock_tools",
            "interlock_cabinets",
            "bambu_printers",
            "short_links",
            "suggested_events",
            "suggested_courses",
            "notifications",
            "settings",
        )

    /** Actions a v1 flow may emit. */
    internal val FEATURE_ACTIONS =
        setOf(
            "view",
            "edit_start",
            "edit_submit",
            "search",
            "follow",
            "unfollow",
            "message",
            "print_watch",
            "copy",
            "create",
            "join",
            "leave",
        )

    internal val OUTCOMES = setOf("started", "completed", "failed", "abandoned")

    /**
     * Validates a feature_usage payload and returns the allow-listed fields to index, or null
     * when the payload is invalid. Only allow-listed keys are copied: client-supplied identity
     * keys (userid, ip, userAgent, sessionid, ...) never reach the log entry. Identity comes
     * only from the server session, hashed (see member_id_hash in handle()).
     */
    internal fun validateFeatureUsage(payload: Map<String, Any?>): Map<String, Any?>? {
      val feature = payload["feature"] as? String
      val action = payload["action"] as? String
      val outcome = payload["outcome"] as? String
      val durationMs = payload["duration_ms"]
      val entryPoint = payload["entry_point"]
      val validEnums =
          feature in FEATURES && action in FEATURE_ACTIONS && outcome in OUTCOMES
      val validOptional = isValidDuration(durationMs) && isValidEntryPoint(entryPoint)
      if (!validEnums || !validOptional) {
        return null
      }
      return buildMap {
        put("actionType", "feature_usage")
        put("feature", feature)
        put("action", action)
        put("outcome", outcome)
        if (durationMs != null) put("duration_ms", durationMs)
        if (entryPoint != null) {
          put(
              "entry_point",
              entryPoint.toString().substringBefore('?').substringBefore('#').take(MAX_VALUE_LENGTH))
        }
      }
    }

    /** duration_ms, when present, must be a non-negative number. */
    private fun isValidDuration(durationMs: Any?): Boolean =
        durationMs == null || (durationMs is Number && durationMs.toLong() >= 0)

    /** entry_point, when present, must be a path-only string (no scheme or host). */
    private fun isValidEntryPoint(entryPoint: Any?): Boolean =
        entryPoint == null ||
            (entryPoint is String && entryPoint.startsWith("/") && "://" !in entryPoint)

    /** Lowercase hex SHA-256; the raw username is never logged for feature_usage events. */
    internal fun sha256Hex(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
  }
}
