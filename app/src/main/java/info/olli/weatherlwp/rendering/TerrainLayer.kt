package info.olli.weatherlwp.rendering

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.os.Trace
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withClip
import androidx.core.graphics.withRotation
import androidx.core.graphics.withTranslation
import info.olli.weatherlwp.PreferenceDefaults
import info.olli.weatherlwp.parallax.ParallaxCalculator
import info.olli.weatherlwp.simulation.SimulationSettings
import info.olli.weatherlwp.simulation.SimulationState
import info.olli.weatherlwp.util.ColorMath

/**
 * Renders hills and trees with wind-based animation.
 * 
 * Uses SimulationState for:
 * - windStrength (affects tree sway amplitude)
 * - timeSeconds (for consistent wind animation across reloads)
 * - isNight (affects color tinting)
 * 
 * Uses RenderConstants for:
 * - World coordinate bounds
 * - Reference aspect ratio
 * - Parallax depth range
 * - Base colors
 * 
 * Supports integration with RandomEventLayer to draw ground animals at correct depth.
 */
class TerrainLayer(private val context: Context) : SceneLayer {
    override val layerType = LayerType.TERRAIN
    private val hillPaint = Paint().apply { style = Paint.Style.FILL; isAntiAlias = true; isDither = true }

    // Hill silhouettes are static in world space (parallax is applied via canvas.translate),
    // so their geometry is built once per resize/regeneration instead of every frame.
    private var hillPaths: Array<Path?> = emptyArray()
    private var hillMinYs: FloatArray = FloatArray(0)
    private var frostPaths: Array<Path?> = emptyArray()
    private var hillGeometryDirty = true

    // Terrain self-shadowing: ridges cast a soft band down the slope facing away from the
    // light. Depends only on the hill noise and the light direction, so the bands are built
    // once per geometry rebuild / light bucket instead of every frame.
    private var hillShadowPaths: Array<Path?> = emptyArray()
    private var hillShadowBucket = Int.MIN_VALUE
    private val hillShadowPaint = Paint().apply { style = Paint.Style.FILL; isAntiAlias = true }
    private val snowRidgePaint = Paint().apply {
        style = Paint.Style.STROKE; isAntiAlias = true; strokeJoin = Paint.Join.ROUND
    }
    private var grassPaint: Paint? = null
    private var grassScaleHeight = 0f
    private var leafCarpetPaint: Paint? = null
    private val leafCarpetMatrix = android.graphics.Matrix()
    private val fallenLeafPath = Path()

    /**
     * Soft, painterly tileable autumn leaf-litter texture drawn translucently over
     * near-to-mid hills. Uses a transparent base so the hill's vertical shading and
     * atmospheric haze remain intact instead of turning into flat high-frequency noise.
     */
    private fun getLeafCarpetPaint(): Paint {
        return leafCarpetPaint ?: Paint().apply {
            isAntiAlias = true
            isFilterBitmap = true
            val tile = createBitmap(LEAF_CARPET_TILE, LEAF_CARPET_TILE)
            val tileCanvas = Canvas(tile)
            val leafDrawPaint = Paint().apply { style = Paint.Style.FILL; isAntiAlias = true }
            val palette = intArrayOf(
                Color.rgb(168, 76, 30),    // Muted burnt sienna
                Color.rgb(176, 118, 38),   // Warm golden ochre
                Color.rgb(142, 54, 28),    // Deep autumn russet
                Color.rgb(192, 144, 52),   // Soft amber-gold
                Color.rgb(118, 66, 28),    // Earthy leaf-litter brown
                Color.rgb(156, 86, 32)     // Warm chestnut
            )
            val rng = kotlin.random.Random(913)
            val tileF = LEAF_CARPET_TILE.toFloat()

            // Pass 1: broad, soft tonal dapples so the ground reads as organic leaf drifts
            repeat(120) {
                val lx = rng.nextFloat() * tileF
                val ly = rng.nextFloat() * tileF
                val rx = 18f + rng.nextFloat() * 28f
                val ry = rx * (0.45f + rng.nextFloat() * 0.28f)
                val rot = rng.nextFloat() * 360f
                val baseColor = palette[rng.nextInt(palette.size)]
                leafDrawPaint.color = baseColor
                leafDrawPaint.alpha = 18 + rng.nextInt(22)
                for (ox in -1..1) for (oy in -1..1) {
                    val cx = lx + ox * tileF
                    val cy = ly + oy * tileF
                    if (cx + rx < 0f || cx - rx > tileF || cy + rx < 0f || cy - rx > tileF) continue
                    tileCanvas.withRotation(rot, cx, cy) {
                        tileCanvas.drawOval(cx - rx, cy - ry, cx + rx, cy + ry, leafDrawPaint)
                    }
                }
            }

            // Pass 2: soft, painterly oval leaf flecks (low contrast so the carpet blends naturally)
            repeat(180) {
                val lx = rng.nextFloat() * tileF
                val ly = rng.nextFloat() * tileF
                val rx = 5.0f + rng.nextFloat() * 5.5f
                val ry = rx * (0.45f + rng.nextFloat() * 0.20f)
                val rot = rng.nextFloat() * 360f
                val baseColor = palette[rng.nextInt(palette.size)]
                val shade = 0.85f + rng.nextFloat() * 0.20f
                leafDrawPaint.color = Color.rgb(
                    (Color.red(baseColor) * shade).toInt().coerceIn(0, 255),
                    (Color.green(baseColor) * shade).toInt().coerceIn(0, 255),
                    (Color.blue(baseColor) * shade).toInt().coerceIn(0, 255)
                )
                leafDrawPaint.alpha = 24 + rng.nextInt(28)
                for (ox in -1..1) for (oy in -1..1) {
                    val cx = lx + ox * tileF
                    val cy = ly + oy * tileF
                    if (cx + rx < 0f || cx - rx > tileF || cy + rx < 0f || cy - rx > tileF) continue
                    tileCanvas.withRotation(rot, cx, cy) {
                        tileCanvas.drawOval(cx - rx, cy - ry, cx + rx, cy + ry, leafDrawPaint)
                    }
                }
            }
            shader = android.graphics.BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        }.also { leafCarpetPaint = it }
    }

    /** Tileable dark/light blade strokes; drawn with low alpha so they only add texture. */
    private fun grassTexturePaint(): Paint {
        val paint = grassPaint ?: Paint().apply {
            val tile = createBitmap(GRASS_TILE, GRASS_TILE)
            val tileCanvas = Canvas(tile)
            val blade = Paint().apply { isAntiAlias = true; strokeWidth = 1.2f; strokeCap = Paint.Cap.ROUND }
            val random = kotlin.random.Random(77)
            repeat(220) {
                val bx = random.nextFloat() * GRASS_TILE
                val by = random.nextFloat() * GRASS_TILE
                val length = 3f + random.nextFloat() * 6f
                val tilt = (random.nextFloat() - 0.5f) * 3f
                blade.color = if (random.nextFloat() < 0.6f) Color.BLACK else Color.WHITE
                // Wrapped copies keep the tile seamless
                for (ox in -1..1) for (oy in -1..1) {
                    val sx = bx + ox * GRASS_TILE
                    val sy = by + oy * GRASS_TILE
                    tileCanvas.drawLine(sx, sy, sx + tilt, sy - length, blade)
                }
            }
            shader = android.graphics.BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        }.also { grassPaint = it }
        if (grassScaleHeight != height) {
            grassScaleHeight = height
            val scale = (height / RenderConstants.REFERENCE_HEIGHT).coerceAtLeast(0.5f)
            paint.shader.setLocalMatrix(android.graphics.Matrix().apply { setScale(scale, scale) })
        }
        return paint
    }

    /** Rebuild counters; see [TerrainRenderStats]. Exposed for benchmarks and tests. */
    val renderStats = TerrainRenderStats()

    private var width = 0f
    private var height = 0f
    private var lastGeneratedWidth = 0f
    private var lastGeneratedHeight = 0f
    /** Cached world-space half-width used for generation; avoids regeneration when viewport still fits. */
    private var generatedWorldHalf = 0f
    
    // Cached hill gradients to avoid per-frame LinearGradient allocation
    private var cachedHillGradientAmbientBucket = -1
    private var cachedHillGradientSnow = -1
    private var cachedHillGradientLightBucket = Int.MIN_VALUE
    private var cachedHillGradientSeasonBucket = -1
    private val cachedHillGradients = HashMap<Int, LinearGradient>()
    private val cachedValleyMistGradients = HashMap<Int, LinearGradient>()
    private val valleyMistPaint = Paint().apply { style = Paint.Style.FILL; isAntiAlias = true }

    /** Horizontal light bias for hill shading: -1 = light from the left, +1 = from the right, 0 = overhead. */
    private var hillLightBiasX = 0f

    /** Opacity of the ridge-shadow bands for the current frame; 0 disables them. */
    private var hillShadowAlpha = 0

    // Baked-decoration shadow scalars (mushrooms), refreshed once per frame like hillLightBiasX.
    // Baking these into the per-hill bitmap (instead of drawing per-frame per-mushroom) keeps
    // mushroom shadows in sync with the tree/bush shadow model without extra draw calls.
    private var decorShadowDirX = 0f
    private var decorShadowLengthFactor = 0.6f
    private var decorShadowAlpha = 0

    // Reused draw buffer for Y-sorted terrain interleaving (trees, bushes, animals)
    private class DrawEntry {
        var y = 0f
        var kind = DRAW_KIND_TREE
        var index = 0
    }

    /**
     * Categories of terrain decoration objects for rendering classification.
     * Static categories are safe to bake into a per-hill Bitmap cache;
     * they share the hill-layer parallax and do not change per frame.
     * Frost is excluded: it follows the dynamic snow level every frame.
     */
    enum class DecorationCategory { FLOWER, MUSHROOM, FOLIAGE, FROST }

    companion object {
        private const val DRAW_KIND_TREE = 0
        private const val DRAW_KIND_BUSH = 1

        // Band nearness (0 = farthest, 1 = nearest) below which small ground detail is skipped
        private const val FLOWER_MIN_NEARNESS = 0.6f
        private const val LEAF_MIN_NEARNESS = 0.4f
        private const val GROUND_DECOR_MIN_NEARNESS = 0.4f
        private const val SNOW_COLOR = 0xFFF6F9FF.toInt()
        private const val SNOW_GROUND_COLOR = 0xFFE8EDF5.toInt()
        private const val SNOW_SHADE_COLOR = 0xFF7888A8.toInt()
        private const val LEAF_BED_COLOR = 0xFF7A4E24.toInt()
        private const val GRASS_TILE = 160
        private const val GRASS_TEXTURE_ALPHA = 20f
        private const val LEAF_CARPET_TILE = 256
        /** Fallen leaf half-length range (screen-height fraction) on the nearest hill. */
        private const val LEAF_SIZE_MIN = 0.0020f
        private const val LEAF_SIZE_RANGE = 0.0022f

        /**
         * Left+right width fraction added to decoration bitmaps for parallax headroom.
         * Must be >= the maximum parallax X offset / screenWidth for any hill depth.
         * The existing viewport culling already uses this same 0.15 margin, confirming
         * it covers the full parallax range at all supported strength settings.
         * Also used as the vertical clearance above each hill's heightOffset so that
         * decoration bitmaps are tall enough even at maximum hill noise amplitude.
         */
        internal const val DECOR_BITMAP_MARGIN = 0.15f

        /**
         * Bounds of `getHillYFromNoise()` relative to a hill's heightOffset.
         * The noise term is `0.12 * (1 - normalizedValue)` with normalizedValue
         * clamped to 0.05..0.75, so the surface never rises above heightOffset.
         */
        internal const val HILL_SURFACE_MIN = 0.03f
        internal const val HILL_SURFACE_MAX = 0.12f

        /** How far (as a fraction of screen height) the shadow ray is marched toward the light. */
        private const val HILL_SHADOW_RAY_LENGTH = 0.16f

        /** Deepest a ridge-shadow band reaches down the slope, as a fraction of screen height. */
        private const val HILL_SHADOW_MAX_DEPTH = 0.028f

        /** Steps taken along the shadow ray; more steps catch occluders at more distances. */
        private const val HILL_SHADOW_RAY_SAMPLES = 4

        /** Returns true for decoration categories that can be baked into a static Bitmap. */
        fun isStaticDecoration(category: DecorationCategory): Boolean =
            category == DecorationCategory.FLOWER ||
            category == DecorationCategory.MUSHROOM ||
            category == DecorationCategory.FOLIAGE
    }

    private var drawEntryBuffer = Array(128) { DrawEntry() }
    
    // Delegated renderers for decomposition
    private val treeRenderer = TreeRenderer()
    private val bushRenderer = BushRenderer()
    
    // Callback for drawing ground events at specific depth levels
    // Called during draw() between tree layers to integrate animals with proper depth
    var groundEventDrawer: GroundEventDrawer? = null
    
    /**
     * Callback interface for drawing ground events at specific depth levels.
     */
    interface GroundEventDrawEntry {
        val yRatio: Float
        fun draw()
    }

    interface GroundEventDrawer {
        /**
         * Draw ground events in the depth range [minDepth, maxDepth).
         * @param minDepth Minimum depth factor (inclusive)
         * @param maxDepth Maximum depth factor (exclusive)
         */
        fun drawInRange(minDepth: Float, maxDepth: Float)
        
        /**
         * Get ground events in the depth range [minDepth, maxDepth) with their current Y positions.
         * Used for Y-based sorting with trees.
         * Returns reusable entry objects to avoid per-frame lambda/Pair allocations.
         */
        fun getEventsInRange(minDepth: Float, maxDepth: Float): List<GroundEventDrawEntry> = emptyList()
    }
    
    /**
     * Callback for drawing river/water at a specific depth layer.
     * Called after each hill fill but BEFORE trees, so trees appear in front of water.
     */
    fun interface RiverAtDepthDrawer {
        fun drawAtDepth(canvas: Canvas, depthFactor: Float, layerIndex: Int, totalLayers: Int)
    }
    
    /** River drawer, set by ParallaxScene to draw river segments between terrain layers. */
    var riverDrawer: RiverAtDepthDrawer? = null
    
    /** Lake drawer, set by ParallaxScene to draw lake at its target terrain layer. */
    var lakeDrawer: RiverAtDepthDrawer? = null
    
    // Data structures (immutable after creation)
    private data class HillData(
        val noiseSeed: Int,
        val depthAmplitudeScale: Float,
        val depthFactor: Float,
        val heightOffset: Float,
        val dayColor: Int
    )
    
    // Thread-safe terrain data using volatile references + immutable lists
    @Volatile private var hills: List<HillData> = emptyList()

    // Cached transform: rebuilt on resize, reused every frame
    private var cachedTransform = WorldViewportTransform(1f, 1f)
    
    // Settings
    private var hillCount = 5
    private var hillStartY = 0.50f
    private var hillEndY = 0.85f
    private var randomSeed = PreferenceDefaults.RANDOM_SEED
    private var hillRoughness = 1.0f
    private var hillAmplitude = 1.0f
    private var hillFrequency = 2.0f
    
    // Hill layer depth settings
    private var hillDistance = 0f
    private var hillDepthSpread = 0.5f
    
    // Seasonal settings
    private var springFlowersEnabled = true
    private var springFlowerDensity = 500
    private var springFlowerSpread = 0.5f
    private var autumnGrassEnabled = true
    private var autumnGrassIntensity = 50
    private var winterSnowEnabled = true
    private var winterSnowCoverage = PreferenceDefaults.WINTER_SNOW_COVERAGE
    
    // Dynamic snow from weather history
    private var useWeatherSnow = true
    
    // Seasonal decoration settings
    private var fallenLeavesEnabled = true
    private var fallenLeavesDensity = 50
    private var mushroomsEnabled = true
    private var mushroomDensity = 20
    private var frostEnabled = true
    
    // Flower cluster settings
    private var flowerClusterEnabled = PreferenceDefaults.FLOWER_CLUSTER_ENABLED
    private var flowerClusterDensity = PreferenceDefaults.FLOWER_CLUSTER_DENSITY
    private var flowerClusterRadius = PreferenceDefaults.FLOWER_CLUSTER_RADIUS
    private var flowerClusterMinCount = PreferenceDefaults.FLOWER_CLUSTER_MIN_COUNT
    private var flowerClusterMaxCount = PreferenceDefaults.FLOWER_CLUSTER_MAX_COUNT
    private var flowerClusterFalloff = PreferenceDefaults.FLOWER_CLUSTER_FALLOFF / 100f
    private var flowerClusterNoise = PreferenceDefaults.FLOWER_CLUSTER_NOISE / 100f
    
    // Mushroom cluster settings
    private var mushroomClusterEnabled = PreferenceDefaults.MUSHROOM_CLUSTER_ENABLED
    private var mushroomClusterDensity = PreferenceDefaults.MUSHROOM_CLUSTER_DENSITY
    private var mushroomClusterRadius = PreferenceDefaults.MUSHROOM_CLUSTER_RADIUS
    private var mushroomClusterMinCount = PreferenceDefaults.MUSHROOM_CLUSTER_MIN_COUNT
    private var mushroomClusterMaxCount = PreferenceDefaults.MUSHROOM_CLUSTER_MAX_COUNT
    private var mushroomClusterFalloff = PreferenceDefaults.MUSHROOM_CLUSTER_FALLOFF / 100f
    private var mushroomClusterNoise = PreferenceDefaults.MUSHROOM_CLUSTER_NOISE / 100f
    
    // Foliage accumulation settings
    private var foliageUnderTreeBias = PreferenceDefaults.FOLIAGE_UNDER_TREE_BIAS / 100f
    private var foliageMatchingTreeBias = PreferenceDefaults.FOLIAGE_MATCHING_TREE_BIAS / 100f
    private var foliageWindScatterStrength = PreferenceDefaults.FOLIAGE_WIND_SCATTER_STRENGTH / 100f
    private var foliageWindDirection = PreferenceDefaults.FOLIAGE_WIND_DIRECTION.toFloat()
    private var foliageRandomScatter = PreferenceDefaults.FOLIAGE_RANDOM_SCATTER / 100f
    
    // Pre-generated flower positions (per hill)
    private data class FlowerData(
        val worldX: Float,
        val yOffset: Float,
        val color: Int,
        val size: Float
    )
    @Volatile private var flowersByHill: Map<Int, List<FlowerData>> = emptyMap()
    
    // Pre-generated fallen leaf positions (per hill)
    private data class FallenLeafData(
        val worldX: Float,
        val yOffset: Float,
        val color: Int,
        val size: Float,
        val rotation: Float
    )
    @Volatile private var fallenLeavesByHill: Map<Int, List<FallenLeafData>> = emptyMap()
    
    // Pre-generated mushroom positions (per hill)
    private data class MushroomData(
        val worldX: Float,
        val yOffset: Float,
        val capColor: Int,
        val size: Float
    )
    @Volatile private var mushroomsByHill: Map<Int, List<MushroomData>> = emptyMap()
    
    private val leafPaint = Paint().apply { style = Paint.Style.FILL; isAntiAlias = true }
    private val mushroomPaint = Paint().apply { style = Paint.Style.FILL; isAntiAlias = true }
    private val mushroomCapPaint = Paint().apply { style = Paint.Style.FILL; isAntiAlias = true }
    private val mushroomShadowPaint = Paint().apply { style = Paint.Style.FILL; isAntiAlias = true }
    // strokeWidth 0 = hairline stroke
    private val frostPaint = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = 0f
        isAntiAlias = true
    }
    private val flowerPaint = Paint().apply { style = Paint.Style.FILL; isAntiAlias = true }

    // ===== Static decoration bitmap cache =====
    // One Bitmap per hill containing pre-rendered flowers, mushrooms, and foliage.
    // Re-baked when decoration settings, season weights, or ambient color change.
    // Frost is drawn per-frame and is never baked.
    internal val decorationCache = DecorationBitmapCache()
    private val decorationBitmapPaint = Paint()

    /**
     * Per-hill vertical extent of the baked decorations, as screen-height ratios.
     * Decorations hug the hill contour, so this band is far smaller than the full
     * screen height and keeps the cached bitmaps small.
     */
    private var decorBandTopRatio: FloatArray = FloatArray(0)
    private var decorBandBottomRatio: FloatArray = FloatArray(0)

    init {
        reloadSettings(SimulationSettings.fromSnapshot(emptyMap<String, Any?>()))
    }

    private fun darkenColor(color: Int, factor: Float = 0.65f): Int = ColorMath.darkenColor(color, factor)
    
    // Blend color towards brown for autumn
    private fun autumnColor(color: Int, intensity: Float): Int {
        // Brown tones: reduce green, add red/yellow
        val r = Color.red(color)
        val g = Color.green(color)
        val b = Color.blue(color)
        val brownR = 139
        val brownG = 119
        val brownB = 101
        return Color.rgb(
            (r + (brownR - r) * intensity).toInt().coerceIn(0, 255),
            (g + (brownG - g) * intensity * 0.6f).toInt().coerceIn(0, 255),
            (b + (brownB - b) * intensity).toInt().coerceIn(0, 255)
        )
    }

    private fun generateTerrain() {
        generateHills()
        regenerateVegetation()
    }

    /**
     * Regenerate trees, bushes, and seasonal decorations using existing hills.
     * Called when vegetation/decoration settings change without hill shape changes.
     */
    private fun regenerateVegetation() {
        val currentHills = hills
        if (currentHills.isEmpty() || width <= 0f) return
        val hillInfos = currentHills.map {
            TreeRenderer.HillInfo(
                it.noiseSeed, it.depthAmplitudeScale, it.depthFactor, it.heightOffset,
                hillFrequency, hillRoughness, hillAmplitude
            )
        }
        treeRenderer.generateTrees(hillInfos, width, height, randomSeed)
        treeRenderer.generateTreeDecorations(randomSeed)
        bushRenderer.generateBushes(hillInfos, width, height, randomSeed)
        bushRenderer.generateBushDecorations(randomSeed)
        generateSeasonalDecorations(currentHills)
    }
    
    private fun generateHills() {
        // Build new list (thread-safe: atomic swap at end)
        val newHills = ArrayList<HillData>(hillCount)
        
        for (i in 0 until hillCount) {
            // Base depth from 0 (background) to 1 (foreground)
            val baseDepth = i.toFloat() / hillCount.coerceAtLeast(1)
            
            // Apply hillDistance and hillDepthSpread:
            // - hillDistance (0-1): shifts all hills back (0=at camera, 1=near mountains)
            // - hillDepthSpread (0-1): controls spread along z-axis (0=flat, 1=deep)
            val effectiveSpread = hillDepthSpread * (1f - hillDistance)
            val minDepth = 1f - hillDistance - effectiveSpread
            val maxDepth = 1f - hillDistance
            val depth = minDepth + baseDepth * (maxDepth - minDepth)
            
            // Parallax depth factor using normalized 0-1 range from RenderConstants
            val depthFactor = RenderConstants.PARALLAX_HILLS_MIN + 
                depth.coerceIn(0f, 1f) * (RenderConstants.PARALLAX_HILLS_MAX - RenderConstants.PARALLAX_HILLS_MIN)
            
            val heightOffset = hillStartY + baseDepth * (hillEndY - hillStartY)
            
            // Depth-based amplitude scaling: background hills have smaller amplitude
            val depthAmplitudeScale = 0.4f + depth.coerceIn(0f, 1f) * 0.6f
            
            // Noise seed for this hill (deterministic from hill index + randomSeed)
            val noiseSeed = i * 1337 + randomSeed
            
            // Near bands slightly darker; distance lightening comes from bandHaze at draw time
            val brightness = 1.1f - depth * 0.25f
            val dayColor = Color.rgb(
                (Color.red(RenderConstants.HILL_BASE_COLOR) * brightness).toInt(),
                (Color.green(RenderConstants.HILL_BASE_COLOR) * brightness).toInt(),
                (Color.blue(RenderConstants.HILL_BASE_COLOR) * brightness).toInt()
            )
            
            newHills.add(HillData(noiseSeed, depthAmplitudeScale, depthFactor, heightOffset, dayColor))
        }
        // Sort by depthFactor: most negative (background) draws first
        newHills.sortBy { it.depthFactor }
        
        // Atomic reference swap (volatile ensures visibility to render thread)
        hills = newHills
        hillGeometryDirty = true
        
        // Generate seasonal decorations after hills are created
        generateSeasonalDecorations(newHills)
    }
    
    private fun meadowFlowerWeight(worldX: Float, hillIndex: Int): Float =
        0.15f + 1.6f * (1f - VegetationUtil.forestMask(worldX, randomSeed, hillIndex))

    private fun forestMushroomWeight(worldX: Float, hillIndex: Int): Float =
        0.1f + 1.6f * VegetationUtil.forestMask(worldX, randomSeed, hillIndex)

    private fun generateSeasonalDecorations(currentHills: List<HillData>) {
        // Always pre-generate all seasonal decorations.
        // Visibility/opacity is controlled at draw time using season blend factors,
        // enabling smooth transitions between seasons.
        
        // Cell-based generation range: use the cached coverage (includes preload margin)
        val worldHalf = generatedWorldHalf.takeIf { it > 0f }
            ?: RenderConstants.getVisibleWorldHalf(width, height)
        
        // Cell sizes for each decoration type (world units)
        val flowerCellSize = 5f
        val leafCellSize = 3.5f
        val mushroomCellSize = 20f
        
        // Generate spring flowers using cell-based placement (with optional clustering)
        if (springFlowersEnabled) {
            val flowerColors = intArrayOf(
                Color.rgb(224, 174, 182),  // Muted wild rose
                Color.rgb(220, 202, 118),  // Soft meadow buttercup
                Color.rgb(226, 226, 218),  // Warm daisy white
                Color.rgb(174, 152, 200),  // Soft wild lavender
                Color.rgb(214, 162, 114)   // Muted marigold
            )
            val newFlowers = mutableMapOf<Int, List<FlowerData>>()
            val densityFraction = (springFlowerDensity / 500f).coerceIn(0.05f, 1f)
            val indexRange = WorldViewportTransform.indexRangeForWorldRange(-worldHalf, worldHalf, flowerCellSize)
            
            for (hillIndex in currentHills.indices) {
                val hillFlowers = mutableListOf<FlowerData>()
                val nearness = RenderConstants.bandNearness(hillIndex, currentHills.size)
                if (nearness < FLOWER_MIN_NEARNESS) {
                    newFlowers[hillIndex] = hillFlowers
                    continue
                }
                val depthSize = 0.6f + 0.4f * nearness
                if (flowerClusterEnabled) {
                    // Cluster mode: pick cluster centers, scatter flowers with
                    // uniform-disk sampling, smoothstep falloff, and noise displacement.
                    val clusterDensity = (flowerClusterDensity / 100f).coerceIn(0.05f, 1f)
                    val clusterRadiusWorld = flowerClusterRadius / 100f * flowerCellSize * 4f
                    for (cellIndex in indexRange) {
                        val cellSeed = randomSeed + 6000 + hillIndex
                        val h = DeterministicLayout.hashToFloat(cellSeed, cellIndex, 0)
                        val centerWorldX = cellIndex * flowerCellSize +
                            (DeterministicLayout.hashToFloat(cellSeed, cellIndex, 1) - 0.5f) * flowerCellSize * 0.9f
                        if (h > clusterDensity * densityFraction * meadowFlowerWeight(centerWorldX, hillIndex)) continue
                        
                        val clusterRandom = DeterministicLayout.random(cellSeed, section = 610, index = cellIndex)
                        val count = flowerClusterMinCount + clusterRandom.nextInt(
                            (flowerClusterMaxCount - flowerClusterMinCount + 1).coerceAtLeast(1))
                        // One colour per cluster reads as a patch instead of confetti
                        val clusterColor = flowerColors[clusterRandom.nextInt(flowerColors.size)]
                        for (f in 0 until count) {
                            // Uniform-disk sampling: sqrt(u) * r gives uniform area distribution
                            val angle = clusterRandom.nextFloat() * 2f * kotlin.math.PI.toFloat()
                            val rawDist = kotlin.math.sqrt(clusterRandom.nextFloat().toDouble()).toFloat() * clusterRadiusWorld
                            
                            // Smoothstep falloff: reduce item size near edge based on falloff curve
                            val normalizedDist = (rawDist / clusterRadiusWorld.coerceAtLeast(0.01f)).coerceIn(0f, 1f)
                            val falloffWeight = 1f - normalizedDist * normalizedDist * flowerClusterFalloff
                            
                            // Noise-based displacement: break circular symmetry
                            val noiseOffset = if (flowerClusterNoise > 0.01f) {
                                val nx = DeterministicLayout.hashToFloat(cellSeed + f, cellIndex, 10) - 0.5f
                                val ny = DeterministicLayout.hashToFloat(cellSeed + f, cellIndex, 11) - 0.5f
                                Pair(nx * flowerClusterNoise * clusterRadiusWorld, ny * flowerClusterNoise * clusterRadiusWorld * 0.3f)
                            } else {
                                Pair(0f, 0f)
                            }
                            
                            val worldX = centerWorldX +
                                kotlin.math.cos(angle.toDouble()).toFloat() * rawDist + noiseOffset.first
                            val maxVerticalOffset = springFlowerSpread * 0.06f
                            val verticalOffset = clusterRandom.nextFloat() * maxVerticalOffset + noiseOffset.second * 0.02f
                            val baseSize = (0.0014f + clusterRandom.nextFloat() * 0.0018f) * depthSize
                            hillFlowers.add(FlowerData(
                                worldX = worldX,
                                yOffset = verticalOffset,
                                color = clusterColor,
                                size = baseSize * falloffWeight.coerceAtLeast(0.3f)
                            ))
                        }
                    }
                } else {
                    // Uniform placement
                    for (cellIndex in indexRange) {
                        val cellSeed = randomSeed + 6000 + hillIndex
                        val h = DeterministicLayout.hashToFloat(cellSeed, cellIndex, 0)
                        val worldX = cellIndex * flowerCellSize +
                            (DeterministicLayout.hashToFloat(cellSeed, cellIndex, 1) - 0.5f) * flowerCellSize * 0.9f
                        if (h > densityFraction * meadowFlowerWeight(worldX, hillIndex)) continue
                        
                        val maxVerticalOffset = springFlowerSpread * 0.06f
                        val verticalOffset = DeterministicLayout.hashToFloat(cellSeed, cellIndex, 2) * maxVerticalOffset
                        val colorIdx = (DeterministicLayout.hashToFloat(cellSeed, cellIndex, 3) * flowerColors.size).toInt()
                            .coerceIn(0, flowerColors.size - 1)
                        hillFlowers.add(FlowerData(
                            worldX = worldX,
                            yOffset = verticalOffset,
                            color = flowerColors[colorIdx],
                            size = (0.0014f + DeterministicLayout.hashToFloat(cellSeed, cellIndex, 4) * 0.0018f) * depthSize
                        ))
                    }
                }
                newFlowers[hillIndex] = hillFlowers
            }
            flowersByHill = newFlowers
        } else {
            flowersByHill = emptyMap()
        }
        
        // Generate fallen leaves with rich tree-biased carpets and full-slope scatter.
        // Pre-baked into per-hill DecorationBitmapCache bitmaps so high counts cost zero per-frame draw calls.
        if (fallenLeavesEnabled) {
            val leafColors = intArrayOf(
                Color.rgb(184, 76, 28),    // Warm burnt orange-red
                Color.rgb(178, 122, 34),   // Golden ochre
                Color.rgb(152, 52, 26),    // Deep crimson
                Color.rgb(198, 148, 46),   // Soft autumn gold
                Color.rgb(134, 72, 28),    // Russet brown
                Color.rgb(196, 98, 30),    // Muted autumn orange
                Color.rgb(164, 92, 30)     // Warm chestnut ochre
            )
            val newLeaves = mutableMapOf<Int, List<FallenLeafData>>()
            val densityFraction = (fallenLeavesDensity / 100f).coerceIn(0.05f, 1f)
            val leafIndexRange = WorldViewportTransform.indexRangeForWorldRange(-worldHalf, worldHalf, leafCellSize)
            
            // Pre-compute tree positions per hill for foliage biasing
            val treesByHillIndex = if (foliageUnderTreeBias > 0.01f) {
                val allTrees = treeRenderer.treesByDepth
                val hillInfos = currentHills.map { it.depthFactor }
                hillInfos.mapIndexed { idx, depth ->
                    idx to (allTrees[depth] ?: emptyList())
                }.toMap()
            } else {
                emptyMap()
            }
            
            // Wind direction for scatter (radians)
            val windRad = Math.toRadians(foliageWindDirection.toDouble()).toFloat()
            val windDirX = kotlin.math.cos(windRad)
            val windDirY = kotlin.math.sin(windRad) * 0.3f  // Flatten vertical component
            
            for (hillIndex in currentHills.indices) {
                val hillLeaves = mutableListOf<FallenLeafData>()
                val nearness = RenderConstants.bandNearness(hillIndex, currentHills.size)
                if (nearness < LEAF_MIN_NEARNESS) {
                    newLeaves[hillIndex] = hillLeaves
                    continue
                }
                // Same depth scaling as bushes, so leaves stay small next to them
                val leafDepthScale = 0.35f + 0.65f * nearness
                val hillTrees = treesByHillIndex[hillIndex] ?: emptyList()
                
                // Tree-biased leaf carpets: deciduous trees shed thick carpets underneath and downwind.
                if (hillTrees.isNotEmpty() && foliageUnderTreeBias > 0.01f) {
                    for (tree in hillTrees) {
                        val treeSeed = randomSeed + 8500 + tree.index
                        val treeRandom = DeterministicLayout.random(treeSeed, section = 820, index = hillIndex)
                        
                        // Deciduous trees produce rich carpets; conifers shed very few
                        val typeBias = if (tree.treeType == TreeRenderer.TreeType.LEAF)
                            1f + foliageMatchingTreeBias
                        else
                            0.2f
                        
                        // Leaf count proportional to bias, density, and tree scale (canopy proxy)
                        val canopyFactor = tree.scale.coerceIn(0.5f, 2f)
                        val numLeaves = (foliageUnderTreeBias * typeBias * densityFraction * canopyFactor * 36f)
                            .toInt().coerceIn(3, 70)
                        
                        // Scatter radius scales with tree canopy (larger trees → wider scatter)
                        val scatterRadius = (0.4f + foliageRandomScatter) * leafCellSize * canopyFactor * 2.8f
                        val treeAutumnColor = if (tree.treeType == TreeRenderer.TreeType.LEAF)
                            VegetationUtil.autumnColor(tree.dayColor, 1f, tree.index)
                        else
                            leafColors[treeRandom.nextInt(leafColors.size)]
                        
                        for (l in 0 until numLeaves) {
                            // Biased disk sampling: denser near the trunk, tapering outward
                            val scatterAngle = treeRandom.nextFloat() * 2f * kotlin.math.PI.toFloat()
                            val radialU = treeRandom.nextFloat()
                            val rawDist = (radialU * 0.6f + kotlin.math.sqrt(radialU.toDouble()).toFloat() * 0.4f) * scatterRadius
                            
                            val distFraction = (rawDist / scatterRadius.coerceAtLeast(0.01f)).coerceIn(0f, 1f)
                            val sizeFalloff = 1f - distFraction * 0.35f
                            
                            var worldX = tree.worldX +
                                kotlin.math.cos(scatterAngle.toDouble()).toFloat() * rawDist
                            
                            // Wind scatter: asymmetric drift downwind
                            val windMagnitude = foliageWindScatterStrength * leafCellSize * 2.2f * treeRandom.nextFloat()
                            val crossWind = (treeRandom.nextFloat() - 0.5f) * windMagnitude * 0.35f
                            worldX += windDirX * windMagnitude + crossWind
                            
                            val slopeBias = treeRandom.nextFloat()
                            val ySpread = (slopeBias * slopeBias * 0.11f + 0.003f +
                                windDirY * foliageWindScatterStrength * 0.025f).coerceAtLeast(0.002f)
                            
                            // Harmonize most fallen leaves with the canopy above, mixing in a bit of earthy litter
                            val baseColor = if (treeRandom.nextFloat() < 0.72f)
                                RenderConstants.lerpColor(treeAutumnColor, LEAF_BED_COLOR, treeRandom.nextFloat() * 0.35f)
                            else
                                leafColors[treeRandom.nextInt(leafColors.size)]
                            hillLeaves.add(FallenLeafData(
                                worldX = worldX,
                                yOffset = ySpread,
                                color = baseColor,
                                size = (LEAF_SIZE_MIN + treeRandom.nextFloat() * LEAF_SIZE_RANGE) * sizeFalloff * leafDepthScale,
                                rotation = treeRandom.nextFloat() * 360f
                            ))
                        }
                    }
                }
                
                // Ambient slope scatter across the hill (multiple leaves per active cell)
                val baseCellChance = if (foliageUnderTreeBias > 0.01f && hillTrees.isNotEmpty())
                    (0.35f + densityFraction * 0.65f) * (1f - foliageUnderTreeBias * 0.25f)
                else
                    (0.45f + densityFraction * 0.55f)
                val maxLeavesPerCell = (1 + (densityFraction * 5f).toInt()).coerceIn(1, 6)
                for (cellIndex in leafIndexRange) {
                    val cellSeed = randomSeed + 8000 + hillIndex
                    val h = DeterministicLayout.hashToFloat(cellSeed, cellIndex, 0)
                    if (h > baseCellChance) continue
                    
                    val cellRandom = DeterministicLayout.random(cellSeed, section = 810, index = cellIndex)
                    val count = 1 + cellRandom.nextInt(maxLeavesPerCell)
                    for (k in 0 until count) {
                        val worldX = cellIndex * leafCellSize + (cellRandom.nextFloat() - 0.5f) * leafCellSize * 0.95f
                        val colorIdx = cellRandom.nextInt(leafColors.size)
                        val slopeU = cellRandom.nextFloat()
                        val ySpread = 0.004f + slopeU * slopeU * 0.17f
                        hillLeaves.add(FallenLeafData(
                            worldX = worldX,
                            yOffset = ySpread,
                            color = leafColors[colorIdx],
                            size = (LEAF_SIZE_MIN + cellRandom.nextFloat() * LEAF_SIZE_RANGE) * leafDepthScale,
                            rotation = cellRandom.nextFloat() * 360f
                        ))
                    }
                }
                newLeaves[hillIndex] = hillLeaves
            }
            fallenLeavesByHill = newLeaves
        } else {
            fallenLeavesByHill = emptyMap()
        }
        
        // Generate mushrooms using cell-based placement (with optional clustering)
        if (mushroomsEnabled) {
            val capColors = intArrayOf(
                Color.rgb(156, 62, 42),    // Muted woodland russet-red
                Color.rgb(186, 152, 88),   // Warm tan/beige cap
                Color.rgb(148, 114, 64),   // Earthy brown cap
                Color.rgb(188, 148, 72),   // Soft golden chanterelle ochre
                Color.rgb(126, 86, 46)     // Deep chestnut brown
            )
            val newMushrooms = mutableMapOf<Int, List<MushroomData>>()
            val densityFraction = (mushroomDensity / 100f).coerceIn(0.05f, 1f)
            val mushIndexRange = WorldViewportTransform.indexRangeForWorldRange(-worldHalf, worldHalf, mushroomCellSize)
            
            for (hillIndex in currentHills.indices) {
                val hillMushrooms = mutableListOf<MushroomData>()
                if (RenderConstants.bandNearness(hillIndex, currentHills.size) < GROUND_DECOR_MIN_NEARNESS) {
                    newMushrooms[hillIndex] = hillMushrooms
                    continue
                }
                if (mushroomClusterEnabled) {
                    // Cluster mode: uniform-disk sampling with falloff and noise displacement
                    val clusterDensity = (mushroomClusterDensity / 100f).coerceIn(0.05f, 1f)
                    val clusterRadiusWorld = mushroomClusterRadius / 100f * mushroomCellSize * 2f
                    for (cellIndex in mushIndexRange) {
                        val cellSeed = randomSeed + 9000 + hillIndex
                        val h = DeterministicLayout.hashToFloat(cellSeed, cellIndex, 0)
                        val centerWorldX = cellIndex * mushroomCellSize +
                            (DeterministicLayout.hashToFloat(cellSeed, cellIndex, 1) - 0.5f) * mushroomCellSize * 0.8f
                        if (h > clusterDensity * densityFraction * forestMushroomWeight(centerWorldX, hillIndex)) continue
                        
                        val clusterRandom = DeterministicLayout.random(cellSeed, section = 910, index = cellIndex)
                        val count = mushroomClusterMinCount + clusterRandom.nextInt(
                            (mushroomClusterMaxCount - mushroomClusterMinCount + 1).coerceAtLeast(1))
                        for (m in 0 until count) {
                            val angle = clusterRandom.nextFloat() * 2f * kotlin.math.PI.toFloat()
                            val rawDist = kotlin.math.sqrt(clusterRandom.nextFloat().toDouble()).toFloat() * clusterRadiusWorld
                            
                            val normalizedDist = (rawDist / clusterRadiusWorld.coerceAtLeast(0.01f)).coerceIn(0f, 1f)
                            val falloffWeight = 1f - normalizedDist * normalizedDist * mushroomClusterFalloff
                            
                            val noiseOffset = if (mushroomClusterNoise > 0.01f) {
                                val nx = DeterministicLayout.hashToFloat(cellSeed + m, cellIndex, 10) - 0.5f
                                nx * mushroomClusterNoise * clusterRadiusWorld
                            } else { 0f }
                            
                            val worldX = centerWorldX +
                                kotlin.math.cos(angle.toDouble()).toFloat() * rawDist + noiseOffset
                            val colorIdx = clusterRandom.nextInt(capColors.size)
                            val baseSize = 0.004f + clusterRandom.nextFloat() * 0.005f
                            hillMushrooms.add(MushroomData(
                                worldX = worldX,
                                yOffset = clusterRandom.nextFloat() * 0.04f,
                                capColor = capColors[colorIdx],
                                size = baseSize * falloffWeight.coerceAtLeast(0.4f)
                            ))
                        }
                    }
                } else {
                    // Uniform placement
                    for (cellIndex in mushIndexRange) {
                        val cellSeed = randomSeed + 9000 + hillIndex
                        val h = DeterministicLayout.hashToFloat(cellSeed, cellIndex, 0)
                        val worldX = cellIndex * mushroomCellSize +
                            (DeterministicLayout.hashToFloat(cellSeed, cellIndex, 1) - 0.5f) * mushroomCellSize * 0.8f
                        if (h > densityFraction * forestMushroomWeight(worldX, hillIndex)) continue
                        
                        val colorIdx = (DeterministicLayout.hashToFloat(cellSeed, cellIndex, 2) * capColors.size).toInt()
                            .coerceIn(0, capColors.size - 1)
                        hillMushrooms.add(MushroomData(
                            worldX = worldX,
                            yOffset = DeterministicLayout.hashToFloat(cellSeed, cellIndex, 3) * 0.04f,
                            capColor = capColors[colorIdx],
                            size = 0.004f + DeterministicLayout.hashToFloat(cellSeed, cellIndex, 4) * 0.005f
                        ))
                    }
                }
                newMushrooms[hillIndex] = hillMushrooms
            }
            mushroomsByHill = newMushrooms
        } else {
            mushroomsByHill = emptyMap()
        }
        computeDecorationBands(currentHills)
        decorationCache.markDirty()
        decorationCache.oomBlocked = false  // settings changed: allow bake retry even after prior OOM
    }

    /** Measure the vertical band each hill's decorations occupy, in screen-height ratios. */
    private fun computeDecorationBands(currentHills: List<HillData>) {
        val tops = FloatArray(currentHills.size)
        val bottoms = FloatArray(currentHills.size)
        for (i in currentHills.indices) {
            val surfaceMin = currentHills[i].heightOffset + HILL_SURFACE_MIN
            val surfaceMax = currentHills[i].heightOffset + HILL_SURFACE_MAX
            var top = Float.MAX_VALUE
            var bottom = -Float.MAX_VALUE

            flowersByHill[i]?.forEach {
                top = minOf(top, surfaceMin + it.yOffset - it.size)
                bottom = maxOf(bottom, surfaceMax + it.yOffset + it.size)
            }
            fallenLeavesByHill[i]?.forEach {
                top = minOf(top, surfaceMin + it.yOffset - it.size)
                bottom = maxOf(bottom, surfaceMax + it.yOffset + it.size)
            }
            mushroomsByHill[i]?.forEach {
                top = minOf(top, surfaceMin + it.yOffset - it.size * 1.3f)
                bottom = maxOf(bottom, surfaceMax + it.yOffset)
            }

            if (top > bottom) {
                tops[i] = 0f
                bottoms[i] = 0f  // empty band: no bitmap is baked for this hill
            } else {
                tops[i] = (top - 0.005f).coerceAtLeast(0f)
                bottoms[i] = (bottom + 0.005f).coerceAtMost(1f)
            }
        }
        decorBandTopRatio = tops
        decorBandBottomRatio = bottoms
    }
    
    /** Evaluate hill Y at world-space X using noise. */
    private fun getHillY(worldX: Float, hill: HillData): Float {
        return VegetationUtil.getHillYFromNoise(
            worldX, hill.noiseSeed, hill.depthAmplitudeScale, hill.heightOffset,
            hillFrequency, hillRoughness, hillAmplitude
        )
    }
    
    /**
     * Get hill Y position at given world-space X and depth factor.
     * Used by ground events to follow terrain contour.
     * @param worldX World-space X position (0 = center)
     * @param depthFactor Depth layer to sample (matches hill depthFactor)
     * @return Y position as ratio of screen height (0.0=top, 1.0=bottom)
     */
    fun getHillYAtWorldX(worldX: Float, depthFactor: Float): Float {
        // Allocation-free: this is called in tight per-frame sampling loops (river/lake
        // contour sampling, ground events), so it must not build the Pair from getHillInfoAtWorldX.
        val closest = findClosestHill(depthFactor) ?: return 0.85f
        return getHillY(worldX, closest)
    }

    /** Project a screen-pixel X to world space using the current viewport. */
    fun screenToWorldX(screenX: Float): Float = cachedTransform.screenToWorldX(screenX)

    /** Project a world-space X to screen pixels using the current viewport. */
    fun worldToScreenX(worldX: Float): Float = cachedTransform.worldToScreenX(worldX)

    /** Total pre-generated fallen leaves across all hills (for tests/diagnostics). */
    internal fun fallenLeafCount(): Int = fallenLeavesByHill.values.sumOf { it.size }

    /**
     * Tree crown spawn point in world/screen-ratio coordinates for tree-anchored events
     * such as falling leaves.
     */
    data class TreeCrownSpawn(
        val worldX: Float,
        val yRatio: Float,
        val depthFactor: Float,
        val crownRadiusRatio: Float
    )

    /**
     * Deterministically pick a visible deciduous (LEAF) tree crown — falling back to any
     * visible tree if no deciduous trees exist — using [random].
     *
     * Candidates are restricted to the core visible world span and ordered deterministically
     * by `(depthFactor, worldX)` so preview and live wallpaper choose the same tree.
     */
    fun pickTreeCrownSpawn(random: kotlin.random.Random): TreeCrownSpawn? {
        if (width <= 0f || height <= 0f) return null
        val allTrees = treeRenderer.treesByDepth
        if (allTrees.isEmpty()) return null

        // Use the canonical portrait core world span so wide preview and portrait wallpaper
        // build the exact same candidate pool and pick the same tree crown for a given seed.
        val canonicalWorldHalf = RenderConstants.getVisibleWorldHalf(1080f, 1920f) * 0.9f
        val leafCandidates = ArrayList<TreeRenderer.TreeData>()
        val fallbackCandidates = ArrayList<TreeRenderer.TreeData>()

        fun collectWithin(maxAbsWorldX: Float) {
            leafCandidates.clear()
            fallbackCandidates.clear()
            for ((_, list) in allTrees) {
                for (tree in list) {
                    if (kotlin.math.abs(tree.worldX) > maxAbsWorldX) continue
                    if (tree.treeType == TreeRenderer.TreeType.LEAF) {
                        leafCandidates.add(tree)
                    } else {
                        fallbackCandidates.add(tree)
                    }
                }
            }
        }

        collectWithin(canonicalWorldHalf)
        if (leafCandidates.isEmpty() && fallbackCandidates.isEmpty()) {
            collectWithin(RenderConstants.getVisibleWorldHalf(width, height) * 0.9f)
        }

        val pool = if (leafCandidates.isNotEmpty()) leafCandidates else fallbackCandidates
        if (pool.isEmpty()) return null
        pool.sortWith(compareBy<TreeRenderer.TreeData> { it.depthFactor }.thenBy { it.worldX })

        val chosen = pool[random.nextInt(pool.size)]
        val crownRadius = treeRenderer.crownRadiusRatio(chosen)
        val crownCenterY = treeRenderer.crownCenterYRatio(chosen)
        // Small deterministic scatter inside the lower-middle crown so consecutive leaves
        // detach from varied twigs on the canopy.
        val jitterAngle = random.nextFloat() * 2f * kotlin.math.PI.toFloat()
        val jitterDist = kotlin.math.sqrt(random.nextFloat().toDouble()).toFloat() * 0.65f
        val jitterWorldX = kotlin.math.cos(jitterAngle.toDouble()).toFloat() *
            jitterDist * crownRadius * RenderConstants.REFERENCE_HEIGHT
        val jitterY = kotlin.math.sin(jitterAngle.toDouble()).toFloat() * jitterDist * crownRadius * 0.6f + crownRadius * 0.25f

        return TreeCrownSpawn(
            worldX = chosen.worldX + jitterWorldX,
            yRatio = (crownCenterY + jitterY).coerceIn(0.05f, chosen.yRatio - 0.01f),
            depthFactor = chosen.depthFactor,
            crownRadiusRatio = crownRadius
        )
    }
    
    /**
     * Get full hill info (Y position and actual depthFactor) at given world-space X.
     * Finds the closest hill to the requested depth factor.
     * @param worldX World-space X position (0 = center)
     * @param requestedDepthFactor Approximate depth to find closest hill for
     * @return Pair of (Y ratio, actual hill depthFactor)
     */
    fun getHillInfoAtWorldX(worldX: Float, requestedDepthFactor: Float): Pair<Float, Float> {
        val closest = findClosestHill(requestedDepthFactor)
            ?: return Pair(0.85f, requestedDepthFactor)
        return Pair(getHillY(worldX, closest), closest.depthFactor)
    }

    /** Find the hill whose depthFactor is closest to [requestedDepthFactor]. Allocation-free (indexed). */
    private fun findClosestHill(requestedDepthFactor: Float): HillData? {
        val currentHills = hills
        if (currentHills.isEmpty()) return null
        var closestHill: HillData? = null
        var closestDistance = Float.MAX_VALUE
        var i = 0
        while (i < currentHills.size) {
            val hill = currentHills[i]
            val distance = kotlin.math.abs(hill.depthFactor - requestedDepthFactor)
            if (distance < closestDistance) {
                closestDistance = distance
                closestHill = hill
            }
            i++
        }
        return closestHill
    }

    /**
     * Get the sorted list of hill depth factors (back to front).
     * Used by RiverLayer to draw water segments at each terrain layer.
     */
    fun getHillDepthFactors(): List<Float> {
        return hills.map { it.depthFactor }.sorted()
    }

    override fun resize(w: Float, h: Float) {
        val oldW = width
        val oldH = height
        val sizeChanged = oldW != w || oldH != h
        width = w
        height = h

        if (!sizeChanged) return

        // Rebuild cached transform for current dimensions
        cachedTransform = WorldViewportTransform(w, h)
        hillGeometryDirty = true

        // Size change may produce smaller bitmaps — allow bake retry even after prior OOM.
        decorationCache.oomBlocked = false

        // Any geometry change invalidates cached gradients that embed old coordinates.
        cachedHillGradients.clear()
        cachedValleyMistGradients.clear()
        cachedHillGradientAmbientBucket = -1
        cachedHillGradientSnow = -1
        cachedHillGradientLightBucket = Int.MIN_VALUE

        // Always keep sub-renderer dimensions in sync
        treeRenderer.updateDimensions(w, h)
        bushRenderer.updateDimensions(w, h)

        val firstGenerate = lastGeneratedWidth <= 0f || lastGeneratedHeight <= 0f
        // Regenerate only when current generated coverage can no longer contain the
        // visible world range.  We add a preload margin on generation and require
        // the visible range to escape that margin before re-generating, preventing
        // per-frame thrash from tiny float-precision size changes.
        val requiredWorldHalf = RenderConstants.getVisibleWorldHalf(w, h)
        val needsWiderCoverage = requiredWorldHalf > generatedWorldHalf

        if (firstGenerate || needsWiderCoverage) {
            // Generate with preload margin so small subsequent changes don't retrigger
            generatedWorldHalf = requiredWorldHalf * 1.25f
            generateTerrain()
            lastGeneratedWidth = w
            lastGeneratedHeight = h
        }
    }

    override fun update(state: SimulationState, deltaTimeMs: Long) {
        // Animation state comes from SimulationState.timeSeconds
    }

    // Cached season to avoid repeated calls per-frame
    @Volatile private var cachedSeason: String = "summer"
    @Volatile private var cachedSeasonBlend: Float = 1f  // 1 = fully in cached season
    @Volatile private var cachedPrevSeason: String = "summer"
    private var dynamicSnowLevel: Float = 0f  // Snow from weather history (0-1)
    private var snowCover: Float = 0f  // Effective ground snow this frame (0-1)
    private var decorSnowVisibility: Float = 1f  // Flowers, leaves and mushrooms fade under snow
    private var dullness: Float = 0f  // Overcast light flattening (0-1), see SimulationState.weatherDullness
    private var decorLightLevel: Float = 1f
    private var night: Float = 0f  // RenderConstants.nightFactor of the current frame
    
    /**
     * Compute smooth weight (0-1) for a given season based on current transition state.
     * Returns 1.0 when fully in the target season, 0.0 when not in it at all,
     * and intermediate values during transitions into/out of the season.
     */
    private fun getSeasonWeight(season: String): Float {
        return VegetationUtil.getSeasonWeight(season, cachedSeason, cachedPrevSeason, cachedSeasonBlend)
    }

    /**
     * Bucket ambient color so gradient cache only refreshes on visible color steps,
     * not every frame during tiny time-of-day transitions.
     */
    private fun ambientColorBucket(color: Int): Int = ColorMath.ambientColorBucket(color)

    /**
     * Coarser ambient bucket (4 bits/channel, step 16) used ONLY to gate the expensive
     * decoration bitmap rebake (per-hill Bitmap.createBitmap + full decoration redraw).
     * Halves the number of dawn/dusk rebakes versus the fine gradient bucket, cutting
     * transition-time hitches. Hill gradients keep the fine bucket so sky/hill color
     * stays perfectly smooth; only tiny decoration tints step slightly coarser.
     */
    private fun decorationAmbientBucket(color: Int): Int {
        val r = ((color ushr 16) and 0xFF) shr 4
        val g = ((color ushr 8) and 0xFF) shr 4
        val b = (color and 0xFF) shr 4
        return (r shl 8) or (g shl 4) or b
    }

    /** Ensure reusable draw-entry buffer can hold this hill's interleaved items. */
    private fun ensureDrawEntryCapacity(required: Int) {
        if (required <= drawEntryBuffer.size) return

        var newSize = drawEntryBuffer.size
        while (newSize < required) {
            newSize = if (newSize < 512) newSize * 2 else newSize + 256
        }

        val old = drawEntryBuffer
        drawEntryBuffer = Array(newSize) { idx ->
            if (idx < old.size) old[idx] else DrawEntry()
        }
    }

    /** In-place insertion sort on the reusable draw-entry buffer by ascending Y. */
    private fun sortDrawEntriesByY(entryCount: Int) {
        var i = 1
        while (i < entryCount) {
            val current = drawEntryBuffer[i]
            var j = i - 1
            while (j >= 0 && drawEntryBuffer[j].y > current.y) {
                drawEntryBuffer[j + 1] = drawEntryBuffer[j]
                j--
            }
            drawEntryBuffer[j + 1] = current
            i++
        }
    }

    /**
     * Draw a tree using pre-computed parallax offsets for the hill layer.
     * All trees on the same hill share the same depth factor, so parallax
     * is computed once per hill layer and reused here. This avoids N
     * getOffsetForDepth() calls per hill (where N = tree count) with zero
     * visual cost — trees are close enough in depth that individual offsets
     * would differ by sub-pixel amounts.
     */
    private fun drawTreeInPlace(
        canvas: Canvas,
        tree: TreeRenderer.TreeData,
        state: SimulationState,
        hillPx: Float,
        hillPy: Float,
        ambientColor: Int,
        treeAutumnWeight: Float,
        haze: Float
    ) {
        canvas.withTranslation(hillPx, hillPy) {
            // Needle trees stay green year-round; only leaf trees get autumn colours
            val effectiveTreeColor = if (tree.treeType == TreeRenderer.TreeType.LEAF) {
                treeRenderer.autumnTreeColor(tree.dayColor, treeAutumnWeight, tree.index)
            } else {
                tree.dayColor
            }

            val treeColor = RenderConstants.sceneLight(effectiveTreeColor, ambientColor, haze, dullness, night)
            treeRenderer.drawTree(canvas, tree, state, tree.index, treeColor, haze)
        }
    }

    /**
     * Draw a bush using pre-computed parallax offsets for the hill layer.
     */
    private fun drawBushInPlace(
        canvas: Canvas,
        bush: BushRenderer.BushData,
        state: SimulationState,
        hillPx: Float,
        hillPy: Float,
        ambientColor: Int,
        haze: Float
    ) {
        canvas.withTranslation(hillPx, hillPy) {
            bushRenderer.drawBush(canvas, bush, state, ambientColor, haze)
        }
    }
    
    override fun draw(canvas: Canvas, state: SimulationState, parallaxCalculator: ParallaxCalculator) {
        if (width <= 0 || height <= 0) return

        renderStats.recordFrame()

        // Take local snapshots for thread-safe iteration
        val currentHills = hills
        val currentTreesByDepth = treeRenderer.treesByDepth

        if (hillGeometryDirty || hillPaths.size != currentHills.size) {
            buildHillGeometry(currentHills)
        }
        
        // Cache current season once per frame (avoid repeated lookups in loops)
        cachedSeason = state.currentSeason
        cachedPrevSeason = state.previousSeason
        cachedSeasonBlend = state.seasonTransitionProgress
        
        // Sync season state to renderers
        treeRenderer.cachedSeason = cachedSeason
        treeRenderer.cachedPrevSeason = cachedPrevSeason
        treeRenderer.cachedSeasonBlend = cachedSeasonBlend
        bushRenderer.cachedSeason = cachedSeason
        bushRenderer.cachedPrevSeason = cachedPrevSeason
        bushRenderer.cachedSeasonBlend = cachedSeasonBlend
        
        // Dynamic snow level: use weather history if available, else calendar-based
        dynamicSnowLevel = if (useWeatherSnow) {
            state.snowLevel
        } else {
            0f
        }
        treeRenderer.dynamicSnowLevel = dynamicSnowLevel
        snowCover = computeSnowCover()
        bushRenderer.snowCover = snowCover
        // Ground decorations disappear under a few centimetres of snow
        decorSnowVisibility = (1f - snowCover / 0.35f).coerceIn(0f, 1f)
        dullness = state.weatherDullness()
        bushRenderer.dullness = dullness
        treeRenderer.dullness = dullness
        decorLightLevel = state.getLightLevel()
        night = RenderConstants.nightFactor(decorLightLevel)
        bushRenderer.night = night
        treeRenderer.night = night
        
        // Get ambient color for current time of day (global tint system)
        val ambientColor = RenderConstants.getAmbientColor(
            state.timeOfDayHours, state.isNight, state.isDawn, state.isDusk,
            state.nightShadeStrength, state.sunriseHours, state.sunsetHours
        )
        // Share the frame-global ambient tint with the tree renderer so it is not
        // recomputed once per drawn tree (needle pinecones + leaf trunks/crowns).
        treeRenderer.cachedAmbientColor = ambientColor
        // Lazily rebake static decoration bitmaps when any relevant state changes.
        // This avoids per-frame individual drawing of flowers, mushrooms, and foliage.
        val ambientBkt = decorationAmbientBucket(ambientColor)
        val dullBucket = (dullness * 20f).toInt()
        val seasonBkt = currentSeasonBucket() or ((decorSnowVisibility * 20f).toInt() shl 20) or (dullBucket shl 25)
        // Mushroom shadows are baked in, so the bake must also refresh as the sun/moon moves.
        // Coarse buckets keep this from rebaking every frame while the light angle drifts.
        decorShadowDirX = state.shadowDirX
        decorShadowLengthFactor = state.shadowLengthFactor()
        decorShadowAlpha = if (state.treeShadowsEnabled) state.groundShadowAlpha() else 0
        // Non-negative bucket components only (shadowDirX is -1..1) so OR-packing them
        // into one Int can't corrupt neighbouring bits via sign extension.
        val dirBucket = ((decorShadowDirX + 1f) * 10f).toInt()
        val lengthBucket = (decorShadowLengthFactor * 8f).toInt()
        val alphaBucket = decorShadowAlpha / 8
        val shadowBkt = dirBucket or (lengthBucket shl 8) or (alphaBucket shl 16)
        val newBmpW = (width * (1f + 2f * DECOR_BITMAP_MARGIN)).toInt()
        if (decorationCache.needsRebake(newBmpW, height, currentHills.size, seasonBkt, ambientBkt, shadowBkt)) {
            bakeDecorationBitmaps(currentHills.toTypedArray(), ambientColor)
            decorationCache.markBaked(seasonBkt, ambientBkt, shadowBkt)
        }
        
        // Invalidate cached hill gradients only when bucketed ambient, snow, season or light angle changes.
        // This avoids rebuilding gradients on tiny per-frame color deltas.
        val ambientBucket = ambientColorBucket(ambientColor) or (dullBucket shl 16) or ((night * 10f).toInt() shl 21)
        val snowBucket = if (snowCover <= 0f) 0 else (snowCover * 40f).toInt().coerceAtLeast(1)
        hillLightBiasX = computeHillLightBias(state)
        val lightBucket = (hillLightBiasX * 40f).toInt()  // ~2.5% granularity
        val autumnWeightFrame = getSeasonWeight("autumn").coerceIn(0f, 1f)
        val leafCarpetBlend = if (fallenLeavesEnabled && fallenLeavesDensity > 25) {
            val densityFrac = (fallenLeavesDensity / 100f).coerceIn(0f, 1f)
            val carpetCoverage = ((densityFrac - 0.25f) / 0.75f).coerceIn(0f, 1f)
            (carpetCoverage * autumnWeightFrame * decorSnowVisibility).coerceIn(0f, 1f)
        } else {
            0f
        }
        val autumnGrassBucket = (if (autumnGrassEnabled) (autumnWeightFrame * autumnGrassIntensity * 0.4f).toInt() else 0) or
            ((leafCarpetBlend * 40f).toInt() shl 8)
        if (ambientBucket != cachedHillGradientAmbientBucket || snowBucket != cachedHillGradientSnow ||
            lightBucket != cachedHillGradientLightBucket || autumnGrassBucket != cachedHillGradientSeasonBucket) {
            cachedHillGradientAmbientBucket = ambientBucket
            cachedHillGradientSnow = snowBucket
            cachedHillGradientLightBucket = lightBucket
            cachedHillGradientSeasonBucket = autumnGrassBucket
            cachedHillGradients.clear()
            cachedValleyMistGradients.clear()
        }

        // Ridge shadows: geometry depends only on the light vector, opacity on shadow strength.
        hillShadowAlpha = if (state.mountainShadowsEnabled) {
            (90f * state.getEffectiveShadowStrength()).toInt().coerceIn(0, 90)
        } else {
            0
        }
        if (hillShadowAlpha > 0) {
            val dirBkt = ((state.lightDirX + 1f) * 16f).toInt()
            val elevBkt = (state.lightElevation01 * 16f).toInt()
            val shadowBandBucket = dirBkt or (elevBkt shl 8)
            if (shadowBandBucket != hillShadowBucket || hillShadowPaths.size != currentHills.size) {
                buildHillShadowBands(currentHills, state)
                hillShadowBucket = shadowBandBucket
            }
        }
        
        // Pre-compute autumn foliage weight once per frame (shared by all trees)
        val treeAutumnWeight = getSeasonWeight("autumn")
        val lightLevel = state.getLightLevel()

        // Draw Hills AND their Trees together, sorted by depth
        // This ensures trees on background hills are drawn before foreground hills
        // Within each hill layer: sort trees and animals by Y position (top to bottom = far to near)
        // Elements lower on screen (higher Y) are drawn later (appear in front)
        var index = 0
        while (index < currentHills.size) {
            val hill = currentHills[index]
            // Draw this hill layer
            val px = parallaxCalculator.getOffsetXForDepth(hill.depthFactor)
            val py = parallaxCalculator.getOffsetYForDepth(hill.depthFactor)
            canvas.save()
            canvas.translate(px, py)
            
            // Apply autumn brown tint at draw time for smooth season transitions
            var effectiveDayColor = hill.dayColor
            if (autumnGrassEnabled && autumnWeightFrame > 0f) {
                val autumnIntensity = autumnGrassIntensity / 100f * 0.5f * autumnWeightFrame
                effectiveDayColor = autumnColor(effectiveDayColor, autumnIntensity)
            }
            // High-density fallen leaves warm the hill base into a cohesive leaf-bed tone
            // before sceneLight() so distant hills keep atmospheric haze and vertical shading.
            if (leafCarpetBlend > 0.01f) {
                effectiveDayColor = RenderConstants.lerpColor(
                    effectiveDayColor, LEAF_BED_COLOR, leafCarpetBlend * 0.80f
                )
            }
            // A closed snow layer hides the grass almost completely
            if (snowCover > 0f) {
                val groundSnow = (snowCover * 1.6f).coerceAtMost(1f) * 0.85f
                effectiveDayColor = RenderConstants.lerpColor(effectiveDayColor, SNOW_GROUND_COLOR, groundSnow)
            }
            
            // Same aerial-perspective haze for the hill and everything standing on it
            val bandHaze = RenderConstants.bandHaze(
                RenderConstants.bandNearness(index, currentHills.size), lightLevel
            )
            val hillColor = RenderConstants.sceneLight(effectiveDayColor, ambientColor, bandHaze, dullness, night)
            val snowColor = RenderConstants.sceneLight(SNOW_COLOR, ambientColor, bandHaze, dullness, night)
            treeRenderer.snowColor = snowColor
            bushRenderer.snowColor = snowColor
            drawHill(canvas, index, hillColor, snowColor, ambientColor, bandHaze)
            
            canvas.restore()
            
            // Draw river/water at this depth layer (after hill fill)
            riverDrawer?.drawAtDepth(canvas, hill.depthFactor, index, currentHills.size)
            
            // Draw lake at its target depth layer (same z-ordering as river)
            lakeDrawer?.drawAtDepth(canvas, hill.depthFactor, index, currentHills.size)
            
            // Draw static decoration cache + dynamic frost for this hill.
            // Flowers, mushrooms, and foliage are pre-baked into per-hill Bitmaps to
            // avoid per-object draw calls every frame. Frost is drawn per-frame because
            // it follows the dynamic snow level which changes continuously.
            canvas.withTranslation(px, py) {
                val decorBitmap = decorationCache.bitmapAt(index)
                val hillTopY = decorationCache.topYAt(index)
                if (decorBitmap != null && !decorBitmap.isRecycled) {
                    // Bitmap was drawn with translate(width*MARGIN, -topY); undo both here.
                    // Qualified: inside this Canvas-receiver lambda a bare `width` would be Canvas.width.
                    canvas.drawBitmap(decorBitmap, -(this@TerrainLayer.width * DECOR_BITMAP_MARGIN), hillTopY, decorationBitmapPaint)
                    drawFrostOnly(canvas, index)
                } else {
                    // OOM fallback: draw per-object (slower but always correct)
                    drawSeasonalDecorations(canvas, index, hill, ambientColor)
                }
            }
            
            // Get trees and animals for this depth range
            val nextDepth = if (index + 1 < currentHills.size) {
                currentHills[index + 1].depthFactor
            } else {
                Float.MAX_VALUE
            }
            val hillTrees = currentTreesByDepth[hill.depthFactor] ?: emptyList()
            val hillBushes = bushRenderer.bushesByDepth[hill.depthFactor] ?: emptyList()

            // Ground shadows must stay on this hill's surface: the layer silhouette is in the
            // same canvas space as the per-item parallax translate, so it doubles as the clip.
            val hillSilhouette = hillPaths.getOrNull(index)
            treeRenderer.groundClipPath = hillSilhouette
            bushRenderer.groundClipPath = hillSilhouette
            
            // Get animals for this depth range (may be empty)
            val animals = groundEventDrawer?.getEventsInRange(hill.depthFactor, nextDepth) ?: emptyList()

            // Draw animals first so same-band trees and bushes render *over* them.
            // Without this, an animal whose feet sit slightly downhill of a tree would
            // sort in front of the trunk and appear to walk through it. Cross-band
            // ordering is unchanged (nearer bands draw later), so animals still appear
            // in front of more distant tree layers and behind nearer ones.
            var animalDrawIdx = 0
            while (animalDrawIdx < animals.size) {
                animals[animalDrawIdx].draw()
                animalDrawIdx++
            }

            // Fast path: trees only, already Y-sorted during generation.
            // Parallax offset is shared for all items on this hill layer.
            if (hillBushes.isEmpty()) {
                var treeIdx = 0
                while (treeIdx < hillTrees.size) {
                    drawTreeInPlace(
                        canvas,
                        hillTrees[treeIdx],
                        state,
                        px,
                        py,
                        ambientColor,
                        treeAutumnWeight,
                        bandHaze
                    )
                    treeIdx++
                }
            } else {
                // Merge trees and bushes into reusable draw-entry buffer (Y-sorted).
                val totalItems = hillTrees.size + hillBushes.size
                ensureDrawEntryCapacity(totalItems)

                var entryCount = 0

                var treeIdx = 0
                while (treeIdx < hillTrees.size) {
                    val entry = drawEntryBuffer[entryCount]
                    entry.y = hillTrees[treeIdx].yRatio
                    entry.kind = DRAW_KIND_TREE
                    entry.index = treeIdx
                    entryCount++
                    treeIdx++
                }

                var bushIdx = 0
                while (bushIdx < hillBushes.size) {
                    val entry = drawEntryBuffer[entryCount]
                    entry.y = hillBushes[bushIdx].yRatio
                    entry.kind = DRAW_KIND_BUSH
                    entry.index = bushIdx
                    entryCount++
                    bushIdx++
                }

                // Sort by Y (lower Y = further away, drawn first; higher Y = closer, drawn last)
                sortDrawEntriesByY(entryCount)

                // Draw in sorted order without allocating lambdas/temporary lists.
                var drawIdx = 0
                while (drawIdx < entryCount) {
                    val entry = drawEntryBuffer[drawIdx]
                    when (entry.kind) {
                        DRAW_KIND_TREE -> drawTreeInPlace(
                            canvas,
                            hillTrees[entry.index],
                            state,
                            px,
                            py,
                            ambientColor,
                            treeAutumnWeight,
                            bandHaze
                        )

                        else -> drawBushInPlace(
                            canvas,
                            hillBushes[entry.index],
                            state,
                            px,
                            py,
                            ambientColor,
                            bandHaze
                        )
                    }
                    drawIdx++
                }
            }

            // Subtle inter-band valley mist behind closer hills (cached LinearGradient, 1 drawRect)
            val hillNearness = RenderConstants.bandNearness(index, currentHills.size)
            if (index < currentHills.size - 1 && hillNearness < 0.72f) {
                val mistTopY = hillMinYs.getOrElse(index) { height }
                val mistHeight = height * 0.14f
                val mistFade = (1f - hillNearness / 0.72f).coerceIn(0f, 1f)
                val dawnDuskBoost = if (state.isDawn || state.isDusk) 1.35f else 1f
                val humidityBoost = 1f + ((state.humidity - 0.55f).coerceAtLeast(0f) * 0.8f) + dullness * 0.35f
                val nightScale = 1f - night * 0.55f
                val mistAlpha = (24f * mistFade * dawnDuskBoost * humidityBoost * nightScale).toInt().coerceIn(0, 52)
                if (mistAlpha > 2) {
                    val mistGrad = cachedValleyMistGradients.getOrPut(index) {
                        val mistColor = Color.argb(
                            mistAlpha,
                            Color.red(ambientColor),
                            Color.green(ambientColor),
                            Color.blue(ambientColor)
                        )
                        LinearGradient(
                            0f, mistTopY,
                            0f, mistTopY + mistHeight,
                            intArrayOf(Color.TRANSPARENT, mistColor, Color.TRANSPARENT),
                            floatArrayOf(0f, 0.55f, 1f),
                            Shader.TileMode.CLAMP
                        )
                    }
                    valleyMistPaint.shader = mistGrad
                    canvas.withTranslation(0f, py) {
                        canvas.drawRect(0f, mistTopY, this@TerrainLayer.width, mistTopY + mistHeight, valleyMistPaint)
                    }
                    valleyMistPaint.shader = null
                }
            }

            index++
        }

        treeRenderer.groundClipPath = null
        bushRenderer.groundClipPath = null
    }
    
    /**
     * Rebuild the cached per-hill fill paths, min-Y values and frost contours.
     * Only depends on screen size, the world transform and the hill noise parameters,
     * so it runs on resize/regeneration rather than per frame.
     */
    private fun buildHillGeometry(currentHills: List<HillData>) {
        hillGeometryDirty = false
        // Hill gradients are built from minY/bottomY, so they must not outlive the geometry.
        cachedHillGradients.clear()
        cachedValleyMistGradients.clear()
        cachedHillGradientAmbientBucket = -1
        cachedHillGradientSnow = -1
        cachedHillGradientLightBucket = Int.MIN_VALUE
        if (currentHills.isEmpty() || width <= 0f || height <= 0f) {
            hillPaths = emptyArray()
            hillMinYs = FloatArray(0)
            frostPaths = emptyArray()
            return
        }

        Trace.beginSection("WeatherWall.GeometryBuild")
        try {
            val transform = cachedTransform
            val parallaxMargin = height * 0.3f
            val padding = height * 0.45f + width * 0.1f  // parallax + edge padding
            val startX = -padding
            val endX = width + padding
            // Number of line segments: ~3px per step for smooth curves
            val numSteps = ((endX - startX) / 3f).toInt().coerceIn(80, 800)
            val stepX = (endX - startX) / numSteps
            val bottomY = height + parallaxMargin

            val paths = arrayOfNulls<Path>(currentHills.size)
            val contours = arrayOfNulls<Path>(currentHills.size)
            val minYs = FloatArray(currentHills.size)

            for (h in currentHills.indices) {
                val hill = currentHills[h]
                val fill = Path()
                val contour = Path()
                var minY = bottomY

                fill.moveTo(startX, bottomY)
                for (i in 0..numSteps) {
                    val screenX = startX + i * stepX
                    // Convert screen X to world-space X (inverse of zoom transform)
                    val worldX = (screenX - transform.centerX) / transform.heightScale
                    val y = getHillY(worldX, hill) * height
                    if (y < minY) minY = y
                    fill.lineTo(screenX, y)
                    if (i == 0) contour.moveTo(screenX, y) else contour.lineTo(screenX, y)
                }
                fill.lineTo(endX, bottomY)
                fill.close()

                paths[h] = fill
                contours[h] = contour
                minYs[h] = minY
            }

            hillPaths = paths
            frostPaths = contours
            hillMinYs = minYs
            hillShadowBucket = Int.MIN_VALUE
            renderStats.recordHillGeometryBuild(currentHills.size)
        } finally {
            Trace.endSection()
        }
    }

    /**
     * Rebuild the per-hill ridge-shadow bands for the current light direction.
     *
     * Each hill layer is a 1-D height field, so a point on the surface is in shadow when the
     * ray toward the light passes *below* the terrain further along. The result is drawn as a
     * strip hugging the surface whose depth scales with how deeply that ray is buried, which
     * reads as a soft shadow thrown down the slope facing away from the sun. Purely a function
     * of the hill noise and the light vector, so it is cached per light bucket.
     */
    private fun buildHillShadowBands(currentHills: List<HillData>, state: SimulationState) {
        if (currentHills.isEmpty() || width <= 0f || height <= 0f) {
            hillShadowPaths = emptyArray()
            return
        }

        Trace.beginSection("WeatherWall.HillShadowBuild")
        try {
            val transform = cachedTransform
            val padding = height * 0.45f + width * 0.1f
            val startX = -padding
            val endX = width + padding
            val numSteps = ((endX - startX) / 6f).toInt().coerceIn(60, 400)
            val stepX = (endX - startX) / numSteps

            // Unit vector toward the light is (lightDirX, -lightElevation01); march it out to rayLen.
            val rayLen = height * HILL_SHADOW_RAY_LENGTH
            val rayDx = state.lightDirX * rayLen / transform.heightScale
            val rayRise = state.lightElevation01 * rayLen
            val softness = (height * 0.005f).coerceAtLeast(1f)
            val maxDepth = height * HILL_SHADOW_MAX_DEPTH

            val surfaceYs = FloatArray(numSteps + 1)
            val depths = FloatArray(numSteps + 1)
            val paths = arrayOfNulls<Path>(currentHills.size)

            for (h in currentHills.indices) {
                val hill = currentHills[h]
                var anyShadow = false
                for (i in 0..numSteps) {
                    val screenX = startX + i * stepX
                    val worldX = (screenX - transform.centerX) / transform.heightScale
                    val y0 = getHillY(worldX, hill) * height
                    surfaceYs[i] = y0
                    var buried = 0f
                    for (s in 1..HILL_SHADOW_RAY_SAMPLES) {
                        val t = s.toFloat() / HILL_SHADOW_RAY_SAMPLES
                        val sampleY = getHillY(worldX + rayDx * t, hill) * height
                        // Ray height at this step minus terrain height: positive = inside the hill.
                        val d = (y0 - rayRise * t) - sampleY
                        if (d > buried) buried = d
                    }
                    val occlusion = (buried / softness).coerceIn(0f, 1f)
                    depths[i] = maxDepth * occlusion
                    if (occlusion > 0f) anyShadow = true
                }

                if (!anyShadow) {
                    paths[h] = null
                } else {
                    val band = Path()
                    band.moveTo(startX, surfaceYs[0])
                    for (i in 1..numSteps) band.lineTo(startX + i * stepX, surfaceYs[i])
                    for (i in numSteps downTo 0) {
                        band.lineTo(startX + i * stepX, surfaceYs[i] + depths[i])
                    }
                    band.close()
                    paths[h] = band
                }
            }

            hillShadowPaths = paths
        } finally {
            Trace.endSection()
        }
    }

    /**
     * Horizontal bias of the hill shading toward the light, using the same elevation model as
     * [MountainLayer]. Zero at noon and when shadows are disabled, strongest at low sun angles.
     */
    private fun computeHillLightBias(state: SimulationState): Float {
        if (!state.shadowsEnabled) return 0f
        return state.lightDirX * (1f - state.lightElevation01) * state.getEffectiveShadowStrength()
    }

    /**
     * Snow lying on the ground (0-1): weather history when enabled, otherwise the calendar
     * winter coverage blended with the season transition.
     */
    private fun computeSnowCover(): Float {
        if (useWeatherSnow) return if (dynamicSnowLevel > 0.005f) dynamicSnowLevel.coerceIn(0f, 1f) else 0f
        if (!winterSnowEnabled) return 0f
        val seasonWeight = when {
            cachedSeason == "winter" && cachedPrevSeason != "winter" -> cachedSeasonBlend
            cachedSeason == "winter" -> 1f
            cachedPrevSeason == "winter" && cachedSeasonBlend < 1f -> 1f - cachedSeasonBlend
            else -> 0f
        }
        return (winterSnowCoverage / 100f * seasonWeight).coerceIn(0f, 1f)
    }

    private fun drawHill(
        canvas: Canvas,
        hillIndex: Int,
        hillColor: Int,
        snowColor: Int,
        ambientColor: Int,
        bandHaze: Float
    ) {
        val path = hillPaths.getOrNull(hillIndex) ?: return
        val bottomY = height + height * 0.3f
        val minY = hillMinYs.getOrElse(hillIndex) { bottomY }
        
        val applySnow = snowCover > 0f
        
        // Apply linear gradient from top to bottom (cached to avoid per-frame allocation).
        // Snow depth follows hill elevation vertically across the whole width; bare hills
        // lean their shading axis symmetrically around screen center toward the sun/moon.
        val centerX = width * 0.5f
        val lightShiftX = width * 0.5f * hillLightBiasX
        val gradientKey = hillIndex * 2 + (if (applySnow) 1 else 0)
        val gradient = cachedHillGradients.getOrPut(gradientKey) {
            if (applySnow) {
                // Snow cap reaches further down the slope as the snow gets deeper
                val snowDepth = (0.02f + snowCover * 0.88f).coerceAtMost(0.9f)
                val snowTransition = Color.rgb(
                    (Color.red(hillColor) + Color.red(snowColor)) / 2,
                    (Color.green(hillColor) + Color.green(snowColor)) / 2, 
                    (Color.blue(hillColor) + Color.blue(snowColor)) / 2
                )
                
                LinearGradient(
                    centerX, minY,
                    centerX, bottomY,
                    intArrayOf(
                        snowColor,
                        snowTransition,
                        hillColor,
                        darkenColor(hillColor, 0.7f)
                    ),
                    floatArrayOf(0f, snowDepth * 0.4f, snowDepth, 1f),
                    Shader.TileMode.CLAMP
                )
            } else {
                LinearGradient(
                    centerX + lightShiftX, minY,
                    centerX - lightShiftX, bottomY,
                    hillColor,
                    darkenColor(hillColor, 0.7f),
                    Shader.TileMode.CLAMP
                )
            }
        }
        hillPaint.shader = gradient
        
        canvas.drawPath(path, hillPaint)
        
        // Clear shader after drawing
        hillPaint.shader = null

        // Fine grass strokes on the near bands; smooth snow hides them
        val grassAlpha = (GRASS_TEXTURE_ALPHA * (RenderConstants.bandNearness(hillIndex, hillPaths.size) - 0.4f) / 0.6f *
            (1f - snowCover * 1.5f)).toInt()
        if (grassAlpha > 2) {
            val paint = grassTexturePaint()
            paint.alpha = grassAlpha.coerceAtMost(255)
            canvas.drawPath(path, paint)
        }

        // Translucent painterly autumn leaf-litter texture on near-to-mid hills;
        // distant hills stay smooth so atmospheric depth and hill separation remain crisp.
        if (fallenLeavesEnabled && fallenLeavesDensity > 25) {
            val nearness = RenderConstants.bandNearness(hillIndex, hillPaths.size)
            val depthFactor = ((nearness - 0.30f) / 0.70f).coerceIn(0f, 1f)
            val autumnWeight = getSeasonWeight("autumn")
            val leafAlpha = autumnWeight.coerceIn(0f, 1f) * decorSnowVisibility * depthFactor
            if (leafAlpha > 0.01f) {
                val densityFrac = (fallenLeavesDensity / 100f).coerceIn(0f, 1f)
                val carpetCoverage = ((densityFrac - 0.25f) / 0.75f).coerceIn(0f, 1f)
                val carpetAlpha = (145f * carpetCoverage * leafAlpha).toInt().coerceIn(0, 255)
                if (carpetAlpha > 2) {
                    val carpetPaint = getLeafCarpetPaint()
                    val tileScale = (height / RenderConstants.REFERENCE_HEIGHT).coerceAtLeast(0.5f) *
                        (0.75f + 0.50f * nearness)
                    leafCarpetMatrix.setScale(tileScale, tileScale)
                    leafCarpetMatrix.postTranslate((hillIndex * 73f) % LEAF_CARPET_TILE, 0f)
                    carpetPaint.shader.setLocalMatrix(leafCarpetMatrix)
                    val nightDim = 0.45f + 0.55f * ((decorLightLevel - 0.15f) / 0.85f).coerceIn(0f, 1f)
                    val decorNight = RenderConstants.nightFactor(decorLightLevel)
                    val decorHaze = maxOf(0.15f, bandHaze)
                    val mulTint = ColorMath.darkenColor(
                        RenderConstants.sceneLight(Color.WHITE, ambientColor, decorHaze, dullness, decorNight),
                        nightDim
                    )
                    carpetPaint.colorFilter = android.graphics.LightingColorFilter(mulTint, 0)
                    carpetPaint.alpha = carpetAlpha
                    canvas.drawPath(path, carpetPaint)
                    carpetPaint.colorFilter = null
                    carpetPaint.alpha = 255
                }
            }
        }

        // White on white: a shaded rim keeps snowy bands apart from the ones behind them
        if (snowCover > 0.05f) {
            val ridge = frostPaths.getOrNull(hillIndex)
            if (ridge != null) {
                snowRidgePaint.color = RenderConstants.lerpColor(snowColor, SNOW_SHADE_COLOR, 0.5f)
                snowRidgePaint.alpha = (110f * (snowCover * 2.5f).coerceAtMost(1f)).toInt()
                snowRidgePaint.strokeWidth = height * 0.002f
                canvas.drawPath(ridge, snowRidgePaint)
            }
        }

        // Ridge self-shadow: soft band down every slope facing away from the light.
        if (hillShadowAlpha > 0) {
            val band = hillShadowPaths.getOrNull(hillIndex)
            if (band != null) {
                canvas.withClip(path) {
                    hillShadowPaint.color = Color.BLACK
                    hillShadowPaint.alpha = hillShadowAlpha
                    canvas.drawPath(band, hillShadowPaint)
                }
            }
        }
    }
    
    private fun drawSeasonalDecorations(canvas: Canvas, hillIndex: Int, hill: HillData, ambientColor: Int) {
        drawStaticDecorationsOnCanvas(canvas, hillIndex, hill, ambientColor)
        drawFrostOnly(canvas, hillIndex)
    }

    private fun drawStaticDecorationsOnCanvas(canvas: Canvas, hillIndex: Int, hill: HillData, ambientColor: Int) {
        val transform = cachedTransform
        // Viewport culling bounds: skip decorations whose screen X is far offscreen.
        // Use a generous margin to avoid popping at edges with parallax shift.
        val cullLeft = -width * 0.15f
        val cullRight = width * 1.15f
        
        // Compute season weights for gradual visibility control
        val springWeight = getSeasonWeight("spring")
        val summerWeight = getSeasonWeight("summer")
        val autumnWeight = getSeasonWeight("autumn")
        // Same distance and night tint as the hill, so small bright details don't glow at night
        val decorHaze = maxOf(
            0.15f, RenderConstants.bandHaze(RenderConstants.bandNearness(hillIndex, hills.size), decorLightLevel)
        )
        // Small saturated details need extra darkening at night or they glow against the dark hills
        val nightDim = 0.45f + 0.55f * ((decorLightLevel - 0.15f) / 0.85f).coerceIn(0f, 1f)
        val decorNight = RenderConstants.nightFactor(decorLightLevel)
        fun decorColor(base: Int, haze: Float): Int = ColorMath.darkenColor(
            RenderConstants.sceneLight(base, ambientColor, haze, dullness, decorNight), nightDim
        )
        
        // Flowers: visible in spring + summer, fade out in autumn
        val flowerAlpha = (springWeight + summerWeight).coerceIn(0f, 1f) * decorSnowVisibility
        if (flowerAlpha > 0.01f) {
            val tuftColor = decorColor(Color.rgb(34, 62, 34), decorHaze)
            flowersByHill[hillIndex]?.let { flowers ->
            for (flower in flowers) {
                val x = transform.worldToScreenX(flower.worldX)
                if (x < cullLeft || x > cullRight) continue
                
                // Get hill Y at flower position using world-space coordinate directly
                val yRatio = getHillY(flower.worldX, hill)
                val y = yRatio * height + flower.yOffset * height
                
                // Scale flower size by height for consistent proportions
                val flowerRadius = flower.size * height * (0.5f + flowerAlpha * 0.5f)  // Grow as they appear
                // Subtle foliage nest beneath the blossom so it grows out of the grass instead of sitting on top
                flowerPaint.color = tuftColor
                flowerPaint.alpha = (75f * flowerAlpha).toInt().coerceIn(0, 255)
                canvas.drawOval(
                    x - flowerRadius * 1.45f, y - flowerRadius * 0.2f,
                    x + flowerRadius * 1.45f, y + flowerRadius * 1.15f,
                    flowerPaint
                )

                // Blend flower color with ambient for time-of-day consistency
                val blendedColor = decorColor(flower.color, decorHaze)
                flowerPaint.color = blendedColor
                flowerPaint.alpha = (Color.alpha(blendedColor) * flowerAlpha * 0.80f).toInt().coerceIn(0, 255)
                canvas.drawCircle(x, y, flowerRadius, flowerPaint)
            }
            flowerPaint.alpha = 255
        }
        }
        
        // Fallen leaves: autumn only; the season blend fades them out as winter arrives.
        // Clipped to the hill silhouette so leaves printed onto the hill never float above the ridge.
        val leafAlpha = autumnWeight.coerceIn(0f, 1f) * decorSnowVisibility
        if (leafAlpha > 0.01f && fallenLeavesEnabled) {
            val clipPath = hillPaths.getOrNull(hillIndex)
            val hillSoilTint = decorColor(LEAF_BED_COLOR, decorHaze)
            fallenLeavesByHill[hillIndex]?.let { leaves ->
                if (leaves.isNotEmpty()) {
                    val drawLeaves = {
                        for (leaf in leaves) {
                            val x = transform.worldToScreenX(leaf.worldX)
                            if (x < cullLeft || x > cullRight) continue

                            val yRatio = getHillY(leaf.worldX, hill)
                            val y = yRatio * height + leaf.yOffset * height

                            // Blend gently toward the earthy leaf bed and draw as soft translucent
                            // ground flecks so scattered leaves settle organically instead of sharp confetti
                            val blendedColor = RenderConstants.lerpColor(
                                decorColor(leaf.color, decorHaze), hillSoilTint, 0.25f
                            )
                            val leafSize = leaf.size * height
                            val leafHalfW = leafSize * 0.56f

                            // Soft ground dapple underneath
                            leafPaint.color = blendedColor
                            leafPaint.alpha = (Color.alpha(blendedColor) * leafAlpha * 0.22f).toInt().coerceIn(0, 255)
                            canvas.save()
                            canvas.translate(x, y)
                            canvas.rotate(leaf.rotation)
                            canvas.drawOval(-leafSize * 1.45f, -leafHalfW * 1.35f, leafSize * 1.45f, leafHalfW * 1.35f, leafPaint)

                            // Soft leaf fleck
                            leafPaint.alpha = (Color.alpha(blendedColor) * leafAlpha * 0.58f).toInt().coerceIn(0, 255)
                            canvas.drawOval(-leafSize, -leafHalfW, leafSize, leafHalfW, leafPaint)
                            canvas.restore()
                        }
                        leafPaint.alpha = 255
                    }
                    if (clipPath != null) {
                        canvas.withClip(clipPath) { drawLeaves() }
                    } else {
                        drawLeaves()
                    }
                }
            }
        }
        
        // Mushrooms: visible in summer + autumn
        val mushroomAlpha = (summerWeight + autumnWeight).coerceIn(0f, 1f) * decorSnowVisibility
        if (mushroomAlpha > 0.01f) {
        mushroomsByHill[hillIndex]?.let { mushrooms ->
            for (mushroom in mushrooms) {
                val x = transform.worldToScreenX(mushroom.worldX)
                if (x < cullLeft || x > cullRight) continue
                
                val yRatio = getHillY(mushroom.worldX, hill)
                val y = yRatio * height + mushroom.yOffset * height
                
                val size = mushroom.size * height * (0.5f + mushroomAlpha * 0.5f)  // Grow as they appear
                
                // Ground shadow first, using the same shared light model as trees/bushes so
                // mushrooms don't look lit from a different direction than everything else.
                if (decorShadowAlpha > 0) {
                    GroundShadow.drawRaw(
                        canvas, mushroomShadowPaint, x, y, size * 1.3f, size * 0.6f,
                        decorShadowDirX, decorShadowLengthFactor,
                        (decorShadowAlpha * mushroomAlpha).toInt(),
                        0f, hillPaths.getOrNull(hillIndex)
                    )
                }
                
                // Stem (soft muted beige)
                val stemColor = decorColor(Color.rgb(205, 190, 165), decorHaze + 0.05f)
                mushroomPaint.color = stemColor
                mushroomPaint.alpha = (Color.alpha(stemColor) * mushroomAlpha * 0.88f).toInt().coerceIn(0, 255)
                canvas.drawRect(x - size * 0.2f, y - size * 0.8f, x + size * 0.2f, y, mushroomPaint)
                
                // Cap (colored dome)
                val capColor = decorColor(mushroom.capColor, decorHaze)
                mushroomCapPaint.color = capColor
                mushroomCapPaint.alpha = (Color.alpha(capColor) * mushroomAlpha * 0.88f).toInt().coerceIn(0, 255)
                canvas.drawOval(x - size * 0.6f, y - size * 1.3f, x + size * 0.6f, y - size * 0.5f, mushroomCapPaint)
            }
            mushroomPaint.alpha = 255
            mushroomCapPaint.alpha = 255
        }
        }
    }

    private fun drawFrostOnly(canvas: Canvas, hillIndex: Int) {
        if (!frostEnabled) return
        val contour = frostPaths.getOrNull(hillIndex) ?: return

        // Frost: visible in winter (already uses smooth blending via getSeasonWeight)
        val frostWeight = if (useWeatherSnow && dynamicSnowLevel > 0.2f) {
            dynamicSnowLevel.coerceIn(0f, 1f)
        } else {
            getSeasonWeight("winter")
        }
        if (frostWeight <= 0.05f) return

        val frostAlpha = if (useWeatherSnow && dynamicSnowLevel > 0.2f) {
            (dynamicSnowLevel * 40).toInt().coerceIn(0, 35)
        } else {
            (25 * frostWeight).toInt()
        }
        if (frostAlpha <= 3) return

        frostPaint.color = Color.argb(frostAlpha, 220, 230, 255)
        canvas.drawPath(contour, frostPaint)
    }

    /**
     * Bucketizes season weights for cache invalidation (5% steps = 20 buckets per season).
     * Packs all four season weights into one Int so a single comparison detects changes.
     */
    private fun currentSeasonBucket(): Int {
        val sp = (getSeasonWeight("spring") * 20).toInt()
        val su = (getSeasonWeight("summer") * 20).toInt()
        val au = (getSeasonWeight("autumn") * 20).toInt()
        val wi = (getSeasonWeight("winter") * 20).toInt()
        return sp or (su shl 5) or (au shl 10) or (wi shl 15)
    }

    override fun releaseCaches() {
        decorationCache.release()
    }

    override fun resumeCaching() {
        decorationCache.resume()
    }

    /**
     * Bakes static decorations (flowers, mushrooms, foliage) for every hill into
     * per-hill Bitmaps. Called lazily from draw() when [decorationCache] reports
     * that a rebake is needed.
     *
     * Each bitmap covers screen width * (1 + 2 * DECOR_BITMAP_MARGIN) horizontally
     * to absorb ±DECOR_BITMAP_MARGIN parallax headroom, and vertically spans the hill's
     * decoration band ([decorBandTopRatio]..[decorBandBottomRatio]).
     *
     * Ambient tint and season weights are baked into pixel colors at generation time.
     * On OOM the bitmap slot is left null and the hill falls back to per-object drawing.
     */
    private fun bakeDecorationBitmaps(hills: Array<HillData>, ambientColor: Int) {
        Trace.beginSection("WeatherWall.DecorationBake")
        try {
            bakeDecorationBitmapsInner(hills, ambientColor)
        } finally {
            Trace.endSection()
        }
    }

    private fun bakeDecorationBitmapsInner(hills: Array<HillData>, ambientColor: Int) {
        val bmpW = ((width * (1f + 2f * DECOR_BITMAP_MARGIN)).toInt()).coerceAtLeast(1)
        val newBitmaps = arrayOfNulls<Bitmap>(hills.size)
        val newTopYs = FloatArray(hills.size)
        var anyOom = false

        for (i in hills.indices) {
            val topRatio = decorBandTopRatio.getOrElse(i) { 0f }
            val bottomRatio = decorBandBottomRatio.getOrElse(i) { 0f }
            val topY = (topRatio * height).coerceIn(0f, height)
            val bottomY = (bottomRatio * height).coerceIn(topY, height)
            newTopYs[i] = topY
            val bmpH = (bottomY - topY).toInt()
            if (bmpH < 1) {
                newBitmaps[i] = null
                continue
            }
            try {
                val bmp = createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                val bmpCanvas = android.graphics.Canvas(bmp)
                // Map screen coordinates into bitmap space:
                // screen (x, y) → bitmap (x + width*MARGIN, y - topY)
                bmpCanvas.translate(width * DECOR_BITMAP_MARGIN, -topY)
                drawStaticDecorationsOnCanvas(bmpCanvas, i, hills[i], ambientColor)
                newBitmaps[i] = bmp
            } catch (e: OutOfMemoryError) {
                android.util.Log.w("TerrainLayer",
                    "OOM creating decoration bitmap for hill $i (${bmpW}x${bmpH}), " +
                    "falling back to per-object draw")
                newBitmaps[i] = null
                anyOom = true
            }
        }

        if (anyOom) {
            // Suppress retries on season/ambient changes until settings or size changes.
            decorationCache.oomBlocked = true
        }
        decorationCache.publish(newBitmaps, newTopYs, bmpW, height)

        val totalBytes = newBitmaps.sumOf { bmp ->
            if (bmp == null) 0L else bmp.width.toLong() * bmp.height * 4L
        }
        renderStats.recordDecorationBake(newBitmaps.count { it != null })
        renderStats.recordDecorationBytes(totalBytes)
        android.util.Log.d("TerrainLayer",
            "Baked decoration bitmaps: ${hills.size} hills, W=${bmpW}px " +
            "(~${totalBytes / 1024L / 1024L}MB total)")
    }

    override fun reloadSettings(settings: SimulationSettings) {
        
        // Track previous structural values to detect changes
        val prevSeed = randomSeed
        val prevHillCount = hillCount
        val prevStartY = hillStartY
        val prevEndY = hillEndY
        val prevRoughness = hillRoughness
        val prevAmplitude = hillAmplitude
        val prevFrequency = hillFrequency
        val prevDistance = hillDistance
        val prevSpread = hillDepthSpread

        // Track previous decoration settings for change detection
        val prevFlowersEnabled = springFlowersEnabled
        val prevFlowerDensity = springFlowerDensity
        val prevFlowerSpread = springFlowerSpread
        val prevAutumnGrassEnabled = autumnGrassEnabled
        val prevAutumnGrassIntensity = autumnGrassIntensity
        val prevSnowEnabled = winterSnowEnabled
        val prevSnowCoverage = winterSnowCoverage
        val prevUseWeatherSnow = useWeatherSnow
        val prevLeavesEnabled = fallenLeavesEnabled
        val prevLeavesDensity = fallenLeavesDensity
        val prevMushroomsEnabled = mushroomsEnabled
        val prevMushroomDensity = mushroomDensity
        val prevFrostEnabled = frostEnabled
        val prevFlowerCluster = flowerClusterEnabled
        val prevFlowerClusterDensity = flowerClusterDensity
        val prevFlowerClusterRadius = flowerClusterRadius
        val prevFlowerClusterMinCount = flowerClusterMinCount
        val prevFlowerClusterMaxCount = flowerClusterMaxCount
        val prevFlowerClusterFalloff = flowerClusterFalloff
        val prevFlowerClusterNoise = flowerClusterNoise
        val prevMushroomCluster = mushroomClusterEnabled
        val prevMushroomClusterDensity = mushroomClusterDensity
        val prevMushroomClusterRadius = mushroomClusterRadius
        val prevMushroomClusterMinCount = mushroomClusterMinCount
        val prevMushroomClusterMaxCount = mushroomClusterMaxCount
        val prevMushroomClusterFalloff = mushroomClusterFalloff
        val prevMushroomClusterNoise = mushroomClusterNoise
        val prevFoliageBias = foliageUnderTreeBias
        val prevFoliageMatchingBias = foliageMatchingTreeBias
        val prevFoliageWindStrength = foliageWindScatterStrength
        val prevFoliageWindDir = foliageWindDirection
        val prevFoliageRandomScatter = foliageRandomScatter
        
        // Random seed for consistent placement
        randomSeed = settings.getInt("pref_random_seed", PreferenceDefaults.RANDOM_SEED)
        
        hillCount = settings.getInt("pref_hill_count", PreferenceDefaults.HILL_COUNT)  // range 0-20
        
        hillStartY = settings.getInt("pref_hill_lower_start", PreferenceDefaults.HILL_LOWER_START) / 100f
        // Hills extend below screen (1.0 = bottom edge, >1.0 = below screen)
        // This allows parallax movement to reveal more terrain
        hillEndY = settings.getInt("pref_hill_upper_end", PreferenceDefaults.HILL_UPPER_END) / 100f
        
        // Hill roughness: controls sine wave detail (0-200 -> 0.0-2.0)
        val roughVal = settings.getInt("pref_hill_roughness", PreferenceDefaults.HILL_ROUGHNESS)
        hillRoughness = roughVal / 100f
        
        // Hill amplitude: controls hill vertical height (0-1000)
        // 0 = flat, 100 = normal (1.0), 1000 = extreme (10.0)
        val ampVal = settings.getInt("pref_hill_amplitude", PreferenceDefaults.HILL_AMPLITUDE)
        hillAmplitude = ampVal / 100f  // 0 -> 0.0, 100 -> 1.0, 1000 -> 10.0
        
        // Hill frequency: controls how many hills visible per layer (0-1000 -> 0.0-10.0)
        val freqVal = settings.getInt("pref_hill_frequency", PreferenceDefaults.HILL_FREQUENCY)
        hillFrequency = freqVal / 100f
        
        // Hill distance: pushes hills away from camera (0=at camera, 100=near mountains)
        val distVal = settings.getInt("pref_hill_distance", PreferenceDefaults.HILL_DISTANCE)
        hillDistance = distVal / 100f
        
        // Hill depth spread: controls z-axis spread (0=flat layer, 100=deep range)
        val spreadVal = settings.getInt("pref_hill_depth_spread", PreferenceDefaults.HILL_DEPTH_SPREAD)
        hillDepthSpread = spreadVal / 100f
        
        springFlowersEnabled = settings.getBoolean("pref_spring_flowers", PreferenceDefaults.SPRING_FLOWERS_ENABLED)
        springFlowerDensity = settings.getInt("pref_spring_flower_density", PreferenceDefaults.SPRING_FLOWER_DENSITY)
        springFlowerSpread = settings.getInt("pref_spring_flower_spread", PreferenceDefaults.SPRING_FLOWER_SPREAD) / 100f
        autumnGrassEnabled = settings.getBoolean("pref_autumn_grass", PreferenceDefaults.AUTUMN_GRASS_ENABLED)
        autumnGrassIntensity = settings.getInt("pref_autumn_grass_intensity", PreferenceDefaults.AUTUMN_GRASS_INTENSITY)
        winterSnowEnabled = settings.getBoolean("pref_winter_snow_hills", PreferenceDefaults.WINTER_SNOW_HILLS_ENABLED)
        winterSnowCoverage = settings.getInt("pref_winter_snow_coverage", PreferenceDefaults.WINTER_SNOW_COVERAGE)
        useWeatherSnow = settings.getBoolean("pref_weather_snow_enabled", PreferenceDefaults.WEATHER_SNOW_ENABLED)
        
        // Seasonal decoration settings
        fallenLeavesEnabled = settings.getBoolean("pref_fallen_leaves_enabled", PreferenceDefaults.FALLEN_LEAVES_ENABLED)
        fallenLeavesDensity = settings.getInt("pref_fallen_leaves_density", PreferenceDefaults.FALLEN_LEAVES_DENSITY)
        mushroomsEnabled = settings.getBoolean("pref_mushrooms_enabled", PreferenceDefaults.MUSHROOMS_ENABLED)
        mushroomDensity = settings.getInt("pref_mushroom_density", PreferenceDefaults.MUSHROOM_DENSITY)
        frostEnabled = settings.getBoolean("pref_frost_enabled", PreferenceDefaults.FROST_ENABLED)
        
        // Flower cluster settings
        flowerClusterEnabled = settings.getBoolean("pref_flower_cluster_enabled", PreferenceDefaults.FLOWER_CLUSTER_ENABLED)
        flowerClusterDensity = settings.getInt("pref_flower_cluster_density", PreferenceDefaults.FLOWER_CLUSTER_DENSITY)
        flowerClusterRadius = settings.getInt("pref_flower_cluster_radius", PreferenceDefaults.FLOWER_CLUSTER_RADIUS)
        flowerClusterMinCount = settings.getInt("pref_flower_cluster_min_count", PreferenceDefaults.FLOWER_CLUSTER_MIN_COUNT)
        flowerClusterMaxCount = settings.getInt("pref_flower_cluster_max_count", PreferenceDefaults.FLOWER_CLUSTER_MAX_COUNT)
        flowerClusterFalloff = settings.getInt("pref_flower_cluster_falloff", PreferenceDefaults.FLOWER_CLUSTER_FALLOFF) / 100f
        flowerClusterNoise = settings.getInt("pref_flower_cluster_noise", PreferenceDefaults.FLOWER_CLUSTER_NOISE) / 100f
        
        // Mushroom cluster settings
        mushroomClusterEnabled = settings.getBoolean("pref_mushroom_cluster_enabled", PreferenceDefaults.MUSHROOM_CLUSTER_ENABLED)
        mushroomClusterDensity = settings.getInt("pref_mushroom_cluster_density", PreferenceDefaults.MUSHROOM_CLUSTER_DENSITY)
        mushroomClusterRadius = settings.getInt("pref_mushroom_cluster_radius", PreferenceDefaults.MUSHROOM_CLUSTER_RADIUS)
        mushroomClusterMinCount = settings.getInt("pref_mushroom_cluster_min_count", PreferenceDefaults.MUSHROOM_CLUSTER_MIN_COUNT)
        mushroomClusterMaxCount = settings.getInt("pref_mushroom_cluster_max_count", PreferenceDefaults.MUSHROOM_CLUSTER_MAX_COUNT)
        mushroomClusterFalloff = settings.getInt("pref_mushroom_cluster_falloff", PreferenceDefaults.MUSHROOM_CLUSTER_FALLOFF) / 100f
        mushroomClusterNoise = settings.getInt("pref_mushroom_cluster_noise", PreferenceDefaults.MUSHROOM_CLUSTER_NOISE) / 100f
        
        // Foliage accumulation settings
        foliageUnderTreeBias = settings.getInt("pref_foliage_under_tree_bias", PreferenceDefaults.FOLIAGE_UNDER_TREE_BIAS) / 100f
        foliageMatchingTreeBias = settings.getInt("pref_foliage_matching_tree_bias", PreferenceDefaults.FOLIAGE_MATCHING_TREE_BIAS) / 100f
        foliageWindScatterStrength = settings.getInt("pref_foliage_wind_scatter_strength", PreferenceDefaults.FOLIAGE_WIND_SCATTER_STRENGTH) / 100f
        foliageWindDirection = settings.getInt("pref_foliage_wind_direction", PreferenceDefaults.FOLIAGE_WIND_DIRECTION).toFloat()
        foliageRandomScatter = settings.getInt("pref_foliage_random_scatter", PreferenceDefaults.FOLIAGE_RANDOM_SCATTER) / 100f
        
        // Delegate tree and bush settings to their renderers.
        // Returns true if any generation-affecting setting changed.
        val treeSettingsChanged = treeRenderer.reloadSettings(settings)
        val bushSettingsChanged = bushRenderer.reloadSettings(settings)

        // Detect decoration setting changes (all settings that affect object positions, counts, or appearance)
        val decorationChanged = prevFlowersEnabled != springFlowersEnabled ||
            prevFlowerDensity != springFlowerDensity ||
            kotlin.math.abs(prevFlowerSpread - springFlowerSpread) > 0.001f ||
            prevSnowEnabled != winterSnowEnabled ||
            prevSnowCoverage != winterSnowCoverage ||
            prevLeavesEnabled != fallenLeavesEnabled ||
            prevLeavesDensity != fallenLeavesDensity ||
            prevMushroomsEnabled != mushroomsEnabled ||
            prevMushroomDensity != mushroomDensity ||
            prevFrostEnabled != frostEnabled ||
            prevFlowerCluster != flowerClusterEnabled ||
            prevFlowerClusterDensity != flowerClusterDensity ||
            prevFlowerClusterRadius != flowerClusterRadius ||
            prevFlowerClusterMinCount != flowerClusterMinCount ||
            prevFlowerClusterMaxCount != flowerClusterMaxCount ||
            kotlin.math.abs(prevFlowerClusterFalloff - flowerClusterFalloff) > 0.001f ||
            kotlin.math.abs(prevFlowerClusterNoise - flowerClusterNoise) > 0.001f ||
            prevMushroomCluster != mushroomClusterEnabled ||
            prevMushroomClusterDensity != mushroomClusterDensity ||
            prevMushroomClusterRadius != mushroomClusterRadius ||
            prevMushroomClusterMinCount != mushroomClusterMinCount ||
            prevMushroomClusterMaxCount != mushroomClusterMaxCount ||
            kotlin.math.abs(prevMushroomClusterFalloff - mushroomClusterFalloff) > 0.001f ||
            kotlin.math.abs(prevMushroomClusterNoise - mushroomClusterNoise) > 0.001f ||
            kotlin.math.abs(prevFoliageBias - foliageUnderTreeBias) > 0.001f ||
            kotlin.math.abs(prevFoliageMatchingBias - foliageMatchingTreeBias) > 0.001f ||
            kotlin.math.abs(prevFoliageWindStrength - foliageWindScatterStrength) > 0.001f ||
            kotlin.math.abs(prevFoliageWindDir - foliageWindDirection) > 0.5f ||
            kotlin.math.abs(prevFoliageRandomScatter - foliageRandomScatter) > 0.001f
        
        // Only regenerate hills when hill structural settings change (expensive)
        val structuralChanged = prevSeed != randomSeed ||
            prevHillCount != hillCount ||
            prevStartY != hillStartY ||
            prevEndY != hillEndY ||
            kotlin.math.abs(prevRoughness - hillRoughness) > 0.001f ||
            kotlin.math.abs(prevAmplitude - hillAmplitude) > 0.001f ||
            kotlin.math.abs(prevFrequency - hillFrequency) > 0.001f ||
            kotlin.math.abs(prevDistance - hillDistance) > 0.001f ||
            kotlin.math.abs(prevSpread - hillDepthSpread) > 0.001f
        
        if (prevAutumnGrassEnabled != autumnGrassEnabled ||
            prevAutumnGrassIntensity != autumnGrassIntensity ||
            prevLeavesEnabled != fallenLeavesEnabled ||
            prevLeavesDensity != fallenLeavesDensity ||
            prevSnowEnabled != winterSnowEnabled ||
            prevSnowCoverage != winterSnowCoverage ||
            prevUseWeatherSnow != useWeatherSnow) {
            cachedHillGradients.clear()
            cachedValleyMistGradients.clear()
            cachedHillGradientAmbientBucket = -1
            cachedHillGradientSnow = -1
            cachedHillGradientLightBucket = Int.MIN_VALUE
            cachedHillGradientSeasonBucket = -1
        }

        if (structuralChanged) {
            android.util.Log.d("TerrainLayer", "Reloaded: hills=$hillCount, freq=$hillFrequency, amp=$hillAmplitude, dist=$hillDistance, spread=$hillDepthSpread")
            generateTerrain()
        } else if (treeSettingsChanged || bushSettingsChanged || decorationChanged) {
            android.util.Log.d("TerrainLayer", "Vegetation/decoration settings changed, regenerating")
            regenerateVegetation()
        }
    }

    override fun destroy() {
        decorationCache.recycle()
    }
}
