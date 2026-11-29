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
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.Test

class BitmapTest {

    private val bitmap: BufferedImage

    init {
        val url = BitmapTest::class.java.getResource("image.jpg")
        assertNotNull(url)
        val bytes = url.readBytes()
        bitmap = ImageIO.read(ByteArrayInputStream(bytes))
    }

    @Test
    fun `scaleToFit returns the same Bitmap when its size is ok`() {
        assertTrue(bitmap.scaleToFit(bitmap.size) === bitmap)
    }

    @Test
    fun `scaled bitmap has correct size`() {
        val scaled = bitmap.scaleToFit(Dimension(300, 400))
        assertEquals(400, scaled.height)
        assertEquals(299, scaled.width)
    }
}
