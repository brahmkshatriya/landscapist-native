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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Codec
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorSpace
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Data
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.SamplingMode

/**
 * Creates a native desktop decoder that decodes and downsamples static images with Skia on a
 * background worker thread so composition and draw passes never stall on image decoding.
 */
public actual fun createPlatformDecoder(): ImageDecoder = DesktopNativeImageDecoder()

internal class DesktopNativeImageDecoder : ImageDecoder {
  override suspend fun decode(
    data: ByteArray,
    mimeType: String?,
    targetWidth: Int?,
    targetHeight: Int?,
    config: LandscapistConfig,
  ): DecodeResult = withContext(Dispatchers.Default) {
    if (data.isEmpty()) {
      return@withContext DecodeResult.Error(IllegalArgumentException("Image data is empty"))
    }
    val isSvg = mimeType?.contains("svg", ignoreCase = true) == true
    if (!isSvg) {
      val decoded = decodeWithSkia(data, targetWidth, targetHeight, config.maxBitmapSize)
      if (decoded != null) return@withContext decoded
    }
    val size = readImageDimensions(data)
    DecodeResult.Success(
      bitmap = RawImageData(data, mimeType),
      width = size?.width ?: targetWidth ?: 0,
      height = size?.height ?: targetHeight ?: 0,
    )
  }

  private fun decodeWithSkia(
    data: ByteArray,
    targetWidth: Int?,
    targetHeight: Int?,
    maxSize: Int,
  ): DecodeResult.Success? = runCatching {
    val encoded = Data.makeFromBytes(data)
    try {
      val codec = Codec.makeFromData(encoded)
      try {
        decodeStaticCodec(codec, targetWidth, targetHeight, maxSize)
      } finally {
        codec.close()
      }
    } finally {
      encoded.close()
    }
  }.getOrNull()

  private fun decodeStaticCodec(
    codec: Codec,
    targetWidth: Int?,
    targetHeight: Int?,
    maxSize: Int,
  ): DecodeResult.Success? {
    val originalWidth = codec.width
    val originalHeight = codec.height
    if (originalWidth <= 0 || originalHeight <= 0 || codec.frameCount > 1) return null
    val targetSize = fitInside(
      originalWidth = originalWidth,
      originalHeight = originalHeight,
      targetWidth = targetWidth,
      targetHeight = targetHeight,
      maxSize = maxSize,
    )
    val decoded =
      readScaled(codec, originalWidth, originalHeight, targetSize.width, targetSize.height)
    val exact = if (decoded.width == targetSize.width && decoded.height == targetSize.height) {
      decoded
    } else {
      try {
        resample(decoded, targetSize.width, targetSize.height)
      } finally {
        decoded.close()
      }
    }
    exact.setImmutable()
    return DecodeResult.Success(
      bitmap = exact,
      width = exact.width,
      height = exact.height,
    )
  }

  private fun readScaled(
    codec: Codec,
    originalWidth: Int,
    originalHeight: Int,
    finalWidth: Int,
    finalHeight: Int,
  ): Bitmap {
    if (codec.encodedImageFormat == EncodedImageFormat.JPEG) {
      val eighths = eighthsCovering(originalWidth, originalHeight, finalWidth, finalHeight)
      if (eighths < 8) {
        val sampled =
          allocateBitmap(scaledUp(originalWidth, eighths), scaledUp(originalHeight, eighths))
        if (runCatching { codec.readPixels(sampled) }.isSuccess) return sampled
        sampled.close()
      }
    }
    val full = allocateBitmap(originalWidth, originalHeight)
    try {
      codec.readPixels(full)
      return full
    } catch (throwable: Throwable) {
      full.close()
      throw throwable
    }
  }

  private fun resample(source: Bitmap, width: Int, height: Int): Bitmap {
    // Skia's cubic resampler (Mitchell) uses a fixed 4x4 kernel without mipmaps, which severely
    // aliases high-frequency images when shrinking by more than 2x. Scale directly via
    // Pixmap.scalePixels using Skia's linear mipmap pyramid for >2x shrinks, avoiding any
    // intermediate Bitmap, Image, Canvas, or SurfaceProps allocation.
    val samplingMode =
      if (source.width > width * 2 || source.height > height * 2) {
        MipmapLinearSampling
      } else {
        SamplingMode.MITCHELL
      }
    val target = allocateBitmap(width, height)
    try {
      scalePixels(source, target, samplingMode)
    } catch (throwable: Throwable) {
      target.close()
      throw throwable
    }
    return target
  }

  private fun scalePixels(source: Bitmap, target: Bitmap, samplingMode: SamplingMode) {
    val srcPixmap = requireNotNull(source.peekPixels()) { "Source bitmap has no readable pixels" }
    try {
      val dstPixmap = requireNotNull(target.peekPixels()) { "Target bitmap has no writable pixels" }
      try {
        check(srcPixmap.scalePixels(dstPixmap, samplingMode)) {
          "Failed to scale bitmap to ${target.width}x${target.height}"
        }
      } finally {
        dstPixmap.close()
      }
    } finally {
      srcPixmap.close()
    }
  }
}

private val MipmapLinearSampling: SamplingMode = FilterMipmap(FilterMode.LINEAR, MipmapMode.LINEAR)

private fun allocateBitmap(width: Int, height: Int): Bitmap = Bitmap().apply {
  allocPixels(ImageInfo(width, height, ColorType.N32, ColorAlphaType.PREMUL, ColorSpace.sRGB))
}

private fun eighthsCovering(
  originalWidth: Int,
  originalHeight: Int,
  finalWidth: Int,
  finalHeight: Int,
): Int {
  if (finalWidth <= 0 || finalHeight <= 0) return 8
  for (eighths in 1..7) {
    if (scaledUp(originalWidth, eighths) >= finalWidth &&
      scaledUp(originalHeight, eighths) >= finalHeight
    ) {
      return eighths
    }
  }
  return 8
}

private fun scaledUp(dimension: Int, eighths: Int): Int = (dimension * eighths + 7) / 8

private fun fitInside(
  originalWidth: Int,
  originalHeight: Int,
  targetWidth: Int?,
  targetHeight: Int?,
  maxSize: Int,
): ImageSize {
  val maxW = minOf(targetWidth ?: originalWidth, maxSize)
  val maxH = minOf(targetHeight ?: originalHeight, maxSize)
  if (originalWidth <= maxW && originalHeight <= maxH) {
    return ImageSize(originalWidth, originalHeight)
  }
  val ratio = minOf(maxW.toFloat() / originalWidth, maxH.toFloat() / originalHeight)
  return ImageSize(
    width = (originalWidth * ratio).toInt().coerceAtLeast(1),
    height = (originalHeight * ratio).toInt().coerceAtLeast(1),
  )
}
