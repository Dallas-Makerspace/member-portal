package org.dallasmakerspace.dashboards.tools

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import org.dallasmakerspace.dashboards.MemberRow
import org.dallasmakerspace.dashboards.ToolMode
import org.dallasmakerspace.dashboards.ToolRow
import org.dallasmakerspace.models.Committee

/** One tool as a committee's tool system reports it. */
@Serializable
data class ToolState(
    val name: String,
    val inUse: Boolean,
    val underMaintenance: Boolean,
    val operator: MemberRow? = null,
    val operatorName: String? = null,
)

/** A committee's tools; [available] is false when its tool system could not be reached. */
@Serializable
data class ToolSnapshot(val available: Boolean, val tools: List<ToolState> = emptyList()) {
  fun rows(mode: ToolMode): List<ToolRow> =
      when (mode) {
        ToolMode.IN_USE ->
            tools.filter { it.inUse }.map { ToolRow(it.name, it.operator, it.operatorName) }
        ToolMode.MAINTENANCE -> tools.filter { it.underMaintenance }.map { ToolRow(name = it.name) }
      }

  fun operatorUsernames(): Set<String> =
      tools.filter { it.inUse }.mapNotNull { it.operator?.username }.toSet()

  companion object {
    val UNAVAILABLE = ToolSnapshot(false)
  }
}

/**
 * A tool system that can say which of a committee's tools are in use or under maintenance. Each
 * committee uses at most one; add a source with `@Binds @IntoSet` in `DashboardsModule`.
 */
interface ToolStatusSource {
  fun serves(committee: Committee): Boolean

  /** The tools right now. */
  suspend fun snapshot(committee: Committee): ToolSnapshot

  /**
   * The current tools, then again each time they change. Collecting it is what keeps the source
   * watching, so it is only collected while a TV is showing the committee's tool status.
   */
  fun changes(committee: Committee): Flow<ToolSnapshot>
}
