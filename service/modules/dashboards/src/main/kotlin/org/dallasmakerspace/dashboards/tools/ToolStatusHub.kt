package org.dallasmakerspace.dashboards.tools

import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.dallasmakerspace.core.LoggerFactory
import org.dallasmakerspace.dashboards.CommitteeAccess
import org.dallasmakerspace.dashboards.DashboardEvents
import org.dallasmakerspace.dashboards.DisplayStatus
import org.dallasmakerspace.dashboards.WidgetType
import org.dallasmakerspace.dashboards.db.DashboardRepository
import org.dallasmakerspace.dashboards.pagesToShow
import org.dallasmakerspace.models.Committee

/**
 * Pushes tool status to the TVs. A committee is watched only while the cast agent is listening and
 * one of its TVs is showing a dashboard with a tool status card; each change goes out as a TOOLS
 * event. Which tool system a committee uses is up to the [ToolStatusSource]s.
 */
@Singleton
class ToolStatusHub
internal constructor(
    private val sources: Set<ToolStatusSource>,
    private val repository: DashboardRepository,
    private val access: CommitteeAccess,
    private val events: DashboardEvents,
    loggerFactory: LoggerFactory,
    private val scope: CoroutineScope,
) {
  @Inject
  constructor(
      sources: Set<@JvmSuppressWildcards ToolStatusSource>,
      repository: DashboardRepository,
      access: CommitteeAccess,
      events: DashboardEvents,
      loggerFactory: LoggerFactory,
  ) : this(
      sources, repository, access, events, loggerFactory, CoroutineScope(SupervisorJob() + Dispatchers.IO))

  private val log = loggerFactory.create(javaClass)
  private val lock = Mutex()
  private val watches = ConcurrentHashMap<Int, Job>()
  private val latest = ConcurrentHashMap<Int, ToolSnapshot>()

  init {
    scope.launch { events.subscriptionCount.map { it > 0 }.distinctUntilChanged().collect { refresh() } }
  }

  fun supports(committee: Committee): Boolean = sourceFor(committee) != null

  /** The committee's tools: the watched state when there is one, otherwise asked for now. */
  suspend fun snapshot(committee: Committee): ToolSnapshot =
      latest[committee.id] ?: sourceFor(committee)?.snapshot(committee) ?: ToolSnapshot.UNAVAILABLE

  /** Works out again which committees to watch; call when a TV's status, pages or TVs change. */
  fun refresh() {
    scope.launch { lock.withLock { reconcile() } }
  }

  internal fun watching(): Set<Int> = watches.keys.toSet()

  @Suppress("TooGenericExceptionCaught")
  private suspend fun reconcile() {
    val wanted =
        try {
          wanted()
        } catch (e: Exception) {
          log.warn("Could not work out which TVs show tool status: ${e.message}")
          return
        }
    watches.keys.filter { it !in wanted }.forEach { id ->
      watches.remove(id)?.cancel()
      latest.remove(id)
      log.info("Stopped watching tool status for committee $id")
    }
    wanted.forEach { (id, watch) ->
      if (!watches.containsKey(id)) {
        log.info("Watching tool status for ${watch.first.name}")
        watches[id] = scope.launch { watch.second.changes(watch.first).collect { publish(id, it) } }
      }
    }
  }

  private fun publish(committeeId: Int, snapshot: ToolSnapshot) {
    if (!watches.containsKey(committeeId)) return
    if (latest.put(committeeId, snapshot) != snapshot) events.tools(committeeId, snapshot)
  }

  private suspend fun wanted(): Map<Int, Pair<Committee, ToolStatusSource>> {
    if (events.subscriptionCount.value == 0) return emptyMap()
    val showing =
        repository.allEnabledTargets()
            .filter { DisplayStatus.summarize(it.dto.lastStatus).dashboard }
            .map { it.committeeId }
            .toSet()
    val wanted = mutableMapOf<Int, Pair<Committee, ToolStatusSource>>()
    for (committee in showing.mapNotNull { access.committee(it) }) {
      val source = sourceFor(committee)
      if (source != null && access.hasDashboard(committee) && hasToolCard(committee.id)) {
        wanted[committee.id] = committee to source
      }
    }
    return wanted
  }

  private suspend fun hasToolCard(committeeId: Int): Boolean =
      pagesToShow(repository.loadPages(committeeId), null).any { page ->
        page.widgets.any { it.type == WidgetType.TOOL_STATUS }
      }

  private fun sourceFor(committee: Committee): ToolStatusSource? = sources.firstOrNull { it.serves(committee) }
}
