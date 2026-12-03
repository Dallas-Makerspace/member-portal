package org.dallasmakerspace.dashboards.tools

import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.dallasmakerspace.activedirectory.ADUser
import org.dallasmakerspace.activedirectory.IActiveDirectoryService
import org.dallasmakerspace.core.LoggerFactory
import org.dallasmakerspace.dashboards.DashboardMembers
import org.dallasmakerspace.dashboards.MemberRow
import org.dallasmakerspace.dashboards.ToolMode
import org.dallasmakerspace.models.Committee
import org.mockito.kotlin.any
import org.mockito.kotlin.argThat
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class RfidInterlockToolSourceTest {
  private val client: RfidInterlockClient = mock()
  private val directory: IActiveDirectoryService = mock()
  private val members: DashboardMembers = mock()
  private val source =
      RfidInterlockToolSource(client, directory, members, LoggerFactory(), Duration.ofMillis(10))
  private val shop = Committee(id = 901, name = "Test Shop", chairGroupName = null)
  private val other = Committee(id = 902, name = "Other Shop", chairGroupName = null)

  private fun data(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

  private fun user(name: String, enabled: Boolean = true) =
      ADUser(
          sAMAccountName = name,
          mail = "$name@example.test",
          givenName = null,
          sn = null,
          telephoneNumber = null,
          employeeID = null,
          displayName = name,
          objectGuid = "guid-$name",
          whenCreated = null,
          enabled = enabled,
          groups = emptyList())

  private fun configured() {
    whenever(client.isConfigured).thenReturn(true)
    whenever(client.committeeSlug).thenReturn("test-shop")
  }

  private suspend fun tools(json: String) {
    configured()
    whenever(client.query(argThat { startsWith("{ equipment(") })).thenReturn(data(json))
  }

  @Test
  fun `it serves only the configured committee`() {
    configured()
    assertTrue(source.serves(shop))
    assertFalse(source.serves(other))
    whenever(client.isConfigured).thenReturn(false)
    assertFalse(source.serves(shop))
  }

  @Test
  fun `a tool system that is not set up reports itself unavailable`() = runBlocking {
    whenever(client.isConfigured).thenReturn(false)
    assertEquals(ToolSnapshot.UNAVAILABLE, source.snapshot(shop))
  }

  @Test
  fun `a tool system that cannot be reached reports itself unavailable`() = runBlocking {
    configured()
    whenever(client.query(any())).thenAnswer { throw RfidInterlockException("down") }
    assertFalse(source.snapshot(shop).available)
  }

  @Test
  fun `maintenance mode lists only tools under maintenance`() = runBlocking {
    tools(
        """{"equipment":[
          {"id":"a1","name":" Planer ","isRelayOn":false,"isUnderMaintenance":true,"currentOperatorName":null},
          {"id":"b2","name":"Jointer","isRelayOn":true,"isUnderMaintenance":false,"currentOperatorName":null},
          {"id":"c3","name":"Lathe","isRelayOn":false,"isUnderMaintenance":false,"currentOperatorName":null}]}""")
    val snapshot = source.snapshot(shop)
    assertTrue(snapshot.available)
    assertEquals(listOf("Planer"), snapshot.rows(ToolMode.MAINTENANCE).map { it.name })
    assertEquals(listOf("Jointer"), snapshot.rows(ToolMode.IN_USE).map { it.name })
  }

  @Test
  fun `an in use tool is matched to a member through the operator's badge`() = runBlocking {
    tools(
        """{"equipment":[
          {"id":"b2","name":"Jointer","isRelayOn":true,"isUnderMaintenance":false,"currentOperatorName":"Pat Doe"},
          {"id":"c3","name":"Lathe","isRelayOn":false,"isUnderMaintenance":false,"currentOperatorName":null}]}""")
    whenever(client.query(argThat { startsWith("{ recentActivity(equipmentId: \"b2\"") }))
        .thenReturn(
            data(
                """{"recentActivity":[
                  {"eventDateTime":"2026-11-18T10:00:00Z","operatorId":"op9","operatorName":"Other Person","activityKind":"USER_ACTIVITY"},
                  {"eventDateTime":"2026-11-18T09:00:00Z","operatorId":"op1","operatorName":"Pat Doe","activityKind":"USER_ACTIVITY"},
                  {"eventDateTime":"2026-11-18T08:00:00Z","operatorId":"op2","operatorName":"Pat Doe","activityKind":"USER_ACTIVITY"}]}"""))
    whenever(client.query(argThat { startsWith("{ operators(id: \"op1\")") }))
        .thenReturn(data("""{"operators":[{"rfid":"0005978828"}]}"""))
    whenever(directory.getMembersByBadgeNumberList(listOf("0005978828", "5978828")))
        .thenReturn(mapOf("0005978828" to null, "5978828" to user("pdoe")))
    val row = MemberRow("pdoe", "Pat Doe")
    whenever(members.rows(listOf("pdoe"))).thenReturn(listOf(row))

    val snapshot = source.snapshot(shop)
    assertEquals(listOf("Jointer"), snapshot.rows(ToolMode.IN_USE).map { it.name })
    assertEquals(row, snapshot.rows(ToolMode.IN_USE).single().operator)
    assertEquals(setOf("pdoe"), snapshot.operatorUsernames())
  }

  @Test
  fun `an operator with no matching member is still shown by name`() = runBlocking {
    tools(
        """{"equipment":[
          {"id":"b2","name":"Jointer","isRelayOn":true,"isUnderMaintenance":false,"currentOperatorName":"Pat Doe"}]}""")
    whenever(client.query(argThat { startsWith("{ recentActivity(") }))
        .thenReturn(
            data(
                """{"recentActivity":[{"eventDateTime":"2026-11-18T09:00:00Z","operatorId":"op1","operatorName":"Pat Doe","activityKind":"USER_ACTIVITY"}]}"""))
    whenever(client.query(argThat { startsWith("{ operators(") }))
        .thenReturn(data("""{"operators":[{"rfid":"0000000"}]}"""))

    val row = source.snapshot(shop).rows(ToolMode.IN_USE).single()
    assertNull(row.operator)
    assertEquals("Pat Doe", row.operatorName)
  }

  @Test
  fun `changes sends the current tools, then only when they change`() = runBlocking {
    val idle = jointer(relayOn = false)
    val busy = jointer(relayOn = true)
    configured()
    whenever(client.query(argThat { startsWith("{ equipment(") }))
        .thenReturn(data(idle), data(idle), data(idle), data(busy))

    val seen = withTimeout(TIMEOUT_MS) { source.changes(shop).take(2).toList() }

    assertEquals(listOf(emptyList(), listOf("Jointer")), seen.map { s -> s.tools.map { it.name } })
  }

  @Test
  fun `changes reports an outage once and recovers`() = runBlocking {
    val idle = jointer(relayOn = false)
    configured()
    var calls = 0
    whenever(client.query(argThat { startsWith("{ equipment(") })).thenAnswer {
      calls++
      if (calls in 2..4) throw RfidInterlockException("down") else data(idle)
    }

    val seen = withTimeout(TIMEOUT_MS) { source.changes(shop).take(3).toList() }

    assertEquals(listOf(true, false, true), seen.map { it.available })
  }

  @Test
  fun `changes for a committee it doesn't serve says unavailable and stops`() = runBlocking {
    configured()
    assertEquals(listOf(ToolSnapshot.UNAVAILABLE), withTimeout(TIMEOUT_MS) { source.changes(other).toList() })
  }

  @Test
  fun `badges are tried as given and without padding`() {
    assertEquals(listOf("0005978828", "5978828"), badgeForms("0005978828"))
    assertEquals(listOf("1234567"), badgeForms("1234567"))
    assertEquals(emptyList(), badgeForms("0000000"))
    assertEquals(emptyList(), badgeForms(" "))
  }

  private fun jointer(relayOn: Boolean) =
      """{"equipment":[{"id":"b2","name":"Jointer","isRelayOn":$relayOn,"isUnderMaintenance":false}]}"""

  private companion object {
    const val TIMEOUT_MS = 5_000L
  }
}
