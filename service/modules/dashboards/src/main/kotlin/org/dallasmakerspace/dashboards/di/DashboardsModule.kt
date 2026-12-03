package org.dallasmakerspace.dashboards.di

import dagger.Binds
import dagger.Module
import dagger.multibindings.IntoSet
import org.dallasmakerspace.dashboards.tools.RfidInterlockToolSource
import org.dallasmakerspace.dashboards.tools.ToolStatusSource

/** The tool systems the tool status card can read; each serves the committees it says it does. */
@Module
abstract class DashboardsModule {
  @Binds @IntoSet abstract fun rfidInterlock(source: RfidInterlockToolSource): ToolStatusSource
}
