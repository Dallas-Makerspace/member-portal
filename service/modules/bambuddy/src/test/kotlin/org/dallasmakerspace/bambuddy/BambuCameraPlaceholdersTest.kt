package org.dallasmakerspace.bambuddy

import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Base64
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

class BambuCameraPlaceholdersTest {

  private fun jpeg(width: Int, height: Int): ByteArray =
      ByteArrayOutputStream().also { ImageIO.write(BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "jpeg", it) }
          .toByteArray()

  @Test
  fun `a snapshot becomes a 24px-wide JPEG data URI with the same aspect`() {
    val uri = assertNotNull(toPlaceholder(jpeg(1920, 1080)))

    val tiny = ImageIO.read(ByteArrayInputStream(Base64.getDecoder().decode(uri.substringAfter(","))))
    assertEquals("data:image/jpeg;base64,", uri.substringBefore(",") + ",")
    assertEquals(24, tiny.width)
    assertEquals(13, tiny.height)
  }

  @Test
  fun `bytes that are not an image give no placeholder`() {
    assertNull(toPlaceholder("not an image".toByteArray()))
  }

  @Test
  fun `offer stores the placeholder and ignores another offer within a minute`() {
    val placeholders = BambuCameraPlaceholders(CoroutineScope(Dispatchers.Unconfined))

    placeholders.offer(7, jpeg(160, 90))
    val first = assertNotNull(placeholders.get(7))
    placeholders.offer(7, jpeg(90, 160))

    assertEquals(first, placeholders.get(7))
    assertNull(placeholders.get(8))
  }
}
