package com.exitmap.app.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TileGridPlannerTest {

    @Test
    fun plansThreeByFiveGridAroundTheCentreTile() {
        val plan = TileGridPlanner.plan(51.5074, -0.1278, 10, 1080, 2400)
        assertEquals(15, plan.tiles.size)
        assertEquals((510..512).toSet(), plan.tiles.map { it.x }.toSet())
        assertEquals((338..342).toSet(), plan.tiles.map { it.y }.toSet())
    }

    @Test
    fun exitCoordinateLandsExactlyOnTheFocalPoint() {
        val plan = TileGridPlanner.plan(51.5074, -0.1278, 10, 1080, 2400)
        val centre = plan.tiles.single { it.x == 511 && it.y == 340 }
        val px = centre.left + plan.position.pixelX * plan.scale
        val py = centre.top + plan.position.pixelY * plan.scale
        assertEquals(540.0, px, 1e-6)
        assertEquals(1200.0, py, 1e-6)
    }

    @Test
    fun gridAlwaysCoversTheWholeCanvas() {
        val canvases = listOf(1080 to 2400, 1344 to 2992, 1008 to 2244, 720 to 1600, 1440 to 3120)
        val points = listOf(0.0 to 0.0, 51.5074 to -0.1278, 1.3521 to 103.8198, -20.1609 to 57.5012, 40.0 to 179.9)
        for ((w, h) in canvases) for ((lat, lon) in points) for (zoom in 4..11) {
            val plan = TileGridPlanner.plan(lat, lon, zoom, w, h)
            val minLeft = plan.tiles.minOf { it.left }
            val maxRight = plan.tiles.maxOf { it.left + it.size }
            val minTop = plan.tiles.minOf { it.top }
            val maxBottom = plan.tiles.maxOf { it.top + it.size }
            assertTrue("left gap ${w}x$h $lat,$lon z$zoom", minLeft <= 1e-6)
            assertTrue("right gap ${w}x$h $lat,$lon z$zoom", maxRight >= w - 1e-6)
            assertTrue("top gap ${w}x$h $lat,$lon z$zoom", minTop <= 1e-6)
            assertTrue("bottom gap ${w}x$h $lat,$lon z$zoom", maxBottom >= h - 1e-6)
        }
    }

    @Test
    fun scaleForTypicalPixel_isDrivenByHeight() {
        val plan = TileGridPlanner.plan(0.0, 0.0, 6, 1080, 2400)
        assertEquals(2400.0 / 1024.0, plan.scale, 1e-9)
    }

    @Test
    fun tilesAcrossTheAntimeridianWrap() {
        val plan = TileGridPlanner.plan(-17.7, 179.9, 4, 1080, 2400)
        val xs = plan.tiles.map { it.x }.toSet()
        assertEquals(setOf(14, 15, 0), xs)
    }

    @Test
    fun rowsOutsideTheWorldAreSkipped() {
        val plan = TileGridPlanner.plan(84.0, 0.0, 4, 1080, 2400)
        assertTrue(plan.tiles.all { it.y >= 0 })
        assertTrue(plan.tiles.size < 15)
    }

    @Test
    fun tileUrlFollowsCartoTemplate() {
        assertEquals(
            "https://a.basemaps.cartocdn.com/dark_all/10/511/340.png",
            TileSource.urlFor(10, 511, 340, retina = false),
        )
        assertEquals(
            "https://a.basemaps.cartocdn.com/dark_all/6/42/35@2x.png",
            TileSource.urlFor(6, 42, 35, retina = true),
        )
    }
}
