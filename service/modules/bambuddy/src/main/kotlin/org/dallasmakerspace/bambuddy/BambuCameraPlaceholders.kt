package org.dallasmakerspace.bambuddy

import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.imageio.ImageIO
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

private const val PLACEHOLDER_WIDTH = 24
private const val DECODE_OVERSAMPLE = 4
private const val REBUILD_AFTER_MS = 60_000L
private const val DATA_URI_PREFIX = "data:image/jpeg;base64,"

/** Tiny copies of the last camera snapshot served per printer, shown blurred while the real one loads. */
@Singleton
class BambuCameraPlaceholders internal constructor(private val scope: CoroutineScope) {
  @Inject constructor() : this(CoroutineScope(SupervisorJob() + Dispatchers.Default))

  private val placeholders = ConcurrentHashMap<Int, String>()
  private val builtAt = ConcurrentHashMap<Int, Long>()

  fun get(printerId: Int): String? = placeholders[printerId]

  /** Rebuilds the printer's placeholder from [bytes] in the background, at most once a minute. */
  fun offer(printerId: Int, bytes: ByteArray) {
    val now = System.currentTimeMillis()
    val claimed =
        builtAt.compute(printerId) { _, last -> if (last == null || now - last >= REBUILD_AFTER_MS) now else last }
    if (claimed != now) return
    scope.launch { toPlaceholder(bytes)?.let { placeholders[printerId] = it } }
  }
}

/** A [PLACEHOLDER_WIDTH]-px-wide JPEG data URI of [bytes], or null if it isn't a readable image. */
internal fun toPlaceholder(bytes: ByteArray): String? =
    runCatching {
          val source =
              ImageIO.createImageInputStream(ByteArrayInputStream(bytes)).use { input ->
                val reader = ImageIO.getImageReaders(input).asSequence().firstOrNull() ?: return null
                try {
                  reader.input = input
                  val step = maxOf(1, reader.getWidth(0) / (PLACEHOLDER_WIDTH * DECODE_OVERSAMPLE))
                  reader.read(0, reader.defaultReadParam.apply { setSourceSubsampling(step, step, 0, 0) })
                } finally {
                  reader.dispose()
                }
              }
          val height = maxOf(1, source.height * PLACEHOLDER_WIDTH / source.width)
          val tiny = BufferedImage(PLACEHOLDER_WIDTH, height, BufferedImage.TYPE_INT_RGB)
          val graphics = tiny.createGraphics()
          try {
            graphics.setRenderingHint(
                RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            graphics.drawImage(source, 0, 0, PLACEHOLDER_WIDTH, height, null)
          } finally {
            graphics.dispose()
          }
          val out = ByteArrayOutputStream()
          if (!ImageIO.write(tiny, "jpeg", out)) return null
          DATA_URI_PREFIX + Base64.getEncoder().encodeToString(out.toByteArray())
        }
        .getOrNull()
