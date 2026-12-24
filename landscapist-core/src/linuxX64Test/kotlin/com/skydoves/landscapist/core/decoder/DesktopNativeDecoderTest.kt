/*
 * Designed and developed by 2020-2023 skydoves (Jaewoong Eum)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.skydoves.landscapist.core.decoder

import com.skydoves.landscapist.core.LandscapistConfig
import kotlinx.coroutines.test.runTest
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorSpace
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class DesktopNativeDecoderTest {

  @Test
  fun decodesAndDownsamplesPngToImmutableSkiaBitmap() = runTest {
    val encoded = encodeSampleImage(width = 64, height = 64, format = EncodedImageFormat.PNG)
    val decoder = createPlatformDecoder()
    val result = decoder.decode(
      data = encoded,
      mimeType = "image/png",
      targetWidth = 16,
      targetHeight = 16,
      config = LandscapistConfig(),
    )
    val success = assertIs<DecodeResult.Success>(result)
    val bitmap = assertIs<Bitmap>(success.bitmap)
    assertEquals(16, success.width)
    assertEquals(16, success.height)
    assertEquals(16, bitmap.width)
    assertEquals(16, bitmap.height)
    assertTrue(bitmap.isImmutable)
  }

  @Test
  fun decodesAndDownsamplesJpegToImmutableSkiaBitmap() = runTest {
    val encoded = encodeSampleImage(width = 128, height = 64, format = EncodedImageFormat.JPEG)
    val decoder = createPlatformDecoder()
    val result = decoder.decode(
      data = encoded,
      mimeType = "image/jpeg",
      targetWidth = 32,
      targetHeight = 32,
      config = LandscapistConfig(),
    )
    val success = assertIs<DecodeResult.Success>(result)
    val bitmap = assertIs<Bitmap>(success.bitmap)
    assertEquals(32, success.width)
    assertEquals(16, success.height)
    assertEquals(32, bitmap.width)
    assertEquals(16, bitmap.height)
    assertTrue(bitmap.isImmutable)
  }

  private fun encodeSampleImage(
    width: Int,
    height: Int,
    format: EncodedImageFormat,
  ): ByteArray {
    val bitmap = Bitmap().apply {
      allocPixels(ImageInfo(width, height, ColorType.N32, ColorAlphaType.PREMUL, ColorSpace.sRGB))
      erase(0xFF336699.toInt())
      setImmutable()
    }
    val image = Image.makeFromBitmap(bitmap)
    return try {
      val data = requireNotNull(image.encodeToData(format, 90)) { "Failed to encode sample image" }
      try {
        data.bytes
      } finally {
        data.close()
      }
    } finally {
      image.close()
      bitmap.close()
    }
  }
}
