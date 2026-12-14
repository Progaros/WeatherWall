package info.olli.weatherlwp.util

import info.olli.weatherlwp.rendering.RenderConstants
import info.olli.weatherlwp.simulation.SimulationState

/**
 * Shared water color and state utilities used by [RiverLayer] and [LakeLayer].
 *
 * Centralizes the time-of-day water color selection and frozen-state check
 * so both water features stay consistent and changes only need to be made once.
 */
object WaterColorUtil {

    /**
     * A set of water colors for different times of day, plus ice/frozen state.
     */
    data class WaterPalette(
        val day: Int,
        val dawn: Int,
        val dusk: Int,
        val night: Int,
        val deep: Int,
        val ice: Int,
        val frozenThreshold: Float = 0.05f
    )

    /**
     * Select the appropriate water color for the current time-of-day and frozen state.
     * Uses smooth time-based interpolation with actual sunrise/sunset times.
     */
    fun getWaterColor(state: SimulationState, isFrozen: Boolean, palette: WaterPalette): Int {
        val dayColor = if (isFrozen) palette.ice else palette.day
        val dawnColor = if (isFrozen) RenderConstants.lerpColor(palette.ice, palette.dawn, 0.4f) else palette.dawn
        val duskColor = if (isFrozen) RenderConstants.lerpColor(palette.ice, palette.dusk, 0.4f) else palette.dusk
        val nightColor = if (isFrozen) {
            ColorMath.darkenColor(RenderConstants.lerpColor(palette.ice, palette.night, 0.55f), 0.72f)
        } else {
            palette.night
        }

        val hour = state.timeOfDayHours
        val sunrise = state.sunriseHours
        val sunset = state.sunsetHours
        val dawnEnd = sunrise + 0.5f
        val duskStart = sunset - 0.5f
        val duskEnd = sunset + 1.0f
        val dawnStart = sunrise - 1.0f

        return when {
            // Pre-dawn: Night → Dawn
            hour >= dawnStart && hour < sunrise -> {
                val t = ((hour - dawnStart) / (sunrise - dawnStart)).coerceIn(0f, 1f)
                RenderConstants.lerpColor(nightColor, dawnColor, t)
            }
            // Dawn → Day
            hour >= sunrise && hour < dawnEnd -> {
                val t = ((hour - sunrise) / (dawnEnd - sunrise)).coerceIn(0f, 1f)
                RenderConstants.lerpColor(dawnColor, dayColor, t)
            }
            // Day
            hour >= dawnEnd && hour < duskStart -> dayColor
            // Day → Dusk
            hour >= duskStart && hour < sunset -> {
                val t = ((hour - duskStart) / (sunset - duskStart)).coerceIn(0f, 1f)
                RenderConstants.lerpColor(dayColor, duskColor, t)
            }
            // Dusk → Night
            hour >= sunset && hour < duskEnd -> {
                val t = ((hour - sunset) / (duskEnd - sunset)).coerceIn(0f, 1f)
                RenderConstants.lerpColor(duskColor, nightColor, t)
            }
            // Night
            else -> nightColor
        }
    }

    /**
     * Determine whether the water surface should be frozen.
     * Requires both snow coverage above threshold AND sub-zero temperature.
     */
    fun isFrozen(state: SimulationState, threshold: Float): Boolean {
        return state.snowLevel > threshold && state.temperatureCelsius.let {
            !it.isNaN() && it < 0f
        }
    }
}
