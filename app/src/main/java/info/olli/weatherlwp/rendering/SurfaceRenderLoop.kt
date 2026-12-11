package info.olli.weatherlwp.rendering

import android.graphics.Canvas
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.os.Trace
import android.util.Log
import android.view.Choreographer
import android.view.SurfaceHolder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Shared vsync-paced render loop running on a dedicated [HandlerThread].
 *
 * Used by both the live wallpaper engine and the in-app preview so frame pacing,
 * hardware-canvas fallback, and delta-time clamping stay consistent and off the UI thread.
 */
class SurfaceRenderLoop(
    private val tag: String,
    threadName: String,
    private val traceSectionName: String? = null,
    private val targetFpsProvider: () -> Int,
    private val surfaceHolderProvider: () -> SurfaceHolder?,
    private val onBeforeFrame: () -> Unit = {},
    private val onDrawFrame: (canvas: Canvas, deltaTimeMs: Long, frameTimeNanos: Long) -> Unit,
    private val onAfterDraw: (drawDurationMs: Long) -> Unit = {}
) {
    companion object {
        // Small pacing slack (< one vsync period) so a frame landing just before the target
        // interval still renders instead of waiting a whole extra vsync (vsync quantization).
        // Without it a 60fps cap on a 120Hz panel drops to ~50, and 30 -> ~26.
        internal const val FRAME_PACING_SLACK_NANOS = 4_000_000L

        /** Compute render threshold and delay in ms for unit-testable frame pacing. */
        internal fun computeRenderThresholdNanos(effectiveFps: Int): Long {
            val fps = effectiveFps.coerceAtLeast(1)
            val minFrameIntervalNanos = 1_000_000_000L / fps.toLong()
            return (minFrameIntervalNanos - FRAME_PACING_SLACK_NANOS).coerceAtLeast(1L)
        }
    }

    private val renderThread = HandlerThread(threadName, Process.THREAD_PRIORITY_DEFAULT).apply {
        start()
    }
    val handler: Handler = Handler(renderThread.looper)

    private var choreographer: Choreographer? = null
    @Volatile private var running = false
    @Volatile private var destroyed = false
    private var frameCallbackPosted = false
    private var lastDrawFrameNanos = 0L
    private var lastFrameTimeMs = 0L
    private var preferHardwareCanvas = true

    private val frameCallback = Choreographer.FrameCallback { frameTimeNanos ->
        frameCallbackPosted = false
        if (!running || destroyed) return@FrameCallback

        var nextDelayMs = 0L
        try {
            onBeforeFrame()

            val effectiveFps = targetFpsProvider().coerceAtLeast(1)
            val renderThresholdNanos = computeRenderThresholdNanos(effectiveFps)
            val elapsedNanos = if (lastDrawFrameNanos == 0L) Long.MAX_VALUE else frameTimeNanos - lastDrawFrameNanos

            if (elapsedNanos >= renderThresholdNanos) {
                val startMs = SystemClock.uptimeMillis()
                if (traceSectionName != null) Trace.beginSection(traceSectionName)
                try {
                    drawSingleFrameInternal(frameTimeNanos)
                } finally {
                    if (traceSectionName != null) Trace.endSection()
                }
                val drawDurationMs = SystemClock.uptimeMillis() - startMs
                onAfterDraw(drawDurationMs)

                lastDrawFrameNanos = frameTimeNanos
                // Sleep until close to the next target frame so idle/capped FPS does not wake at 120Hz.
                val targetDelayMs = (renderThresholdNanos / 1_000_000L) - drawDurationMs
                if (targetDelayMs >= 8L) {
                    nextDelayMs = targetDelayMs
                }
            } else {
                val remainingMs = (renderThresholdNanos - elapsedNanos) / 1_000_000L
                if (remainingMs >= 8L) {
                    nextDelayMs = remainingMs
                }
            }
        } catch (e: Exception) {
            Log.e(tag, "Error in frame callback", e)
        } finally {
            if (running && !destroyed) {
                postNextFrameCallback(nextDelayMs)
            }
        }
    }

    fun post(action: () -> Unit): Boolean {
        if (destroyed) return false
        return handler.post(action)
    }

    fun start(onStarted: (() -> Unit)? = null) {
        if (destroyed) return
        running = true
        handler.post {
            if (!running || destroyed) return@post
            onStarted?.invoke()
            stopCallbackOnRenderThread()
            lastDrawFrameNanos = 0L
            lastFrameTimeMs = 0L
            preferHardwareCanvas = true
            choreographer = Choreographer.getInstance()
            postNextFrameCallback(0L)
        }
    }

    fun stop(onStopped: (() -> Unit)? = null) {
        running = false
        handler.post {
            stopCallbackOnRenderThread()
            onStopped?.invoke()
        }
    }

    /**
     * Stop the loop and block briefly until any in-flight canvas post completes.
     * Call from [SurfaceHolder.Callback.surfaceDestroyed].
     */
    fun stopAndWait(timeoutMs: Long = 500L, onStopped: (() -> Unit)? = null) {
        running = false
        val latch = CountDownLatch(1)
        val posted = handler.post {
            try {
                stopCallbackOnRenderThread()
                onStopped?.invoke()
            } finally {
                latch.countDown()
            }
        }
        if (posted) {
            try {
                latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        } else {
            onStopped?.invoke()
        }
    }

    fun resetTiming() {
        handler.post {
            lastDrawFrameNanos = 0L
            lastFrameTimeMs = 0L
            preferHardwareCanvas = true
        }
    }

    fun renderImmediateFrame() {
        if (destroyed) return
        handler.post {
            if (!destroyed) {
                drawSingleFrameInternal(System.nanoTime())
            }
        }
    }

    fun destroy(onDestroyed: (() -> Unit)? = null) {
        running = false
        destroyed = true
        handler.post {
            stopCallbackOnRenderThread()
            onDestroyed?.invoke()
        }
        renderThread.quitSafely()
    }

    private fun stopCallbackOnRenderThread() {
        choreographer?.removeFrameCallback(frameCallback)
        frameCallbackPosted = false
        lastDrawFrameNanos = 0L
        lastFrameTimeMs = 0L
    }

    private fun postNextFrameCallback(delayMs: Long) {
        if (frameCallbackPosted || !running || destroyed) return
        val c = choreographer ?: Choreographer.getInstance().also { choreographer = it }
        if (delayMs > 0L) {
            c.postFrameCallbackDelayed(frameCallback, delayMs)
        } else {
            c.postFrameCallback(frameCallback)
        }
        frameCallbackPosted = true
    }

    private fun drawSingleFrameInternal(frameTimeNanos: Long) {
        val holder = surfaceHolderProvider() ?: return

        val nowMs = frameTimeNanos / 1_000_000L
        val deltaTimeMs = if (lastFrameTimeMs > 0L) {
            (nowMs - lastFrameTimeMs).coerceIn(1L, 200L)
        } else {
            16L
        }
        lastFrameTimeMs = nowMs

        var canvas: Canvas? = null
        try {
            canvas = CanvasHelper.acquire(holder, preferHardwareCanvas) {
                preferHardwareCanvas = false
            }
            if (canvas == null) return
            if (canvas.width <= 0 || canvas.height <= 0) return

            onDrawFrame(canvas, deltaTimeMs, frameTimeNanos)
        } catch (e: Exception) {
            Log.e(tag, "Error drawing frame", e)
        } finally {
            if (canvas != null) {
                try {
                    holder.unlockCanvasAndPost(canvas)
                } catch (e: Exception) {
                    Log.w(tag, "Error posting canvas", e)
                }
            }
        }
    }
}
