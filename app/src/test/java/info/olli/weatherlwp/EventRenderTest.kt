package info.olli.weatherlwp

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import info.olli.weatherlwp.parallax.ParallaxCalculator
import info.olli.weatherlwp.rendering.events.*
import info.olli.weatherlwp.testutil.RenderArtifacts
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/**
 * Renders each event type to cropped PNG files for visual review.
 * Uses Robolectric native graphics for real Canvas rendering.
 * Produces both full-scene and auto-cropped+zoomed views.
 * 
 * Output (only with -Drender.artifacts=true):
 *         /workspace/event_renders/<EventName>.png (cropped)
 *         /workspace/event_renders/<EventName>_full.png (full scene)
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class EventRenderTest {

    private val width = 1080f
    private val height = 2400f
    private val cropSize = 400  // Output size for cropped view
    private val outputDir = File("/workspace/event_renders")

    // ~4x4 px: far below the smallest event (a single firefly glow is several hundred px).
    private val minEventPixels = 16

    /**
     * Find bounding box of non-background pixels in bitmap.
     */
    private fun findContentBounds(bitmap: Bitmap, bgColor: Int): Rect? {
        val w = bitmap.width
        val h = bitmap.height
        var minX = w; var minY = h; var maxX = 0; var maxY = 0
        val pixels = IntArray(w)
        
        for (y in 0 until h) {
            bitmap.getPixels(pixels, 0, w, 0, y, w, 1)
            for (x in 0 until w) {
                if (pixels[x] != bgColor && Color.alpha(pixels[x]) > 10) {
                    minX = min(minX, x)
                    minY = min(minY, y)
                    maxX = max(maxX, x)
                    maxY = max(maxY, y)
                }
            }
        }
        
        return if (maxX > minX && maxY > minY) Rect(minX, minY, maxX, maxY) else null
    }

    private fun countNonBackgroundPixels(bitmap: Bitmap, bgColor: Int): Int {
        val w = bitmap.width
        val row = IntArray(w)
        var count = 0
        for (y in 0 until bitmap.height) {
            bitmap.getPixels(row, 0, w, 0, y, w, 1)
            for (x in 0 until w) if (row[x] != bgColor && Color.alpha(row[x]) > 10) count++
        }
        return count
    }

    /**
     * Crop bitmap around content bounds with padding, then scale up to cropSize.
     */
    private fun cropAndScale(bitmap: Bitmap, bounds: Rect): Bitmap {
        // Add generous padding (80% of content size on each side, min 30px)
        val contentW = bounds.width()
        val contentH = bounds.height()
        val padX = max(contentW * 4 / 5, 30)
        val padY = max(contentH * 4 / 5, 30)
        
        val cropLeft = max(0, bounds.left - padX)
        val cropTop = max(0, bounds.top - padY)
        val cropRight = min(bitmap.width, bounds.right + padX)
        val cropBottom = min(bitmap.height, bounds.bottom + padY)
        val cropW = cropRight - cropLeft
        val cropH = cropBottom - cropTop
        
        // Make it square-ish by expanding the shorter dimension
        val squareSize = max(cropW, cropH)
        val finalLeft = max(0, cropLeft - (squareSize - cropW) / 2)
        val finalTop = max(0, cropTop - (squareSize - cropH) / 2)
        val finalW = min(squareSize, bitmap.width - finalLeft)
        val finalH = min(squareSize, bitmap.height - finalTop)
        
        // Crop
        val cropped = Bitmap.createBitmap(bitmap, finalLeft, finalTop, finalW, finalH)
        
        // Always scale up to cropSize for visibility
        return Bitmap.createScaledBitmap(cropped, cropSize, cropSize, true)
    }

    /**
     * Render a single event at a given progress, return the bitmap and bg color used.
     * Ground is drawn ONLY on the full version, not here, so content detection works.
     */
    private fun renderToBitmap(event: RandomEvent, progress: Float, bgColor: Int, withGround: Boolean = false): Bitmap {
        val absoluteTimeMs = event.spawnTimeMs + (event.durationMs * progress).toLong()
        return renderAtAbsoluteTime(event, absoluteTimeMs, bgColor, withGround)
    }

    private fun renderAtAbsoluteTime(
        event: RandomEvent,
        absoluteTimeMs: Long,
        bgColor: Int,
        withGround: Boolean = false
    ): Bitmap {
        val bitmap = Bitmap.createBitmap(width.toInt(), height.toInt(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(bgColor)
        
        // Draw ground for GROUND layer events (only in full renders)
        if (withGround && event.layer == EventLayer.GROUND) {
            val groundPaint = Paint().apply {
                color = Color.rgb(100, 160, 80)
                style = Paint.Style.FILL
            }
            canvas.drawRect(0f, height * 0.78f, width, height, groundPaint)
        }
        
        val paint = Paint().apply { isAntiAlias = true; style = Paint.Style.FILL }
        val strokePaint = Paint().apply { isAntiAlias = true; style = Paint.Style.STROKE; strokeWidth = 2f }
        val parallax = ParallaxCalculator()
        parallax.setCanvasSize(width, height)
        
        val hillProvider: EventTerrainProvider = { _, _ -> 0.80f }
        
        event.draw(canvas, paint, strokePaint, parallax, width, height,
            timeSeconds = absoluteTimeMs / 1000f,
            ambientColor = Color.rgb(255, 250, 240),
            extendedOffset = 0f,
            absoluteTimeMs = absoluteTimeMs,
            hillHeightProvider = hillProvider)
        
        return bitmap
    }

    /**
     * Render event at multiple progress points, pick the one with the most content,
     * then save both full and cropped versions.
     */
    private fun renderEvent(name: String, event: RandomEvent, bgColor: Int = Color.rgb(135, 190, 230)) {
        // Try several progress points to find the best one (most visible content)
        val progresses = listOf(0.2f, 0.35f, 0.5f, 0.65f, 0.8f)
        
        var bestBitmap: Bitmap? = null
        var bestBounds: Rect? = null
        var bestArea = 0
        var bestProgress = 0.5f
        
        for (progress in progresses) {
            val bitmap = renderToBitmap(event, progress, bgColor, withGround = false)
            val bounds = findContentBounds(bitmap, bgColor)
            if (bounds != null) {
                val area = bounds.width() * bounds.height()
                // Also check if content is actually on-screen (not clipped at edges)
                val onScreen = bounds.left > 5 && bounds.right < width.toInt() - 5
                val effectiveArea = if (onScreen) area else area / 2
                if (effectiveArea > bestArea) {
                    bestArea = effectiveArea
                    bestBitmap = bitmap
                    bestBounds = bounds
                    bestProgress = progress
                }
            }
        }
        
        if (bestBitmap == null || bestBounds == null) {
            println("WARNING: No content found for $name")
            // Save empty render anyway
            val bitmap = renderToBitmap(event, 0.5f, bgColor, withGround = true)
            RenderArtifacts.savePng(File(outputDir, "$name.png"), bitmap)
            fail("$name drew nothing at progress $progresses")
            return
        }

        val drawn = countNonBackgroundPixels(bestBitmap, bgColor)
        assertTrue("$name drew only $drawn px (min $minEventPixels)", drawn >= minEventPixels)
        
        // Save full scene (with ground)
        val fullBitmap = renderToBitmap(event, bestProgress, bgColor, withGround = true)
        RenderArtifacts.savePng(File(outputDir, "${name}_full.png"), fullBitmap)
        
        // Save cropped + zoomed version
        val cropped = cropAndScale(bestBitmap, bestBounds)
        RenderArtifacts.savePng(File(outputDir, "$name.png"), cropped)
        
        println("Rendered $name: content at [${bestBounds.left},${bestBounds.top}]-[${bestBounds.right},${bestBounds.bottom}] (${bestBounds.width()}x${bestBounds.height()}px)")
    }

    /**
     * Render 3 animation frames, all cropped to the same region for comparison.
     */
    private fun renderFrames(name: String, event: RandomEvent, bgColor: Int = Color.rgb(135, 190, 230)) {
        val progresses = listOf(0.2f, 0.5f, 0.8f)
        
        // First pass: find the union bounding box across all frames (without ground)
        var unionLeft = width.toInt(); var unionTop = height.toInt()
        var unionRight = 0; var unionBottom = 0
        val bitmaps = mutableListOf<Bitmap>()
        
        for (progress in progresses) {
            val bitmap = renderToBitmap(event, progress, bgColor, withGround = false)
            bitmaps.add(bitmap)
            val bounds = findContentBounds(bitmap, bgColor)
            if (bounds != null) {
                unionLeft = min(unionLeft, bounds.left)
                unionTop = min(unionTop, bounds.top)
                unionRight = max(unionRight, bounds.right)
                unionBottom = max(unionBottom, bounds.bottom)
            }
        }
        
        if (unionRight <= unionLeft) return
        
        val unionBounds = Rect(unionLeft, unionTop, unionRight, unionBottom)
        
        // Save each frame cropped to the union bounding box
        bitmaps.forEachIndexed { idx, bitmap ->
            val cropped = cropAndScale(bitmap, unionBounds)
            RenderArtifacts.savePng(File(outputDir, "${name}_f${idx + 1}.png"), cropped)
        }
    }

    /**
     * Fixed-size crop. The horizontal centre follows the animal so it does not drift out of
     * frame, but the vertical centre is shared across the sheet: centring vertically too would
     * cancel out exactly the hop and bob motion the sheet is meant to show.
     */
    private fun cropWindow(bitmap: Bitmap, centerX: Int, centerY: Int, side: Int): Bitmap {
        val clamped = side.coerceIn(16, min(bitmap.width, bitmap.height))
        val left = (centerX - clamped / 2).coerceIn(0, bitmap.width - clamped)
        val top = (centerY - clamped / 2).coerceIn(0, bitmap.height - clamped)
        val cropped = Bitmap.createBitmap(bitmap, left, top, clamped, clamped)
        return Bitmap.createScaledBitmap(cropped, cropSize, cropSize, true)
    }

    private fun buildSheet(tiles: List<Pair<String, Bitmap>>, cols: Int): Bitmap {
        val tileSize = cropSize
        val rows = (tiles.size + cols - 1) / cols
        val sheet = Bitmap.createBitmap(cols * tileSize, rows * tileSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(sheet)
        canvas.drawColor(Color.DKGRAY)
        val labelPaint = Paint().apply {
            color = Color.WHITE; textSize = 20f; isAntiAlias = true
            setShadowLayer(2f, 1f, 1f, Color.BLACK)
        }
        for ((idx, pair) in tiles.withIndex()) {
            val x = (idx % cols) * tileSize
            val y = (idx / cols) * tileSize
            canvas.drawBitmap(pair.second, x.toFloat(), y.toFloat(), null)
            canvas.drawText(pair.first, x + 6f, y + 24f, labelPaint)
        }
        return sheet
    }

    /**
     * Tile a short slice of the animation so limb phases can be compared side by side.
     * Frames are spaced in real time rather than by progress: a gait cycle lasts under a second
     * while an event lives for many seconds, so progress-based sampling only shows the animal
     * at different screen positions, never at different points of its stride.
     *
     * Events like the deer are only on screen for part of their lifetime, so the start point is
     * probed with single frames first instead of being fixed.
     */
    private fun renderGaitSheet(
        name: String,
        event: RandomEvent,
        frames: Int = 8,
        stepMs: Long = 100L,
        startCandidates: List<Float> = listOf(0.35f, 0.5f, 0.2f, 0.65f, 0.8f, 0.9f, 0.95f),
        bgColor: Int = Color.rgb(135, 190, 230)
    ) {
        val startProgress = startCandidates.firstOrNull { p ->
            val probe = renderAtAbsoluteTime(
                event, event.spawnTimeMs + (event.durationMs * p).toLong(), bgColor
            )
            val b = findContentBounds(probe, bgColor) ?: return@firstOrNull false
            // Centre on screen is enough. Requiring the whole silhouette inside the frame
            // dropped the duck: its path only clips the viewport, so every probe failed
            // and the sheet was silently skipped.
            val center = (b.left + b.right) / 2
            b.width() > 8 && center > 40 && center < width.toInt() - 40
        }
        if (startProgress == null) {
            println("WARNING: $name never fully on screen, no gait sheet")
            return
        }

        val startMs = event.spawnTimeMs + (event.durationMs * startProgress).toLong()
        val rendered = (0 until frames).map { i ->
            val bmp = renderAtAbsoluteTime(event, startMs + i * stepMs, bgColor, withGround = false)
            bmp to findContentBounds(bmp, bgColor)
        }

        var side = 0
        var unionTop = Int.MAX_VALUE
        var unionBottom = Int.MIN_VALUE
        for ((_, bounds) in rendered) {
            if (bounds != null) {
                side = max(side, max(bounds.width(), bounds.height()))
                unionTop = min(unionTop, bounds.top)
                unionBottom = max(unionBottom, bounds.bottom)
            }
        }
        if (side <= 0) {
            println("WARNING: No content found for gait sheet $name")
            return
        }
        // Head-room so limbs at their extremes never touch the tile edge.
        side = max((side * 9) / 5, unionBottom - unionTop + side / 3)
        val windowCenterY = (unionTop + unionBottom) / 2

        val tiles = rendered.mapIndexedNotNull { i, (bmp, bounds) ->
            bounds?.let {
                val cx = (it.left + it.right) / 2
                "+${i * stepMs}ms" to cropWindow(bmp, cx, windowCenterY, side)
            }
        }
        if (tiles.isEmpty()) return

        RenderArtifacts.savePng(File(outputDir, "gait/$name.png"), buildSheet(tiles, cols = min(4, tiles.size)))
        println("Gait sheet $name: ${tiles.size} frames, ${stepMs}ms apart, tile source ${side}px")
    }

    // ==================== Ground Events ====================

    @Test fun renderFox() {
        val event = FoxEvent(Random(42), spawnTimeMs = 1000000L)
        renderEvent("FoxEvent", event)
        renderFrames("FoxEvent", event)
    }

    @Test fun renderDeer() {
        // Deer moves very slowly and only peeks at screen edge during its 15s lifetime.
        // Try multiple seeds to find one where content is on screen.
        val seeds = listOf(7L, 42L, 100L, 200L, 300L)
        for (seed in seeds) {
            val event = DeerEvent(Random(seed), spawnTimeMs = 1000000L)
            val bitmap = renderToBitmap(event, 0.95f, Color.rgb(135, 190, 230), withGround = false)
            val bounds = findContentBounds(bitmap, Color.rgb(135, 190, 230))
            if (bounds != null && bounds.width() > 30) {
                renderEvent("DeerEvent", event)
                renderFrames("DeerEvent", event)
                return
            }
        }
        // Fallback: use seed 42 at 95% progress (deer at edge is the natural look)
        val event = DeerEvent(Random(42), spawnTimeMs = 1000000L)
        renderEvent("DeerEvent", event)
    }

    @Test fun renderRabbit() {
        val event = RabbitEvent(Random(42), spawnTimeMs = 1000000L)
        renderEvent("RabbitEvent", event)
        renderFrames("RabbitEvent", event)
    }

    @Test fun renderSquirrel() {
        val event = SquirrelEvent(Random(42), spawnTimeMs = 1000000L)
        renderEvent("SquirrelEvent", event)
        renderFrames("SquirrelEvent", event)
    }

    /**
     * Gait sheets for the walking animals. These are the renders to look at when judging
     * leg motion, body attachment and silhouette, which the progress-based frames cannot show.
     */
    @Test fun renderGroundAnimalGaits() {
        renderGaitSheet("FoxEvent", FoxEvent(Random(42), spawnTimeMs = 1000000L))
        renderGaitSheet("DeerEvent", DeerEvent(Random(42), spawnTimeMs = 1000000L))
        // Rabbit hop and squirrel run cycles are ~1s, so sample a full period.
        renderGaitSheet("RabbitEvent", RabbitEvent(Random(42), spawnTimeMs = 1000000L), stepMs = 130L)
        renderGaitSheet("SquirrelEvent", SquirrelEvent(Random(42), spawnTimeMs = 1000000L), stepMs = 130L)
        renderGaitSheet("DuckEvent", DuckEvent(Random(42), spawnTimeMs = 1000000L), stepMs = 130L)
        renderGaitSheet("FrogEvent", FrogEvent(Random(42), spawnTimeMs = 1000000L), stepMs = 130L)
        renderGaitSheet("FishJumpEvent", FishJumpEvent(Random(42), spawnTimeMs = 1000000L), stepMs = 80L)
    }

    /** Wing-beat sheets: the flying events animate far faster than the walkers. */
    @Test fun renderFlyingAnimalGaits() {
        // Owl and eagle glide between flap bursts roughly every 2s, so the window must span one.
        renderGaitSheet("OwlEvent", OwlEvent(Random(42), spawnTimeMs = 1000000L), stepMs = 300L)
        renderGaitSheet("EagleEvent", EagleEvent(Random(42), spawnTimeMs = 1000000L), stepMs = 300L)
        renderGaitSheet("BatEvent", BatEvent(Random(42), spawnTimeMs = 1000000L), stepMs = 60L)
        renderGaitSheet("ButterflyEvent", ButterflyEvent(Random(42), spawnTimeMs = 1000000L), stepMs = 50L)
        renderGaitSheet("DragonflyEvent", DragonflyEvent(Random(42), spawnTimeMs = 1000000L), stepMs = 50L)
        renderGaitSheet("BirdFlockEvent", BirdFlockEvent(Random(42), spawnTimeMs = 1000000L), stepMs = 60L)
    }

    // ==================== Sky Events ====================

    @Test fun renderEagle() {
        val event = EagleEvent(Random(42), spawnTimeMs = 1000000L)
        renderEvent("EagleEvent", event)
        renderFrames("EagleEvent", event)
    }

    @Test fun renderBirdFlock() {
        val event = BirdFlockEvent(Random(42), spawnTimeMs = 1000000L)
        renderEvent("BirdFlockEvent", event)
        renderFrames("BirdFlockEvent", event)
    }

    @Test fun renderButterfly() {
        val event = ButterflyEvent(Random(42), spawnTimeMs = 1000000L)
        renderEvent("ButterflyEvent", event)
        renderFrames("ButterflyEvent", event)
    }

    @Test fun renderDragonfly() {
        val event = DragonflyEvent(Random(42), spawnTimeMs = 1000000L)
        renderEvent("DragonflyEvent", event)
        renderFrames("DragonflyEvent", event)
    }

    @Test fun renderAirplane() {
        val event = AirplaneEvent(Random(42), spawnTimeMs = 1000000L)
        renderEvent("AirplaneEvent", event)
        renderFrames("AirplaneEvent", event)
    }

    @Test fun renderHotAirBalloon() {
        val event = HotAirBalloonEvent(Random(42), spawnTimeMs = 1000000L)
        renderEvent("HotAirBalloonEvent", event)
        renderFrames("HotAirBalloonEvent", event)
    }

    // ==================== Night Events ====================

    @Test fun renderBat() {
        val bg = Color.rgb(25, 25, 50)
        val event = BatEvent(Random(42), spawnTimeMs = 1000000L)
        renderEvent("BatEvent", event, bgColor = bg)
        renderFrames("BatEvent", event, bgColor = bg)
    }

    @Test fun renderOwl() {
        val bg = Color.rgb(25, 25, 50)
        val event = OwlEvent(Random(42), spawnTimeMs = 1000000L)
        renderEvent("OwlEvent", event, bgColor = bg)
        renderFrames("OwlEvent", event, bgColor = bg)
    }

    @Test fun renderFirefly() {
        val bg = Color.rgb(15, 20, 40)
        val event = FireflyEvent(Random(42), spawnTimeMs = 1000000L)
        renderEvent("FireflyEvent", event, bgColor = bg)
    }

    // ==================== Far Sky Events ====================

    @Test fun renderShootingStar() {
        val bg = Color.rgb(15, 15, 35)
        val event = ShootingStarEvent(Random(42), spawnTimeMs = 1000000L)
        renderEvent("ShootingStarEvent", event, bgColor = bg)
        renderFrames("ShootingStarEvent", event, bgColor = bg)
    }

    @Test fun renderSnowflake() {
        val bg = Color.rgb(180, 200, 220)
        val event = SnowflakeEvent(Random(42), spawnTimeMs = 1000000L)
        renderEvent("SnowflakeEvent", event, bgColor = bg)
    }

    @Test fun renderAlien() {
        val bg = Color.rgb(15, 15, 35)
        val event = AlienEvent(Random(42), spawnTimeMs = 1000000L)
        renderEvent("AlienEvent", event, bgColor = bg)
        renderFrames("AlienEvent", event, bgColor = bg)
    }

    @Test fun renderPerseids() {
        val bg = Color.rgb(15, 15, 35)
        val event = MeteorShowerEvent(Random(42), spawnTimeMs = 1000000L)
        renderEvent("MeteorShowerEvent", event, bgColor = bg)
        renderFrames("MeteorShowerEvent", event, bgColor = bg)
    }

    @Test fun renderStarFall() {
        val bg = Color.rgb(15, 15, 35)
        val event = StarFallEvent(Random(42), spawnTimeMs = 1000000L)
        renderEvent("StarFallEvent", event, bgColor = bg)
        renderFrames("StarFallEvent", event, bgColor = bg)
    }

    @Test fun blendWithAmbientPreservesAlpha() {
        val semi = Color.argb(120, 200, 180, 160)
        val blended = info.olli.weatherlwp.rendering.RenderConstants.blendWithAmbient(
            semi, info.olli.weatherlwp.rendering.RenderConstants.AMBIENT_NIGHT, 0.3f
        )
        org.junit.Assert.assertEquals(120, Color.alpha(blended))
    }

    @Test fun deerIsSignificantlyDarkerAtNightThanDay() {
        val dayDeer = DeerEvent(Random(42), spawnTimeMs = 1000000L)
        val nightDeer = DeerEvent(Random(42), spawnTimeMs = 1000000L)
        val parallax = ParallaxCalculator()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        val absTime = dayDeer.spawnTimeMs + (dayDeer.durationMs * 0.5f).toLong()
        val terrainProvider: EventTerrainProvider = { _, _ -> 0.72f }

        fun meanLuminance(event: DeerEvent, ambient: Int, night: Float): Double {
            val bmp = Bitmap.createBitmap(width.toInt(), height.toInt(), Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.drawColor(Color.TRANSPARENT)
            event.setSceneContext(dullness = 0f, night = night, windDirX = 0f, windStrength = 0f, windGust = 0f)
            event.draw(canvas, paint, strokePaint, parallax, width, height, 10f, ambient, 0f, absTime, terrainProvider)
            var sum = 0.0
            var maxLum = 0.0
            var count = 0
            val row = IntArray(bmp.width)
            for (y in 0 until bmp.height) {
                bmp.getPixels(row, 0, bmp.width, 0, y, bmp.width, 1)
                for (px in row) {
                    if (Color.alpha(px) > 40) {
                        val lum = 0.3 * Color.red(px) + 0.59 * Color.green(px) + 0.11 * Color.blue(px)
                        sum += lum
                        if (lum > maxLum) maxLum = lum
                        count++
                    }
                }
            }
            bmp.recycle()
            assertTrue("Deer must draw visible pixels", count > 20)
            if (night > 0.9f) {
                assertTrue("No part of deer should glow like daylight at night (maxLum=$maxLum)", maxLum < 160.0)
            }
            return sum / count
        }

        val dayLum = meanLuminance(dayDeer, info.olli.weatherlwp.rendering.RenderConstants.AMBIENT_DAY, 0f)
        val nightLum = meanLuminance(nightDeer, info.olli.weatherlwp.rendering.RenderConstants.AMBIENT_NIGHT, 1f)
        assertTrue(
            "Night deer ($nightLum) should be darker than day deer ($dayLum)",
            nightLum < dayLum * 0.78
        )
        assertTrue(
            "Night deer ($nightLum) should remain clearly visible rather than crushed to black ($dayLum)",
            nightLum > dayLum * 0.40 && nightLum > 45.0
        )
    }

    @Test fun animalLightStaysBrighterThanDimmedSurroundingsAtNight() {
        val base = Color.rgb(140, 100, 70)
        val ambient = info.olli.weatherlwp.rendering.RenderConstants.AMBIENT_NIGHT
        val haze = info.olli.weatherlwp.rendering.RenderConstants.bandHaze(0.5f, 0.15f)
        val animal = info.olli.weatherlwp.rendering.RenderConstants.animalLight(base, ambient, haze, 0f, 1f)
        val surrounding = info.olli.weatherlwp.util.ColorMath.darkenColor(
            info.olli.weatherlwp.rendering.RenderConstants.sceneLight(base, ambient, haze, 0f, 1f),
            0.45f
        )
        val animalLum = 0.3 * Color.red(animal) + 0.59 * Color.green(animal) + 0.11 * Color.blue(animal)
        val surroundingLum = 0.3 * Color.red(surrounding) + 0.59 * Color.green(surrounding) + 0.11 * Color.blue(surrounding)
        assertTrue(
            "Animal night luminance ($animalLum) should stand out slightly above dimmed surroundings ($surroundingLum)",
            animalLum > surroundingLum + 15.0
        )
    }

    @Test fun frozenWaterDarkensAtNight() {
        val palette = info.olli.weatherlwp.util.WaterColorUtil.WaterPalette(
            day = Color.rgb(60, 130, 190),
            dawn = Color.rgb(120, 110, 140),
            dusk = Color.rgb(110, 90, 120),
            night = Color.rgb(20, 30, 55),
            deep = Color.rgb(15, 35, 65),
            ice = Color.rgb(200, 220, 240)
        )
        val dayState = info.olli.weatherlwp.simulation.SimulationState.default().copy(
            timeOfDayHours = 12f, sunriseHours = 6f, sunsetHours = 20f
        )
        val nightState = info.olli.weatherlwp.simulation.SimulationState.default().copy(
            timeOfDayHours = 2f, sunriseHours = 6f, sunsetHours = 20f, isNight = true
        )
        val dayIce = info.olli.weatherlwp.util.WaterColorUtil.getWaterColor(dayState, true, palette)
        val nightIce = info.olli.weatherlwp.util.WaterColorUtil.getWaterColor(nightState, true, palette)
        val dayLum = 0.3 * Color.red(dayIce) + 0.59 * Color.green(dayIce) + 0.11 * Color.blue(dayIce)
        val nightLum = 0.3 * Color.red(nightIce) + 0.59 * Color.green(nightIce) + 0.11 * Color.blue(nightIce)
        assertTrue("Frozen water at night ($nightLum) must be much darker than day ($dayLum)", nightLum < dayLum * 0.55)
    }
}
