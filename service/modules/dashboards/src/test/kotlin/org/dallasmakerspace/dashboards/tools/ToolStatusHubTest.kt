package org.dallasmakerspace.dashboards.tools

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.dallasmakerspace.core.LoggerFactory
import org.dallasmakerspace.dashboards.CastTargetDto
import org.dallasmakerspace.dashboards.CommitteeAccess
import org.dallasmakerspace.dashboards.DashboardEvent
import org.dallasmakerspace.dashboards.DashboardEvents
import org.dallasmakerspace.dashboards.PageDto
import org.dallasmakerspace.dashboards.WidgetDto
import org.dallasmakerspace.dashboards.WidgetType
import org.dallasmakerspace.dashboards.db.CastTargetRow
import org.dallasmakerspace.dashboards.db.DashboardRepository
import org.dallasmakerspace.models.Committee
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class ToolStatusHubTest {
  private val shop = Committee(id = 901, name = "Test Shop", chairGroupName = null)
  private val repository: DashboardRepository = mock()
  private val access: CommitteeAccess = mock()
  private val events = DashboardEvents()
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val agent = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val source = FakeSource()
  private val hub = ToolStatusHub(setOf(source), repository, access, events, LoggerFactory(), scope)

  @AfterTest
  fun tearDown() {
    agent.cancel()
    scope.cancel()
  }

  private class FakeSource : ToolStatusSource {
    val updates = MutableSharedFlow<ToolSnapshot>(replay = 1)
    var collectors = 0

    override fun serves(committee: Committee) = committee.id == 901

    override suspend fun snapshot(committee: Committee) = ToolSnapshot(true, listOf(tool("Asked")))

    override fun changes(committee: Committee): Flow<ToolSnapshot> =
        updates.onSubscription { collectors++ }
  }

  private suspend fun tv(status: String?, toolCard: Boolean = true) {
    whenever(access.committee(901)).thenReturn(shop)
    whenever(access.hasDashboard(any())).thenReturn(true)
    whenever(repository.allEnabledTargets())
        .thenReturn(listOf(CastTargetRow(901, 1, dto = CastTargetDto(id = 1, name = "TV", lastStatus = status))))
    val widgets = listOf(WidgetDto(0, if (toolCard) WidgetType.TOOL_STATUS else WidgetType.TEXT_IMAGE))
    whenever(repository.loadPages(901)).thenReturn(listOf(PageDto(title = "Tools", widgets = widgets)))
  }

  private suspend fun agentListening(): MutableList<DashboardEvent> {
    val seen = mutableListOf<DashboardEvent>()
    agent.launch { events.events.collect { synchronized(seen) { seen += it } } }
    withTimeout(TIMEOUT_MS) { events.subscriptionCount.first { it > 0 } }
    return seen
  }

  private suspend fun eventually(check: () -> Boolean) {
    withTimeout(TIMEOUT_MS) { while (!check()) delay(5) }
  }

  @Test
  fun `nothing is watched while the cast agent isn't listening`() = runBlocking {
    tv("Committee dashboard")
    hub.refresh()
    delay(100)
    assertEquals(emptySet(), hub.watching())
  }

  @Test
  fun `a TV showing a tool card is watched and each change is pushed`() = runBlocking {
    tv("Committee dashboard")
    val seen = agentListening()
    eventually { hub.watching() == setOf(901) }

    source.updates.emit(ToolSnapshot(true, listOf(tool("Jointer"))))
    eventually { synchronized(seen) { seen.any { it.type == DashboardEvent.TOOLS } } }

    val pushed = synchronized(seen) { seen.single { it.type == DashboardEvent.TOOLS } }
    assertEquals(901, pushed.committeeId)
    assertEquals(listOf("Jointer"), pushed.tools!!.tools.map { it.name })
    assertEquals(listOf("Jointer"), hub.snapshot(shop).tools.map { it.name })
  }

  @Test
  fun `the same tools are not pushed twice`() = runBlocking {
    tv("Committee dashboard")
    val seen = agentListening()
    eventually { hub.watching() == setOf(901) }

    repeat(3) { source.updates.emit(ToolSnapshot(true, listOf(tool("Jointer")))) }
    delay(100)

    assertEquals(1, synchronized(seen) { seen.count { it.type == DashboardEvent.TOOLS } })
  }

  @Test
  fun `watching stops when the TV stops showing the dashboard`() = runBlocking {
    tv("Committee dashboard")
    agentListening()
    eventually { hub.watching() == setOf(901) }

    tv("offline")
    hub.refresh()
    eventually { hub.watching().isEmpty() }

    assertEquals(listOf("Asked"), hub.snapshot(shop).tools.map { it.name })
  }

  @Test
  fun `a dashboard without a tool card is not watched`() = runBlocking {
    tv("Committee dashboard", toolCard = false)
    agentListening()
    delay(100)
    hub.refresh()
    delay(100)
    assertEquals(emptySet(), hub.watching())
    assertTrue(source.collectors == 0)
  }

  @Test
  fun `a committee with no tool system is unavailable`() = runBlocking {
    val other = Committee(id = 902, name = "Other Shop", chairGroupName = null)
    assertEquals(ToolSnapshot.UNAVAILABLE, hub.snapshot(other))
    assertEquals(false, hub.supports(other))
  }

  private companion object {
    const val TIMEOUT_MS = 5_000L

    fun tool(name: String) = ToolState(name = name, inUse = true, underMaintenance = false)
  }
}
