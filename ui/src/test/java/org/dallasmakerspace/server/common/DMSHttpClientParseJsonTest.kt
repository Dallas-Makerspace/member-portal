package org.dallasmakerspace.server.common

import kotlin.test.Test
import kotlin.test.assertEquals

class DMSHttpClientParseJsonTest {

  @Test
  fun `an object becomes a Map and an array becomes a List`() {
    val envelope = DMSHttpClient.parseJson("""{"status":"SUCCESS","data":[]}""")
    assertEquals(mapOf("status" to "SUCCESS", "data" to emptyList<Any>()), envelope)
    assertEquals(listOf(mapOf("id" to 1)), DMSHttpClient.parseJson("""[{"id":1}]"""))
  }
}
