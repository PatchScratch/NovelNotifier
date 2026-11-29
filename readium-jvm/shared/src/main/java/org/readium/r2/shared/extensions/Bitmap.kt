/*
 * Module: r2-shared-kotlin
 * Developers: Quentin Gliosca
 *
 * Copyright (c) 2020. Readium Foundation. All rights reserved.
 * Use of this source code is governed by a BSD-style license which is detailed in the
 * LICENSE file present in the project repository where this source code is maintained.
 */

package org.readium.r2.shared.extensions

import java.awt.Dimension
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.readium.r2.shared.InternalReadiumApi

/**
 * Resizes a bitmap to fit [maxSize] with bilinear filtering.
 */
internal fun BufferedImage.scaleToFit(maxSize: Dimension): BufferedImage {
    if (width <= maxSize.width && height <= maxSize.height) {
        return this
    }

    val ratio = min(
        maxSize.width / width.toFloat(),
        maxSize.height / height.toFloat()
    )

    val newWidth = (ratio * width).toInt()
    val newHeight = (ratio * height).toInt()

    // An image with an alpha channel keeps it; the others are not given one, since ImageIO
    // has no JPEG writer for an image with alpha.
    val scaled = BufferedImage(
        newWidth,
        newHeight,
        if (colorModel.hasAlpha()) BufferedImage.TYPE_INT_ARGB else BufferedImage.TYPE_INT_RGB
    )
    val graphics = scaled.createGraphics()
    try {
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        graphics.drawImage(this, 0, 0, newWidth, newHeight, null)
    } finally {
        graphics.dispose()
    }
    return scaled
}

internal val BufferedImage.size get() = Dimension(width, height)

@InternalReadiumApi
public suspend fun BufferedImage.toPng(quality: Int = 100): ByteArray? = withContext(Dispatchers.Default) {
    val stream = ByteArrayOutputStream()
    // PNG is lossless, so [quality] is not used, as with Android's PNG encoder.
    val written = ImageIO.write(this@toPng, "png", stream)
    if (written) stream.toByteArray() else null
}
