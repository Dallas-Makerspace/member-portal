package org.dallasmakerspace.server.routes

import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.install
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.sessions.Sessions
import io.ktor.server.sessions.cookie
import io.ktor.server.sessions.sessions
import io.ktor.server.sessions.set
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import org.dallasmakerspace.server.common.logging.LoggerFactory
import org.dallasmakerspace.server.plugins.UserSession
import org.dallasmakerspace.testing.plugins.configureContentNegotiation

/** POST /api/track. Payload shaping is covered by FeatureUsageLoggerTest. */
class ActionTrackingHandlerTest {

  private val handler =
      ActionTrackingHandler(LoggerFactory(), FeatureUsageLogger(ByteArray(32), LoggerFactory()))

  private fun withApi(block: suspend ApplicationTestBuilder.() -> Unit) {
    testApplication {
      application {
        configureContentNegotiation()
        install(Sessions) { cookie<UserSession>("user_session") }
        routing { post("/api/track") { asUser(handler) } }
      }
      block()
    }
  }

  private fun withoutSession(block: suspend ApplicationTestBuilder.() -> Unit) {
    testApplication {
      application {
        configureContentNegotiation()
        install(Sessions) { cookie<UserSession>("user_session") }
        routing { post("/api/track") { handler.handleBase(call) } }
      }
      block()
    }
  }

  private suspend fun RoutingContext.asUser(handler: IRouteHandler) {
    call.sessions.set(UserSession(accessToken = "tok-mia", sessionId = "sess-1", userId = "mia"))
    handler.handleBase(call)
  }

  private suspend fun ApplicationTestBuilder.send(body: String): HttpResponse =
      client.post("/api/track") {
        header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
        header(HttpHeaders.Host, "localhost")
        setBody(body)
      }

  private fun featureUsage(
      feature: String = "search",
      action: String = "search",
      outcome: String = "completed",
      extra: String = "",
  ): String =
      """{"actionType":"feature_usage","feature":"$feature","action":"$action","outcome":"$outcome"$extra}"""

  @Test
  fun `a valid feature_usage event is accepted`() {
    withApi {
      val response = send(featureUsage(extra = ",\"duration_ms\":120,\"entry_point\":\"/search\""))
      assertEquals(HttpStatusCode.NoContent, response.status)
    }
  }

  @Test
  fun `a feature_usage event without a signed-in member is refused`() {
    withoutSession { assertEquals(HttpStatusCode.Unauthorized, send(featureUsage()).status) }
  }

  @Test
  fun `an invalid feature_usage event is rejected`() {
    withApi {
      assertEquals(HttpStatusCode.BadRequest, send(featureUsage(feature = "admin")).status)
      assertEquals(HttpStatusCode.BadRequest, send(featureUsage(action = "teleport")).status)
      assertEquals(HttpStatusCode.BadRequest, send(featureUsage(outcome = "done")).status)
      assertEquals(
          HttpStatusCode.BadRequest, send(featureUsage(extra = ",\"duration_ms\":-5")).status)
      assertEquals(
          HttpStatusCode.BadRequest,
          send(featureUsage(extra = ",\"entry_point\":\"https://evil.example.test/x\"")).status)
      assertEquals(
          HttpStatusCode.BadRequest,
          send("""{"actionType":"feature_usage","action":"search","outcome":"completed"}""").status)
    }
  }

  @Test
  fun `a session sending too many events is throttled`() {
    withApi {
      val statuses = (1..61).map { send(featureUsage()).status }
      assertEquals(HttpStatusCode.NoContent, statuses.first())
      assertEquals(HttpStatusCode.TooManyRequests, statuses.last())
    }
  }

  @Test
  fun `a missing or blank actionType is rejected`() {
    withApi {
      assertEquals(HttpStatusCode.BadRequest, send("""{"feature":"search"}""").status)
      assertEquals(HttpStatusCode.BadRequest, send("""{"actionType":""}""").status)
    }
  }

  @Test
  fun `a body that is not JSON is a bad request`() {
    withApi { assertEquals(HttpStatusCode.BadRequest, send("not json").status) }
  }

  @Test
  fun `a generic tracking event is still accepted, signed in or not`() {
    val body = """{"actionType":"search_result_click","resultRank":2}"""
    withApi { assertEquals(HttpStatusCode.NoContent, send(body).status) }
    withoutSession { assertEquals(HttpStatusCode.NoContent, send(body).status) }
  }

  @Test
  fun `generic events can't set feature_usage fields`() {
    val sanitized =
        ActionTrackingHandler.sanitize(
            mapOf(
                "actionType" to "search_open",
                "trigger" to "click",
                "feature" to true,
                "duration_ms" to "slow",
                "member_id_hash" to "forged",
            ))
    assertEquals(
        mapOf<String, Any?>("actionType" to "search_open", "trigger" to "click"), sanitized)
  }
}
