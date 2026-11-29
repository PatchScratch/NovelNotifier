/*
 * Module: r2-shared-kotlin
 * Developers: Quentin Gliosca
 *
 * Copyright (c) 2020. Readium Foundation. All rights reserved.
 * Use of this source code is governed by a BSD-style license which is detailed in the
 * LICENSE file present in the project repository where this source code is maintained.
 */

package org.readium.r2.shared.publication.services

import java.awt.Dimension
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.readium.r2.shared.publication.*
import org.readium.r2.shared.util.AbsoluteUrl
import org.readium.r2.shared.util.file.FileResource
import org.readium.r2.shared.util.mediatype.MediaType
import org.readium.r2.shared.util.resource.SingleResourceContainer
import org.readium.r2.shared.util.toAbsoluteUrl

class CoverServiceTest {

    private val coverBytes: ByteArray
    private val coverBitmap: BufferedImage
    private val coverPath: AbsoluteUrl
    private val coverLink: Link
    private val publication: Publication

    init {
        val cover = CoverServiceTest::class.java.getResource("cover.jpg")
        assertNotNull(cover)
        coverBytes = cover.readBytes()
        coverBitmap = ImageIO.read(ByteArrayInputStream(coverBytes))
        coverPath = cover.toAbsoluteUrl()!!
        coverLink = Link(
            href = Href(coverPath),
            mediaType = MediaType.JPEG,
            width = 598,
            height = 800
        )

        publication = Publication(
            manifest = Manifest(
                metadata = Metadata(
                    localizedTitle = LocalizedString("title")
                ),
                resources = listOf(
                    Link(href = Href(coverPath), rels = setOf("cover"))
                )
            ),
            container = SingleResourceContainer(
                coverPath,
                FileResource(coverPath.toFile()!!)
            )
        )
    }

    @Test
    fun `helper for ServicesBuilder works fine`() {
        val factory = { _: Publication.Service.Context ->
            object : CoverService {
                override suspend fun cover(): BufferedImage? = null
            }
        }
        assertEquals(
            factory,
            Publication.ServicesBuilder().apply { coverServiceFactory = factory }.coverServiceFactory
        )
    }

    @Test
    fun `cover helper for Publication works fine`() {
        assertTrue(coverBitmap.sameAs(runBlocking { publication.cover() }))
    }

    @Test
    fun `coverFitting helper for Publication works fine`() {
        val scaled = runBlocking { publication.coverFitting(Dimension(300, 400)) }
        assertNotNull(scaled)
        assertEquals(400, scaled.height)
        assertEquals(299, scaled.width)
    }
}

/**
 * `BufferedImage` has no `sameAs`, so this compares the size and the pixels.
 */
private fun BufferedImage.sameAs(other: BufferedImage?): Boolean =
    other != null && width == other.width && height == other.height &&
        getRGB(0, 0, width, height, null, 0, width)
            .contentEquals(other.getRGB(0, 0, width, height, null, 0, width))
