package com.patchscratch.novelnotifier

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.group
import androidx.compose.ui.unit.dp

/**
 * The "No cover available" shiba — the app's placeholder wherever a series
 * has no cover. It was an Android vector drawable; it is this ImageVector on
 * both platforms now (Batch 7f), since Compose's own XML parser built the
 * same object on Android and both paint it with the same VectorPainter.
 *
 * The drawing lives in shared/art/ic_shiba_no_cover.xml, beside the
 * script that writes the lines below: edit the drawing there and run
 * `python3 -I shared/art/vector_to_imagevector.py shared/art/ic_shiba_no_cover.xml`
 * to regenerate them. Generated code — names g1, g11… come from the script.
 */
object NoCoverArt {
    val image: ImageVector by lazy {
        ImageVector.Builder(
            name = "ic_shiba_no_cover",
            defaultWidth = 120.dp,
            defaultHeight = 160.dp,
            viewportWidth = 120.0f,
            viewportHeight = 160.0f
        ).apply {
            addPath(
                pathData = addPathNodes("M0,0h120v160h-120z"),
                fill = SolidColor(Color(0xFFF6E3C5))
            )
            group(
                name = "g1",
                pivotX = 60f,
                pivotY = 92f,
                scaleX = 1.15f,
                scaleY = 1.15f,
                translationX = 4f,
                translationY = 20f
            ) {
                addPath(
                    pathData = addPathNodes("M68,86 C77,85 82,78 78,72 C76,75 72,78 67,80 Z"),
                    fill = SolidColor(Color(0xFFE8A25E))
                )
                addPath(
                    pathData = addPathNodes("M41,73 C36,83 38,92 54,92 C70,92 72,83 67,73 C62,77.5 46,77.5 41,73 Z"),
                    fill = SolidColor(Color(0xFFEFAF6B))
                )
                addPath(
                    pathData = addPathNodes("M47,77 C50,83 58,83 61,77 C57,75 51,75 47,77 Z"),
                    fill = SolidColor(Color(0xFFFBEFD9))
                )
                addPath(
                    pathData = addPathNodes("M34,38 C31,29 33,19 38,13 C43,17 48,23 50,29 C45,34 39,37 34,38 Z"),
                    fill = SolidColor(Color(0xFFEFAF6B))
                )
                addPath(
                    pathData = addPathNodes("M74,38 C77,29 75,19 70,13 C65,17 60,23 58,29 C63,34 69,37 74,38 Z"),
                    fill = SolidColor(Color(0xFFEFAF6B))
                )
                addPath(
                    pathData = addPathNodes("M38,32 C37,27 38,21 41,17 C44,20 47,24 48,27 C45,29 41,31 38,32 Z"),
                    fill = SolidColor(Color(0xFF8A5A33))
                )
                addPath(
                    pathData = addPathNodes("M70,32 C71,27 70,21 67,17 C64,20 61,24 60,27 C63,29 67,31 70,32 Z"),
                    fill = SolidColor(Color(0xFF8A5A33))
                )
                group(
                    name = "g11",
                    rotate = -6f,
                    pivotX = 54f,
                    pivotY = 52f
                ) {
                    addPath(
                        pathData = addPathNodes("M54,31 C67,31 75,40 75,51 C75,64 66,73 54,73 C42,73 33,64 33,51 C33,40 41,31 54,31 Z"),
                        fill = SolidColor(Color(0xFFEFAF6B))
                    )
                    addPath(
                        pathData = addPathNodes("M39,58 C44,72 64,72 69,58 C64,53 44,53 39,58 Z"),
                        fill = SolidColor(Color(0xFFFBEFD9))
                    )
                    addPath(
                        pathData = addPathNodes("M41.5,40 a2.5,2.5 0 1 0 5,0 a2.5,2.5 0 1 0 -5,0 Z"),
                        fill = SolidColor(Color(0xFFFBEFD9))
                    )
                    addPath(
                        pathData = addPathNodes("M61.5,40 a2.5,2.5 0 1 0 5,0 a2.5,2.5 0 1 0 -5,0 Z"),
                        fill = SolidColor(Color(0xFFFBEFD9))
                    )
                    addPath(
                        pathData = addPathNodes("M40,50 a4.2,4.6 0 1 0 8.4,0 a4.2,4.6 0 1 0 -8.4,0 Z"),
                        fill = SolidColor(Color(0xFF5C3A1E))
                    )
                    addPath(
                        pathData = addPathNodes("M59.6,50 a4.2,4.6 0 1 0 8.4,0 a4.2,4.6 0 1 0 -8.4,0 Z"),
                        fill = SolidColor(Color(0xFF5C3A1E))
                    )
                    addPath(
                        pathData = addPathNodes("M43,48 a1.4,1.5 0 1 0 2.8,0 a1.4,1.5 0 1 0 -2.8,0 Z"),
                        fill = SolidColor(Color(0xFFFFFFFF))
                    )
                    addPath(
                        pathData = addPathNodes("M62.6,48 a1.4,1.5 0 1 0 2.8,0 a1.4,1.5 0 1 0 -2.8,0 Z"),
                        fill = SolidColor(Color(0xFFFFFFFF))
                    )
                    addPath(
                        pathData = addPathNodes("M35,59 a4,2.6 0 1 0 8,0 a4,2.6 0 1 0 -8,0 Z"),
                        fill = SolidColor(Color(0xFFF2A29B)),
                        fillAlpha = 0.55f
                    )
                    addPath(
                        pathData = addPathNodes("M65,59 a4,2.6 0 1 0 8,0 a4,2.6 0 1 0 -8,0 Z"),
                        fill = SolidColor(Color(0xFFF2A29B)),
                        fillAlpha = 0.55f
                    )
                    addPath(
                        pathData = addPathNodes("M51.5,56.5 C51.5,54.8 56.5,54.8 56.5,56.5 C56.5,58.3 54,59.5 54,59.5 C54,59.5 51.5,58.3 51.5,56.5 Z"),
                        fill = SolidColor(Color(0xFF5C3A1E))
                    )
                    addPath(
                        pathData = addPathNodes("M51,63 C53,62 55,64 57,63"),
                        stroke = SolidColor(Color(0xFF5C3A1E)),
                        strokeLineWidth = 2f,
                        strokeLineCap = StrokeCap.Round
                    )
                }
                addPath(
                    pathData = addPathNodes("M36,84 C43,81 53,81 54,83.5 C55,81 65,81 72,84 L72,90.5 C65,87.5 55,87.5 54,89.5 C53,87.5 43,87.5 36,90.5 Z"),
                    fill = SolidColor(Color(0xFFD96C4F))
                )
                addPath(
                    pathData = addPathNodes("M37.5,84.6 C43,82.4 52,82.4 53.4,84.4 L53.4,88.4 C52,86.6 43,86.6 37.5,88.6 Z"),
                    fill = SolidColor(Color(0xFFFFF8EF))
                )
                addPath(
                    pathData = addPathNodes("M70.5,84.6 C65,82.4 56,82.4 54.6,84.4 L54.6,88.4 C56,86.6 65,86.6 70.5,88.6 Z"),
                    fill = SolidColor(Color(0xFFFFF8EF))
                )
                addPath(
                    pathData = addPathNodes("M40,84.6 C44.5,83.2 50,83.2 52.5,84.8"),
                    stroke = SolidColor(Color(0xFFD9C8B4)),
                    strokeLineWidth = 1f
                )
                addPath(
                    pathData = addPathNodes("M55.5,84.8 C58,83.2 63.5,83.2 68,84.6"),
                    stroke = SolidColor(Color(0xFFD9C8B4)),
                    strokeLineWidth = 1f
                )
                addPath(
                    pathData = addPathNodes("M40,82 a3.5,3.2 0 1 0 7,0 a3.5,3.2 0 1 0 -7,0 Z"),
                    fill = SolidColor(Color(0xFFEFAF6B))
                )
                addPath(
                    pathData = addPathNodes("M61,82 a3.5,3.2 0 1 0 7,0 a3.5,3.2 0 1 0 -7,0 Z"),
                    fill = SolidColor(Color(0xFFEFAF6B))
                )
            }
            addPath(
                pathData = addPathNodes("M88,34 C88,24 102,24 102,34 C102,41 94,42 94,48"),
                stroke = SolidColor(Color(0xFFB34F37)),
                strokeLineWidth = 4.5f,
                strokeLineCap = StrokeCap.Round
            )
            addPath(
                pathData = addPathNodes("M91.8,55.5 a2.6,2.6 0 1 0 5.2,0 a2.6,2.6 0 1 0 -5.2,0 Z"),
                fill = SolidColor(Color(0xFFB34F37))
            )
        }.build()
    }
}
