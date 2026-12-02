package org.dallasmakerspace.server.routes

import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.host
import io.ktor.server.request.path
import io.ktor.server.sessions.get
import io.ktor.server.sessions.sessions
import io.ktor.util.hex
import java.io.IOException
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch
import org.dallasmakerspace.server.common.AppConfig
import org.dallasmakerspace.server.common.logging.ElasticsearchClientManager
import org.dallasmakerspace.server.common.logging.LoggerFactory
import org.dallasmakerspace.server.plugins.UserSession

/** Builds and indexes feature_usage events; see docs/features/feature-usage-logging. */
@Singleton
class FeatureUsageLogger
internal constructor(signKey: ByteArray, loggerFactory: LoggerFactory) {

  @Inject
  constructor(
      appConfig: AppConfig,
      loggerFactory: LoggerFactory,
  ) : this(hex(appConfig.requireStringProperty("app.session.sign-key")), loggerFactory)

  private val log = loggerFactory.create(javaClass)
  private val idKey = hmac(signKey, KEY_LABEL.toByteArray(Charsets.UTF_8))
  private val windows = ConcurrentHashMap<String, Window>()

  private class Window(val minute: Long, var count: Int)

  /** Logs an event the server itself observed, e.g. a form save. No-op when signed out. */
  fun log(call: ApplicationCall, feature: String, action: String, outcome: String) {
    val session = signedIn(call) ?: return
    val payload =
        mapOf(
            "feature" to feature,
            "action" to action,
            "outcome" to outcome,
            "entry_point" to call.request.path(),
        )
    entry(call, session, payload)?.let { index(call, it) }
  }

  /** The session when a member is signed in, else null. */
  fun signedIn(call: ApplicationCall): UserSession? =
      call.sessions.get<UserSession>()?.takeIf { it.userId != null && it.sessionId != null }

  /** The document to index for a client payload, or null when the payload is invalid. */
  fun entry(
      call: ApplicationCall,
      session: UserSession,
      payload: Map<String, Any?>,
  ): Map<String, Any?>? {
    val usage = validate(payload) ?: return null
    return buildMap {
      putAll(usage)
      put("@timestamp", Instant.now().toString())
      put("app", "member-profile-ui")
      put("host", call.request.host())
      put("session_hash", pseudonym(session.sessionId.orEmpty()))
      put("member_id_hash", pseudonym(session.userId.orEmpty()))
    }
  }

  /** False once a session has sent [MAX_EVENTS_PER_MINUTE] events this minute. */
  fun allow(session: UserSession, nowMillis: Long = System.currentTimeMillis()): Boolean {
    val minute = nowMillis / MILLIS_PER_MINUTE
    if (windows.size > MAX_TRACKED_SESSIONS) windows.values.removeIf { it.minute < minute }
    val window =
        windows.compute(session.sessionId.orEmpty()) { _, w ->
          if (w == null || w.minute != minute) Window(minute, 1) else w.apply { count++ }
        }
    return window == null || window.count <= MAX_EVENTS_PER_MINUTE
  }

  fun index(call: ApplicationCall, entry: Map<String, Any?>) {
    call.application.launch(Dispatchers.IO) {
      try {
        ElasticsearchClientManager.client
            .index { i -> i.index("member-portal-logs").document(entry) }
            .await()
      } catch (e: IOException) {
        log.debug("Queueing feature_usage event for retry: ${e.message}")
        ElasticsearchClientManager.enqueueForRetry(entry)
      }
    }
  }

  /** Keyed so the hash can't be reversed by hashing a list of usernames. */
  internal fun pseudonym(value: String): String =
      hex(hmac(idKey, value.toByteArray(Charsets.UTF_8)))

  companion object {
    const val ACTION_TYPE = "feature_usage"
    private const val KEY_LABEL = "feature-usage-pseudonym-v1"
    private const val MAX_VALUE_LENGTH = 256
    private const val MAX_DURATION_MS = 24L * 60 * 60 * 1000
    private const val MAX_EVENTS_PER_MINUTE = 60
    private const val MAX_TRACKED_SESSIONS = 10_000
    private const val MILLIS_PER_MINUTE = 60_000L
    const val OTHER_ENTRY_POINT = "other"

    /** Why a flow failed: the HTTP status the server answered with, or no answer at all. */
    private val FAILURE_REASON = Regex("http_[1-5][0-9][0-9]|network")

    val FEATURES =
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
            "remote_access_tip",
        )

    val ACTIONS =
        setOf(
            "view",
            "edit_start",
            "edit_submit",
            "search",
            "follow",
            "unfollow",
            "message",
            "print_watch",
            "print_unwatch",
            "copy",
            "create",
            "join",
            "leave",
            "cta_click",
            "dismiss",
        )

    val OUTCOMES = setOf("started", "completed", "failed", "abandoned")

    /** Legacy events may not set these, so their mapping stays owned by feature_usage. */
    val RESERVED_KEYS =
        setOf(
            "feature",
            "action",
            "outcome",
            "entry_point",
            "duration_ms",
            "reason",
            "member_id_hash",
            "session_hash",
        )

    private val KNOWN_ROUTES = RouteFactory.Paths.entries.map { it.path }.toSet()

    /** Allow-listed fields of a valid payload; anything else, identity included, is dropped. */
    fun validate(payload: Map<String, Any?>): Map<String, Any?>? {
      val feature = payload["feature"] as? String
      val action = payload["action"] as? String
      val outcome = payload["outcome"] as? String
      val durationMs = payload["duration_ms"]
      val entryPoint = payload["entry_point"]
      val reason = payload["reason"]
      val valid =
          feature in FEATURES &&
              action in ACTIONS &&
              outcome in OUTCOMES &&
              (durationMs == null || isValidDuration(durationMs)) &&
              (entryPoint == null || (entryPoint is String && entryPoint.startsWith("/")))
      if (!valid) return null
      return buildMap {
        put("actionType", ACTION_TYPE)
        put("feature", feature)
        put("action", action)
        put("outcome", outcome)
        if (durationMs is Number) put("duration_ms", durationMs.toLong())
        if (entryPoint is String) put("entry_point", routeTemplate(entryPoint))
        if (reason is String && FAILURE_REASON.matches(reason)) put("reason", reason)
      }
    }

    /** The route template for a path, so usernames and ids never reach the log. */
    fun routeTemplate(path: String): String {
      val bare = path.substringBefore('?').substringBefore('#').take(MAX_VALUE_LENGTH)
      val template = RouteFactory.sanitizePathInternal(bare)
      return if (template in KNOWN_ROUTES) template else OTHER_ENTRY_POINT
    }

    private fun isValidDuration(value: Any): Boolean =
        value is Number && value.toDouble().let { it.isFinite() && it in 0.0..MAX_DURATION_MS.toDouble() }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run {
          init(SecretKeySpec(key, "HmacSHA256"))
          doFinal(data)
        }
  }
}
