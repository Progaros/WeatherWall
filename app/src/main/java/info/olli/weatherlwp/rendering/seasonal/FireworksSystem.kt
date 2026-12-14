package info.olli.weatherlwp.rendering.seasonal

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Log
import info.olli.weatherlwp.PreferenceDefaults
import info.olli.weatherlwp.simulation.SimulationSettings
import kotlin.random.Random

// Java Random is used for nextGaussian() (normal distribution)
private val gaussianRandom = java.util.Random()

/** Summed particle life at which bursts light the landscape fully (~one large fresh explosion). */
private const val FULL_GLOW_PARTICLES = 150f

/**
 * New Year fireworks: pooled rockets/explosion particles, frequency-based auto-launch
 * and shake-triggered bursts.
 */
internal class FireworksSystem {

    // Firework particles for New Year
    private data class Firework(
        var x: Float = 0f,
        var y: Float = 0f,
        var vx: Float = 0f,
        var vy: Float = 0f,
        var color: Int = 0,
        var life: Float = 0f,
        var maxLife: Float = 0f,
        var size: Float = 3f,
        var hasSparkle: Boolean = false,
        var sparkleTrailX: Float = 0f,
        var sparkleTrailY: Float = 0f
    )

    // Rocket that shoots up before exploding (fixed-size color array avoids per-launch List allocation)
    private class Rocket {
        var x: Float = 0f
        var y: Float = 0f
        var vy: Float = 0f
        var targetY: Float = 0f
        val colors: IntArray = IntArray(3)
        var colorCount: Int = 0
        var active: Boolean = false
        var explodeAfterMs: Float = 0f
        var trailX1: Float = 0f
        var trailY1: Float = 0f
        var trailX2: Float = 0f
        var trailY2: Float = 0f
        var trailX3: Float = 0f
        var trailY3: Float = 0f
    }

    // Pre-allocated pools
    private val fireworks = Array(4000) { Firework() }  // Large pool for shake fireworks (prevents late-exploding rockets from disappearing)
    private val rockets = Array(200) { Rocket() }  // Up to 200 rockets in flight for shake fireworks

    // Set true whenever a rocket/firework is activated; lets hasActiveFireworks skip the
    // full pool scan while nothing is in flight. Self-clears once a scan finds none active.
    @Volatile private var fireworksPossiblyActive = false

    private val fireworkPaint = Paint().apply {
        isAntiAlias = true
    }

    private val rocketPaint = Paint().apply {
        color = Color.WHITE
        isAntiAlias = true
    }

    private val sparklePaint = Paint().apply {
        isAntiAlias = true
        color = Color.WHITE
    }

    private val fireworkColors = intArrayOf(
        Color.RED, Color.YELLOW, Color.GREEN, Color.CYAN,
        Color.MAGENTA, Color.WHITE, 0xFFFF6600.toInt(),  // Orange
        0xFFFF69B4.toInt(),  // Hot pink
        0xFF00FF7F.toInt(),  // Spring green
        0xFFFFD700.toInt(),  // Gold
        0xFF7B68EE.toInt()   // Medium slate blue
    )

    private var screenWidth = 0
    private var screenHeight = 0
    private var heightScale = 1f

    // Elapsed simulation time in milliseconds for frame-rate-independent rocket/auto-launch timing
    private var elapsedMs = 0f
    private var fireworkTimerMs = 0f
    private var nextAutoLaunchMs = 0f

    private var fireworkFrequency = 50  // 0-100, default 50
    private var fireworkAmount = 100    // 10-200, controls particles per explosion

    // Shake-to-fireworks settings
    var shakeFireworksEnabled = true
        private set
    private var shakeFireworksCount = PreferenceDefaults.SHAKE_FIREWORKS_COUNT

    fun applySettings(settings: SimulationSettings) {
        fireworkFrequency = settings.getInt("pref_firework_frequency", PreferenceDefaults.FIREWORK_FREQUENCY).coerceIn(0, 100)
        fireworkAmount = settings.getInt("pref_firework_amount", PreferenceDefaults.FIREWORK_AMOUNT).coerceIn(10, 200)

        shakeFireworksEnabled = settings.getBoolean("pref_shake_fireworks_enabled", PreferenceDefaults.SHAKE_FIREWORKS_ENABLED)
        shakeFireworksCount = settings.getInt("pref_shake_fireworks_count", PreferenceDefaults.SHAKE_FIREWORKS_COUNT).coerceIn(5, 200)
    }

    /** Store screen metrics and clear all in-flight rockets and particles. */
    fun reset(screenWidth: Int, screenHeight: Int, heightScale: Float) {
        this.screenWidth = screenWidth
        this.screenHeight = screenHeight
        this.heightScale = heightScale

        // Reset fireworks
        for (f in fireworks) {
            f.life = 0f
        }

        // Reset rockets
        for (r in rockets) {
            r.active = false
        }
        fireworkTimerMs = 0f
        nextAutoLaunchMs = 0f
    }

    /**
     * Whether any rocket or particle is in flight. The fireworksPossiblyActive gate skips the
     * O(rockets+fireworks) scan in the common idle case.
     */
    fun hasActiveFireworks(): Boolean {
        return if (fireworksPossiblyActive) {
            val active = rockets.any { it.active } || fireworks.any { it.life > 0f }
            if (!active) fireworksPossiblyActive = false
            active
        } else {
            false
        }
    }

    /**
     * Launch a burst of rockets; count is normally distributed around the configured count.
     * Caller must ensure the system has been [reset] with valid screen metrics.
     */
    fun triggerShake() {
        // Use normal distribution for variety in firework count
        // Mean = shakeFireworksCount, stdDev = 15% of count
        val stdDev = shakeFireworksCount * 0.15
        val normalValue = gaussianRandom.nextGaussian() * stdDev + shakeFireworksCount
        val actualCount = normalValue.toInt().coerceIn(3, 200)

        Log.d(SEASONAL_TAG, "Triggering shake fireworks: $actualCount rockets (target: $shakeFireworksCount)")

        // Launch rockets up to the requested count (capped by available rocket slots)
        for (i in 0 until actualCount.coerceAtMost(rockets.size)) {
            launchRocket()
        }
    }

    fun render(canvas: Canvas, autoLaunch: Boolean = true, deltaTimeMs: Long = 16L) {
        // Normalize physics to a 60fps reference step (16.667ms) so speed/lifetimes are FPS-independent.
        val clampedDtMs = deltaTimeMs.coerceIn(1L, 100L).toFloat()
        val dtScale = clampedDtMs / 16.6667f
        elapsedMs += clampedDtMs

        if (autoLaunch) {
            fireworkTimerMs += clampedDtMs

            // Launch new rocket based on frequency setting (intervals converted from 60fps reference frames to ms)
            val minIntervalMs = when {
                fireworkFrequency >= 80 -> 10f * 16.6667f
                fireworkFrequency >= 50 -> 30f * 16.6667f
                fireworkFrequency >= 20 -> 60f * 16.6667f
                else -> 150f * 16.6667f
            }
            val intervalRangeMs = when {
                fireworkFrequency >= 80 -> 20f * 16.6667f
                fireworkFrequency >= 50 -> 50f * 16.6667f
                fireworkFrequency >= 20 -> 80f * 16.6667f
                else -> 100f * 16.6667f
            }

            if (nextAutoLaunchMs <= 0f) {
                nextAutoLaunchMs = minIntervalMs + Random.nextFloat() * intervalRangeMs
            }

            if (fireworkFrequency > 0 && fireworkTimerMs >= nextAutoLaunchMs) {
                fireworkTimerMs = 0f
                nextAutoLaunchMs = minIntervalMs + Random.nextFloat() * intervalRangeMs
                launchRocket()
            }
        }

        // Update and render rockets
        for (r in rockets) {
            if (r.active) {
                // Store trail positions (previous positions for trail effect)
                r.trailX3 = r.trailX2
                r.trailY3 = r.trailY2
                r.trailX2 = r.trailX1
                r.trailY2 = r.trailY1
                r.trailX1 = r.x
                r.trailY1 = r.y

                // Move rocket upward (scale velocity by height and dtScale for consistent physics)
                r.y += r.vy * heightScale * dtScale
                r.vy += 0.06f * heightScale * dtScale  // Gentle deceleration

                // Draw rocket trail (fading dots behind, scaled by height)
                val trailScale = heightScale.coerceAtLeast(0.5f)  // Don't go below 50% size
                rocketPaint.color = Color.argb(60, 255, 200, 100)
                canvas.drawCircle(r.trailX3, r.trailY3, 1.5f * trailScale, rocketPaint)
                rocketPaint.color = Color.argb(120, 255, 220, 150)
                canvas.drawCircle(r.trailX2, r.trailY2, 2f * trailScale, rocketPaint)
                rocketPaint.color = Color.argb(200, 255, 240, 200)
                canvas.drawCircle(r.trailX1, r.trailY1, 2.5f * trailScale, rocketPaint)

                // Draw rocket head (scaled by height)
                rocketPaint.color = Color.WHITE
                canvas.drawCircle(r.x, r.y, 3f * trailScale, rocketPaint)

                // Explode at target apex or fallback time timeout.
                if (r.y <= r.targetY || elapsedMs >= r.explodeAfterMs) {
                    explodeRocket(r)
                    r.active = false
                }
            }
        }

        // Update and render explosion particles
        // Scale factor for particle sizes (min 50% to keep visible on very small screens)
        val particleScale = heightScale.coerceAtLeast(0.5f)
        val drag = Math.pow(0.98, dtScale.toDouble()).toFloat()
        var brightness = 0f

        for (f in fireworks) {
            if (f.life > 0f) {
                // Store previous position for sparkle trail
                f.sparkleTrailX = f.x
                f.sparkleTrailY = f.y

                // Update physics (scale velocity and gravity by height and dtScale for consistent motion)
                f.x += f.vx * heightScale * dtScale
                f.y += f.vy * heightScale * dtScale
                f.vy += 0.12f * dtScale // gravity (in reference pixels per 60fps step)
                f.vx *= drag // air resistance
                f.life -= dtScale
                if (f.life <= 0f) {
                    f.life = 0f
                    continue
                }

                val lifeRatio = (f.life / f.maxLife).coerceIn(0f, 1f)
                val alpha = (255 * lifeRatio).toInt().coerceIn(0, 255)
                brightness += lifeRatio

                // Scaled size for this particle
                val scaledSize = f.size * particleScale

                // Draw sparkle trail behind the ball (fine particles)
                if (f.hasSparkle && lifeRatio > 0.3f) {
                    sparklePaint.color = f.color
                    sparklePaint.alpha = (alpha * 0.4f).toInt()
                    canvas.drawCircle(f.sparkleTrailX, f.sparkleTrailY, scaledSize * 0.4f, sparklePaint)

                    // Additional tiny sparkles (spread scaled by height)
                    val sparkleAlpha = (alpha * 0.25f).toInt()
                    sparklePaint.alpha = sparkleAlpha
                    canvas.drawCircle(
                        f.sparkleTrailX + (Random.nextFloat() - 0.5f) * 4f * heightScale,
                        f.sparkleTrailY + (Random.nextFloat() - 0.5f) * 4f * heightScale,
                        scaledSize * 0.2f, sparklePaint
                    )
                }

                // Draw main colorful ball
                fireworkPaint.color = f.color
                fireworkPaint.alpha = alpha
                val size = scaledSize * (0.5f + lifeRatio * 0.5f)  // Shrink as it fades
                canvas.drawCircle(f.x, f.y, size, fireworkPaint)

                // Bright core
                fireworkPaint.alpha = (alpha * 0.7f).toInt()
                fireworkPaint.color = Color.WHITE
                canvas.drawCircle(f.x, f.y, size * 0.4f, fireworkPaint)
            }
        }
        glow = (brightness / FULL_GLOW_PARTICLES).coerceAtMost(1f)
    }

    /** Light (0..1) the bursts drawn in the last [render] cast over the landscape. */
    var glow = 0f
        private set

    private fun launchRocket() {
        // Find an inactive rocket slot
        for (r in rockets) {
            if (!r.active) {
                r.x = screenWidth * 0.15f + Random.nextFloat() * screenWidth * 0.7f
                r.y = screenHeight.toFloat()
                // Upward velocity: -14 to -20 (negative = up, faster to reach height)
                r.vy = -14f - Random.nextFloat() * 6f
                r.targetY = screenHeight * 0.08f + Random.nextFloat() * screenHeight * 0.22f

                // Explode after 1.25-2.0 seconds (75-120 reference 60fps steps)
                // Longer flight time ensures rockets clear mountains (which are at 30-60% from bottom)
                r.explodeAfterMs = elapsedMs + (75f + Random.nextFloat() * 45f) * 16.6667f

                // Choose 1-3 colors into fixed array (zero allocation)
                val numColors = 1 + Random.nextInt(3)  // 1, 2, or 3 colors
                r.colorCount = numColors
                for (c in 0 until numColors) {
                    r.colors[c] = fireworkColors[Random.nextInt(fireworkColors.size)]
                }

                r.active = true
                fireworksPossiblyActive = true
                r.trailX1 = r.x
                r.trailY1 = r.y
                r.trailX2 = r.x
                r.trailY2 = r.y
                r.trailX3 = r.x
                r.trailY3 = r.y
                break
            }
        }
    }

    private fun explodeRocket(rocket: Rocket) {
        val cx = rocket.x
        val cy = rocket.y.coerceIn(0f, screenHeight.toFloat())
        val colorCount = rocket.colorCount.coerceAtLeast(1)

        // Spawn explosion particles based on fireworkAmount setting
        // Reduced particle count for shake to ensure pool isn't exhausted
        // At 10: 8-12 particles, at 100: 25-35 particles, at 200: 45-55 particles
        var particleCount = 0
        val baseParticles = (fireworkAmount * 0.2f + 5).toInt()   // 10→7, 100→25, 200→45
        val varianceParticles = (fireworkAmount * 0.1f + 3).toInt()  // 10→4, 100→13, 200→23
        val targetParticles = baseParticles + Random.nextInt(varianceParticles.coerceAtLeast(1))

        for (f in fireworks) {
            if (f.life <= 0f && particleCount < targetParticles) {
                val angle = Random.nextFloat() * 360f
                // Narrow speed range keeps the burst a clear ring
                val speed = 6f + Random.nextFloat() * 2f

                f.x = cx
                f.y = cy
                val angleRad = angle * DEG_TO_RAD
                f.vx = (speed * kotlin.math.cos(angleRad)).toFloat()
                f.vy = (speed * kotlin.math.sin(angleRad)).toFloat()

                // Randomly pick one of the rocket's colors
                f.color = rocket.colors[Random.nextInt(colorCount)]
                f.maxLife = (50 + Random.nextInt(40)).toFloat()
                f.life = f.maxLife
                fireworksPossiblyActive = true
                f.size = 2.5f + Random.nextFloat() * 3f
                f.hasSparkle = Random.nextFloat() > 0.4f  // 60% have sparkle trails
                f.sparkleTrailX = cx
                f.sparkleTrailY = cy

                particleCount++
            }
        }
    }
}
