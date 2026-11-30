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
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import org.dallasmakerspace.server.common.logging.LoggerFactory
import org.dallasmakerspace.server.plugins.UserSession
import org.dallasmakerspace.testing.plugins.configureContentNegotiation

/**
 * POST /api/track: the feature_usage event type (D2/D3/D9).
 *
 * The Elasticsearch index call happens asynchronously after the 204 response,
 * so the handler-level tests assert on the response status; the payload
 * shaping (allow-list, PII stripping, hashing) is covered by the pure
 * validation-function tests below.
 */
class ActionTrackingHandlerTest {

  private val handler = ActionTrackingHandler(LoggerFactory())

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
      val response =
          send(featureUsage(extra = ",\"duration_ms\":120,\"entry_point\":\"/search\""))
      assertEquals(HttpStatusCode.NoContent, response.status)
    }
  }

  @Test
  fun `a feature_usage event without a session is still accepted`() {
    withoutSession {
      assertEquals(HttpStatusCode.NoContent, send(featureUsage()).status)
    }
  }

  @Test
  fun `an unknown feature is rejected`() {
    withApi { assertEquals(HttpStatusCode.BadRequest, send(featureUsage(feature = "admin")).status) }
  }

  @Test
  fun `an unknown action is rejected`() {
    withApi { assertEquals(HttpStatusCode.BadRequest, send(featureUsage(action = "teleport")).status) }
  }

  @Test
  fun `an unknown outcome is rejected`() {
    withApi { assertEquals(HttpStatusCode.BadRequest, send(featureUsage(outcome = "done")).status) }
  }

  @Test
  fun `a negative duration is rejected`() {
    withApi {
      assertEquals(
          HttpStatusCode.BadRequest, send(featureUsage(extra = ",\"duration_ms\":-5")).status)
    }
  }

  @Test
  fun `an entry point that is not a path is rejected`() {
    withApi {
      assertEquals(
          HttpStatusCode.BadRequest,
          send(featureUsage(extra = ",\"entry_point\":\"search\"")).status)
      assertEquals(
          HttpStatusCode.BadRequest,
          send(featureUsage(extra = ",\"entry_point\":\"https://evil.example.test/x\"")).status)
    }
  }

  @Test
  fun `a feature_usage event missing a required field is rejected`() {
    withApi {
      assertEquals(
          HttpStatusCode.BadRequest,
          send("""{"actionType":"feature_usage","action":"search","outcome":"completed"}""").status)
      assertEquals(
          HttpStatusCode.BadRequest,
          send("""{"actionType":"feature_usage","feature":"search","outcome":"completed"}""").status)
      assertEquals(
          HttpStatusCode.BadRequest,
          send("""{"actionType":"feature_usage","feature":"search","action":"search"}""").status)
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
  fun `a generic tracking event is still accepted`() {
    withApi {
      assertEquals(
          HttpStatusCode.NoContent,
          send("""{"actionType":"search_result_click","resultRank":2}""").status)
    }
  }

  @Test
  fun `validateFeatureUsage keeps only allow-listed fields`() {
    val usage =
        ActionTrackingHandler.validateFeatureUsage(
            mapOf<String, Any?>(
                "actionType" to "feature_usage",
                "feature" to "search",
                "action" to "search",
                "outcome" to "completed",
                "duration_ms" to 120,
                "entry_point" to "/search?q=lathe#top",
                "userid" to "mia",
                "ip" to "127.0.0.1",
                "userAgent" to "TestAgent/1.0",
                "sessionid" to "sess-1",
            ))
    assertEquals(
        mapOf<String, Any?>(
            "actionType" to "feature_usage",
            "feature" to "search",
            "action" to "search",
            "outcome" to "completed",
            "duration_ms" to 120,
            "entry_point" to "/search",
        ),
        usage)
  }

  @Test
  fun `validateFeatureUsage rejects invalid payloads`() {
    val base =
        mapOf<String, Any?>(
            "actionType" to "feature_usage",
            "feature" to "search",
            "action" to "search",
            "outcome" to "completed",
        )
    assertNull(ActionTrackingHandler.validateFeatureUsage(base + ("feature" to "admin")))
    assertNull(ActionTrackingHandler.validateFeatureUsage(base + ("action" to "teleport")))
    assertNull(ActionTrackingHandler.validateFeatureUsage(base + ("outcome" to "done")))
    assertNull(ActionTrackingHandler.validateFeatureUsage(base + ("duration_ms" to -5)))
    assertNull(ActionTrackingHandler.validateFeatureUsage(base + ("duration_ms" to "fast")))
    assertNull(ActionTrackingHandler.validateFeatureUsage(base + ("entry_point" to "search")))
    assertNull(
        ActionTrackingHandler.validateFeatureUsage(
            base + ("entry_point" to "https://evil.example.test/x")))
    assertNull(ActionTrackingHandler.validateFeatureUsage(base - "feature"))
  }

  @Test
  fun `member id hashing is stable and never the raw username`() {
    // SHA-256("mia") — fake username, per the test-data rule.
    assertEquals(
        "a6ae07ad556c5f9348cc09c16ed17a437e65acc71e689c1b19f872f1dab3c9c1",
        ActionTrackingHandler.sha256Hex("mia"))
    assertEquals(
        ActionTrackingHandler.sha256Hex("mia"), ActionTrackingHandler.sha256Hex("mia"))
    assertNotEquals("mia", ActionTrackingHandler.sha256Hex("mia"))
    assertNotEquals(
        ActionTrackingHandler.sha256Hex("mia"), ActionTrackingHandler.sha256Hex("bob"))
  }
}
