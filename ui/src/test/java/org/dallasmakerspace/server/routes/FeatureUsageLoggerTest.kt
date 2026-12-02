package org.dallasmakerspace.server.routes

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.dallasmakerspace.server.common.logging.LoggerFactory
import org.dallasmakerspace.server.plugins.UserSession

class FeatureUsageLoggerTest {

  private val base =
      mapOf<String, Any?>(
          "actionType" to "feature_usage",
          "feature" to "search",
          "action" to "search",
          "outcome" to "completed",
      )

  @Test
  fun `validate keeps only allow-listed fields`() {
    val usage =
        FeatureUsageLogger.validate(
            base +
                mapOf(
                    "duration_ms" to 120.0,
                    "entry_point" to "/search?q=lathe#top",
                    "userid" to "jdoe",
                    "ip" to "192.0.2.1",
                    "userAgent" to "TestAgent/1.0",
                    "sessionid" to "sess-1",
                ))
    assertEquals(base + mapOf("duration_ms" to 120L, "entry_point" to "/search"), usage)
  }

  @Test
  fun `validate keeps a failure reason that is a status or network, and drops anything else`() {
    assertEquals(
        base + ("reason" to "http_409"), FeatureUsageLogger.validate(base + ("reason" to "http_409")))
    assertEquals(
        base + ("reason" to "network"), FeatureUsageLogger.validate(base + ("reason" to "network")))
    assertEquals(base, FeatureUsageLogger.validate(base + ("reason" to "jdoe@example.test")))
    assertEquals(base, FeatureUsageLogger.validate(base + ("reason" to "http_999")))
  }

  @Test
  fun `validate accepts the remote access tip events`() {
    val tip = base + mapOf("feature" to "remote_access_tip", "entry_point" to "/remote-access")
    for (action in listOf("view", "cta_click", "dismiss")) {
      assertEquals(
          tip + ("action" to action) + ("entry_point" to FeatureUsageLogger.routeTemplate("/remote-access")),
          FeatureUsageLogger.validate(tip + ("action" to action)))
    }
  }

  @Test
  fun `validate rejects invalid payloads`() {
    assertNull(FeatureUsageLogger.validate(base + ("feature" to "admin")))
    assertNull(FeatureUsageLogger.validate(base + ("action" to "teleport")))
    assertNull(FeatureUsageLogger.validate(base + ("outcome" to "done")))
    assertNull(FeatureUsageLogger.validate(base + ("duration_ms" to -5)))
    assertNull(FeatureUsageLogger.validate(base + ("duration_ms" to "fast")))
    assertNull(FeatureUsageLogger.validate(base + ("duration_ms" to Double.NaN)))
    assertNull(FeatureUsageLogger.validate(base + ("duration_ms" to Double.POSITIVE_INFINITY)))
    assertNull(FeatureUsageLogger.validate(base + ("entry_point" to "search")))
    assertNull(FeatureUsageLogger.validate(base + ("entry_point" to "https://evil.example.test/x")))
    assertNull(FeatureUsageLogger.validate(base - "feature"))
  }

  @Test
  fun `entry points become route templates, so no username or id is logged`() {
    assertEquals(
        "/profile/@{preferred_username}/settings",
        FeatureUsageLogger.routeTemplate("/profile/@jdoe/settings"))
    assertEquals(
        "/profile/@{preferred_username}", FeatureUsageLogger.routeTemplate("/profile/@jdoe"))
    assertEquals("/short-links/{id}", FeatureUsageLogger.routeTemplate("/short-links/42"))
    assertEquals("/groups/{group_slug}", FeatureUsageLogger.routeTemplate("/groups/test-group"))
    assertEquals("other", FeatureUsageLogger.routeTemplate("//evil.example.test/x"))
    assertEquals("other", FeatureUsageLogger.routeTemplate("/no/such/page\nwith junk"))
  }

  @Test
  fun `pseudonyms are keyed, stable and distinct`() {
    val logger = FeatureUsageLogger(ByteArray(32) { 1 }, LoggerFactory())
    val otherKey = FeatureUsageLogger(ByteArray(32) { 2 }, LoggerFactory())
    // Plain SHA-256 of the fake username "mia"; a keyed hash must not match it.
    val unkeyed = "a6ae07ad556c5f9348cc09c16ed17a437e65acc71e689c1b19f872f1dab3c9c1"
    assertEquals(logger.pseudonym("mia"), logger.pseudonym("mia"))
    assertEquals(64, logger.pseudonym("mia").length)
    assertNotEquals(unkeyed, logger.pseudonym("mia"))
    assertNotEquals(logger.pseudonym("mia"), logger.pseudonym("bob"))
    assertNotEquals(logger.pseudonym("mia"), otherKey.pseudonym("mia"))
  }

  @Test
  fun `each session gets 60 events a minute`() {
    val logger = FeatureUsageLogger(ByteArray(32), LoggerFactory())
    val session = UserSession(sessionId = "sess-1", userId = "mia")
    val minute = 1_000L * 60_000L
    repeat(60) { assertTrue(logger.allow(session, minute)) }
    assertFalse(logger.allow(session, minute))
    assertTrue(logger.allow(UserSession(sessionId = "sess-2", userId = "bob"), minute))
    assertTrue(logger.allow(session, minute + 60_000L))
  }
}
