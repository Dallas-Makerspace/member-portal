package org.dallasmakerspace.server.bambustatus

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BambuStatusViewModelTest {

  @Test
  fun `formatRemainingTime shows hours and minutes when over an hour`() {
    // remaining_time is in MINUTES on the wire, not seconds - see BambuddyModels.kt.
    assertEquals("1h 12m", formatRemainingTime(72))
  }

  @Test
  fun `formatRemainingTime shows only minutes when under an hour`() {
    assertEquals("45m", formatRemainingTime(45))
  }

  @Test
  fun `formatRemainingTime is blank for null, zero, or negative values`() {
    assertEquals("", formatRemainingTime(null))
    assertEquals("", formatRemainingTime(0))
    assertEquals("", formatRemainingTime(-5))
  }

  // Fixed reference instant (noon America/Chicago) so ETA tests don't depend on when they run.
  private val noonChicago = Instant.parse("2026-01-15T18:00:00Z") // 12:00 PM America/Chicago (CST)

  @Test
  fun `formatEta shows a plain time for later the same day`() {
    assertEquals("12:45 PM", formatEta(45, noonChicago))
  }

  @Test
  fun `formatEta includes the day name when it crosses midnight`() {
    // 50h59m from noon on Thursday the 15th lands at 2:59 PM Saturday the 17th.
    assertEquals("Sat 2:59 PM", formatEta(50 * 60 + 59, noonChicago))
  }

  @Test
  fun `formatEta is blank for null, zero, or negative values`() {
    assertEquals("", formatEta(null))
    assertEquals("", formatEta(0))
    assertEquals("", formatEta(-5))
  }

  private fun printer(
      state: String,
      progress: Int? = null,
      remainingTimeMinutes: Int? = null,
      currentJobName: String? = null,
      nextJobName: String? = null,
  ): Map<String, Any?> =
      mapOf(
          "id" to "p1",
          "name" to "Printer 1",
          "model" to "X1C",
          "state" to state,
          "progress" to progress,
          "remainingTimeMinutes" to remainingTimeMinutes,
          "layerNum" to null,
          "totalLayers" to null,
          "currentJobName" to currentJobName,
          "nextJobName" to nextJobName,
      )

  @Test
  fun `a running printer is marked printing with a friendly state label`() {
    val vm = buildPrinterViewModel(printer(state = "RUNNING", progress = 42, remainingTimeMinutes = 45))

    assertTrue(vm["isPrinting"] as Boolean)
    assertFalse(vm["isOffline"] as Boolean)
    assertEquals("Printing", vm["stateLabel"])
    assertEquals("text-bg-primary", vm["badgeClass"])
    assertEquals(42, vm["progress"])
    assertEquals("45m", vm["remainingTimeDisplay"])
  }

  @Test
  fun `an idle printer is neither printing nor offline`() {
    val vm = buildPrinterViewModel(printer(state = "IDLE", nextJobName = "Bracket.3mf"))

    assertFalse(vm["isPrinting"] as Boolean)
    assertFalse(vm["isOffline"] as Boolean)
    assertTrue(vm["isIdle"] as Boolean)
    assertFalse(vm["needsAttention"] as Boolean)
    assertEquals("Available", vm["stateLabel"])
    assertEquals("text-bg-success", vm["badgeClass"])
    assertEquals("Bracket.3mf", vm["nextJobName"])
  }

  @Test
  fun `an offline printer is flagged offline regardless of other fields`() {
    val vm = buildPrinterViewModel(printer(state = "OFFLINE"))

    assertTrue(vm["isOffline"] as Boolean)
    assertFalse(vm["isPrinting"] as Boolean)
    assertEquals("text-bg-secondary", vm["badgeClass"])
  }

  @Test
  fun `an unknown state falls back to offline styling rather than looking available`() {
    val vm = buildPrinterViewModel(printer(state = "SOME_NEW_FIRMWARE_STATE"))

    assertTrue(vm["isOffline"] as Boolean)
    assertEquals("Unknown", vm["stateLabel"])
  }

  @Test
  fun `a paused printer is distinguished from an actively running one`() {
    val vm = buildPrinterViewModel(printer(state = "PAUSE", progress = 50))

    assertTrue(vm["isPrinting"] as Boolean) // still shows the progress/job block
    assertFalse(vm["needsAttention"] as Boolean)
    assertEquals("Paused", vm["stateLabel"])
    assertEquals("text-bg-warning", vm["badgeClass"])
  }

  @Test
  fun `a failed printer needs attention and is never colored as available`() {
    val vm = buildPrinterViewModel(printer(state = "FAILED"))

    assertTrue(vm["needsAttention"] as Boolean)
    assertFalse(vm["isPrinting"] as Boolean)
    assertFalse(vm["isIdle"] as Boolean)
    assertEquals("text-bg-danger", vm["badgeClass"])
  }

  @Test
  fun `a finished printer is its own category, not needs-attention, and never colored as available`() {
    // Firmware only reports whether a NEW print has started, not whether a person removed the
    // part - so FINISH must not inflate "needs attention" the way an actual FAILED does.
    val vm = buildPrinterViewModel(printer(state = "FINISH"))

    assertTrue(vm["isFinished"] as Boolean)
    assertFalse(vm["needsAttention"] as Boolean)
    assertFalse(vm["isIdle"] as Boolean)
    assertEquals("finished", vm["filterCategory"])
    assertEquals("text-bg-info", vm["badgeClass"])
  }

  @Test
  fun `a finished printer surfaces who ran the previous print`() {
    val vm =
        buildPrinterViewModel(
            printer(state = "FINISH") + mapOf("previousPrintedByUsername" to "asmith"))

    assertEquals("asmith", vm["previousPrintedByUsername"])
  }

  // -------------------------------------------------------------------------------------------
  // Notification watch state (bambu-notifications)
  // -------------------------------------------------------------------------------------------

  private fun watchedPrinter(
      state: String = "RUNNING",
      printedByUsername: String? = "jdoe",
      nextPrintedByUsername: String? = null,
  ): Map<String, Any?> =
      mapOf(
          "id" to 7,
          "name" to "Printer 7",
          "model" to "X1C",
          "state" to state,
          "progress" to 10,
          "remainingTimeMinutes" to 90,
          "layerNum" to null,
          "totalLayers" to null,
          "currentJobName" to "Current.3mf",
          "nextJobName" to "Next.3mf",
          "printedByUsername" to printedByUsername,
          "nextPrintedByUsername" to nextPrintedByUsername,
          "currentQueueId" to 70,
          "nextQueueId" to 71,
      )

  private fun watchMap(id: Long, scope: String, printerId: Int = 7, queueId: Int): Map<String, Any?> =
      mapOf(
          "id" to id,
          "scope" to scope,
          "printerId" to printerId,
          "queueId" to queueId,
          "status" to "ARMED",
      )

  @Test
  fun `the viewer's own current job is flagged and an armed watch is matched to it`() {
    val vm =
        buildPrinterViewModel(
            watchedPrinter(),
            viewerUsername = "jdoe",
            watches = listOf(watchMap(5L, "OWN_JOB", queueId = 70)),
            notificationsEnabled = true)

    assertEquals(true, vm["isOwnCurrentJob"])
    assertEquals(5L, vm["currentJobWatchId"])
    assertEquals(null, vm["availableWatchId"])
  }

  @Test
  fun `another member's job is not flagged as own, and their available watch is matched`() {
    val vm =
        buildPrinterViewModel(
            watchedPrinter(printedByUsername = "asmith"),
            viewerUsername = "jdoe",
            watches = listOf(watchMap(9L, "PRINTER_AVAILABLE", queueId = 70)),
            notificationsEnabled = true)

    assertEquals(false, vm["isOwnCurrentJob"])
    assertEquals(9L, vm["availableWatchId"])
  }

  @Test
  fun `the viewer's queued next job is flagged with its watch`() {
    val vm =
        buildPrinterViewModel(
            watchedPrinter(printedByUsername = "asmith", nextPrintedByUsername = "jdoe"),
            viewerUsername = "jdoe",
            watches = listOf(watchMap(6L, "OWN_JOB", queueId = 71)),
            notificationsEnabled = true)

    assertEquals(true, vm["isOwnNextJob"])
    assertEquals(6L, vm["nextJobWatchId"])
    assertEquals(false, vm["isOwnCurrentJob"])
  }

  @Test
  fun `watch state is hidden when notifications are off for the viewer`() {
    val vm =
        buildPrinterViewModel(
            watchedPrinter(),
            viewerUsername = "jdoe",
            watches = listOf(watchMap(5L, "OWN_JOB", queueId = 70)),
            notificationsEnabled = false)

    assertEquals(false, vm["isOwnCurrentJob"])
    assertEquals(false, vm["isOwnNextJob"])
    assertEquals(null, vm["currentJobWatchId"])
    assertEquals(null, vm["availableWatchId"])
  }

  @Test
  fun `a watch for a different printer or queue row does not match`() {
    val vm =
        buildPrinterViewModel(
            watchedPrinter(),
            viewerUsername = "jdoe",
            watches =
                listOf(
                    watchMap(5L, "OWN_JOB", printerId = 8, queueId = 70),
                    watchMap(6L, "OWN_JOB", queueId = 99)),
            notificationsEnabled = true)

    assertEquals(true, vm["isOwnCurrentJob"]) // ownership is about the job, not the watch
    assertEquals(null, vm["currentJobWatchId"])
  }

  @Test
  fun `no viewer means no own-job flags`() {
    val vm =
        buildPrinterViewModel(
            watchedPrinter(), viewerUsername = null, notificationsEnabled = true)

    assertEquals(false, vm["isOwnCurrentJob"])
    assertEquals(false, vm["isOwnNextJob"])
  }

  @Test
  fun `isMine covers the viewer's running print and their finished one, even with notifications off`() {
    val running = printer(state = "RUNNING") + ("printedByUsername" to "jdoe")
    val finished = printer(state = "FINISH") + ("previousPrintedByUsername" to "jdoe")
    val someoneElse = printer(state = "RUNNING") + ("printedByUsername" to "asmith")

    assertEquals(true, buildPrinterViewModel(running, viewerUsername = "jdoe")["isMine"])
    assertEquals(true, buildPrinterViewModel(finished, viewerUsername = "jdoe")["isMine"])
    assertEquals(false, buildPrinterViewModel(someoneElse, viewerUsername = "jdoe")["isMine"])
    assertEquals(false, buildPrinterViewModel(running)["isMine"])
  }

  @Test
  fun `sortByFreeTime puts free printers first, then done, then printing by time left`() {
    fun named(name: String, state: String, minutes: Int? = null) =
        buildPrinterViewModel(printer(state = state, remainingTimeMinutes = minutes) + ("name" to name))

    val sorted =
        sortByFreeTime(
            listOf(
                named("off", "OFFLINE"),
                named("long", "RUNNING", 300),
                named("done", "FINISH"),
                named("failed", "FAILED"),
                named("short", "RUNNING", 20),
                named("free", "IDLE"),
            ))

    assertEquals(listOf("free", "done", "short", "long", "failed", "off"), sorted.map { it["name"] })
  }

  @Test
  fun `camera placeholder passes through only as a base64 JPEG data URI`() {
    fun placeholderOf(value: String?) =
        buildPrinterViewModel(mapOf("id" to 1, "state" to "IDLE", "cameraPlaceholder" to value))["cameraPlaceholder"]

    assertEquals("data:image/jpeg;base64,/9j/4AAQ+Sk=", placeholderOf("data:image/jpeg;base64,/9j/4AAQ+Sk="))
    assertEquals(null, placeholderOf(null))
    assertEquals(null, placeholderOf("data:image/jpeg;base64,abc); background: red"))
    assertEquals(null, placeholderOf("https://example.test/x.jpg"))
  }
}
