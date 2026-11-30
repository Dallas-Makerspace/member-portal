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
import java.time.Instant
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch
import org.dallasmakerspace.server.common.logging.ElasticsearchClientManager
import org.dallasmakerspace.server.common.logging.LoggerFactory
import org.dallasmakerspace.server.plugins.UserSession

class ActionTrackingHandler
@Inject
constructor(
    loggerFactory: LoggerFactory,
    private val featureUsage: FeatureUsageLogger,
) : IRouteHandler {
  private val log = loggerFactory.create(javaClass)

  @Suppress("TooGenericExceptionCaught", "SwallowedException")
  override suspend fun handle(call: ApplicationCall) {
    if (call.request.httpMethod != HttpMethod.Post) {
      call.respond(HttpStatusCode.MethodNotAllowed)
      return
    }

    val payload =
        try {
          call.receive<Map<String, Any?>>()
        } catch (e: Exception) {
          log.warn("Invalid tracking payload: ${e.message}")
          null
        }
    val actionType = payload?.get("actionType") as? String
    if (payload == null || actionType.isNullOrBlank()) {
      call.respond(HttpStatusCode.BadRequest)
      return
    }

    if (actionType == FeatureUsageLogger.ACTION_TYPE) {
      handleFeatureUsage(call, payload)
    } else {
      call.respond(HttpStatusCode.NoContent)
      index(call, legacyEntry(call, payload))
    }
  }

  private suspend fun handleFeatureUsage(call: ApplicationCall, payload: Map<String, Any?>) {
    val session = featureUsage.signedIn(call)
    if (session == null) {
      call.respond(HttpStatusCode.Unauthorized)
      return
    }
    val entry = featureUsage.entry(call, session, payload)
    when {
      entry == null -> call.respond(HttpStatusCode.BadRequest)
      !featureUsage.allow(session) -> call.respond(HttpStatusCode.TooManyRequests)
      else -> {
        call.respond(HttpStatusCode.NoContent)
        featureUsage.index(call, entry)
      }
    }
  }

  private fun legacyEntry(call: ApplicationCall, payload: Map<String, Any?>): Map<String, Any?> {
    val session = call.sessions.get<UserSession>()
    return buildMap {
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

  @Suppress("SwallowedException")
  private fun index(call: ApplicationCall, logEntry: Map<String, Any?>) {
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

  companion object {
    private const val MAX_KEYS = 20
    private const val MAX_KEY_LENGTH = 64
    private const val MAX_VALUE_LENGTH = 1024

    /** Client fields only: scalars, capped in count and length. Server fields are added after. */
    internal fun sanitize(payload: Map<String, Any?>): Map<String, Any?> =
        payload.entries
            .filter { (k, v) ->
              k.length <= MAX_KEY_LENGTH && k !in FeatureUsageLogger.RESERVED_KEYS && isScalar(v)
            }
            .take(MAX_KEYS)
            .associate { (k, v) -> k to if (v is String) v.take(MAX_VALUE_LENGTH) else v }

    private fun isScalar(v: Any?) = v == null || v is String || v is Number || v is Boolean
  }
}
