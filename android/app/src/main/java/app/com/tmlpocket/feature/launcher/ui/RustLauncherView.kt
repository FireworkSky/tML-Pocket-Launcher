package app.com.tmlpocket.feature.launcher.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Typeface
import app.com.tmlpocket.core.ui.LauncherFont
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.text.TextPaint
import android.view.Choreographer
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

// Lifecycle and screen ownership change independently on the main thread. The render
// thread reads the combined result even before its queued callback cleanup runs.
internal class LauncherRenderState(private val onPauseChanged: (Boolean) -> Unit) {
    var resumed = false
        set(value) {
            field = value
            sync()
        }
    var ownsScreen = false
        set(value) {
            field = value
            sync()
        }

    @Volatile
    var paused = true
        private set

    private fun sync() {
        val next = !resumed || !ownsScreen
        if (paused == next) return
        paused = next
        onPauseChanged(next)
    }
}

/**
 * Hardware-accelerated `SurfaceView` hosting the Rust OpenGL ES 3.0 Liquid Glass UI engine
 * (`tml-launcher-ui-rs`). Runs all EGL/GLES work on a dedicated VSYNC-driven render thread.
 */
@SuppressLint("ViewConstructor")
internal class RustLauncherView(
    context: Context,
    private val onAction: (String) -> Unit,
    onWallpaperFailure: (File) -> Unit,
    private val onSurfaceReset: () -> Unit = {},
) : SurfaceView(context), SurfaceHolder.Callback {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val renderThread = HandlerThread("tml-rust-ui").apply { start() }
    private val renderHandler = Handler(renderThread.looper)
    private val wallpaper = WallpaperPlayback(renderHandler) { file ->
        mainHandler.post { onWallpaperFailure(file) }
    }
    private val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
    private val textPaint = TextPaint()
    private var font = Typeface.DEFAULT
    private var fontStyle = "system"
    private var fontRevision = 0
    private var iconRevision = 0

    private var handle: Long = 0L
    private var surfaceAttached = false
    private var iconsUploaded = false
    val renderState = LauncherRenderState(::onRenderPauseChanged)
    private val renderPaused get() = renderState.paused
    private var lastFrameNanos = 0L
    private var choreographer: Choreographer? = null
    private val vsyncScheduled = AtomicBoolean(false)
    private var latestState: ByteArray? = null
    private data class PendingThumb(val id: Long, val w: Int, val h: Int, val argb: IntArray)
    private val thumbLock = Any()
    private val pendingThumbs = LinkedHashMap<Long, PendingThumb>()
    private var pendingThumbBytes = 0L
    private var thumbDrainPosted = false
    private data class PendingState(
        val bytes: ByteArray,
        val style: String,
        val fontVersion: Int,
        val iconVersion: Int,
    )
    private val stateLock = Any()
    private var pendingState: PendingState? = null
    private var stateDrainPosted = false
    private data class ScalarState(
        val toast: String = "",
        val toastSet: Boolean = false,
        val progress: Int = -1,
        val progressSet: Boolean = false,
        val status: String? = null,
        val detail: String? = null,
        val downloadBatch: ByteArray? = null,
        val downloadBatchSet: Boolean = false,
    )
    private val scalarLock = Any()
    private var scalarState = ScalarState()
    private var scalarDrainPosted = false

    private val frameCallback = Choreographer.FrameCallback { frameTimeNanos ->
        vsyncScheduled.set(false)
        if (!surfaceAttached || renderPaused || handle == 0L) return@FrameCallback
        val dt = if (lastFrameNanos == 0L) {
            1f / 60f
        } else {
            ((frameTimeNanos - lastFrameNanos).coerceIn(1_000_000L, 100_000_000L) / 1_000_000_000f)
        }
        lastFrameNanos = frameTimeNanos

        val needsText = RustUiBridge.nativePrepareFrame(handle, dt)
        val uploaded = if (needsText) RustUiBridge.servicePendingTextRequests(handle, textPaint, font) else false
        wallpaper.updateFrame()
        RustUiBridge.nativeRenderFrame(handle, uploaded)
        drainActionsOnRenderThread()
        if (uploaded || RustUiBridge.nativeNeedsRedraw(handle)) {
            scheduleNextFrameOnRenderThread()
        } else {
            lastFrameNanos = 0L
        }
    }

    init {
        holder.addCallback(this)
        isFocusable = true
        isFocusableInTouchMode = true
        if (RustUiBridge.isLoaded) {
            renderHandler.post {
                handle = RustUiBridge.nativeCreate(density)
                choreographer = Choreographer.getInstance()
            }
        }
    }

    fun updateState(stateBytes: ByteArray, style: String, fontVersion: Int, iconVersion: Int) {
        if (!RustUiBridge.isLoaded) return
        val schedule = synchronized(stateLock) {
            pendingState = PendingState(stateBytes, style, fontVersion, iconVersion)
            if (stateDrainPosted) false else {
                stateDrainPosted = true
                true
            }
        }
        if (schedule) renderHandler.post(stateDrain)
    }

    private val stateDrain = Runnable {
        val next = synchronized(stateLock) {
            stateDrainPosted = false
            pendingState.also { pendingState = null }
        } ?: return@Runnable
        var visualChange = false
        if (next.style != fontStyle || next.fontVersion != fontRevision) {
            fontStyle = next.style
            fontRevision = next.fontVersion
            visualChange = true
            font = when (next.style) {
                "sans" -> Typeface.SANS_SERIF
                "serif" -> Typeface.SERIF
                "mono" -> Typeface.MONOSPACE
                "cursive" -> Typeface.create("cursive", Typeface.NORMAL)
                "custom" -> runCatching { Typeface.createFromFile(LauncherFont.custom(context)) }.getOrNull() ?: Typeface.DEFAULT
                else -> Typeface.DEFAULT
            }
        }
        if (next.iconVersion != iconRevision) {
            iconRevision = next.iconVersion
            visualChange = true
            if (surfaceAttached && handle != 0L) RustUiBridge.uploadAllIcons(context, handle, density, logoOnly = true)
            else iconsUploaded = false
        }
        val bytesChanged = latestState?.let { !it.contentEquals(next.bytes) } ?: true
        if (bytesChanged) {
            latestState = next.bytes
            if (handle != 0L) RustUiBridge.nativeSetState(handle, next.bytes)
        }
        if (handle != 0L) {
            applyScalarsOnRenderThread()
            if ((bytesChanged || visualChange) && surfaceAttached && !renderPaused) {
                scheduleNextFrameOnRenderThread()
            }
        }
    }

    fun setToast(text: String) {
        if (!RustUiBridge.isLoaded) return
        val schedule = synchronized(scalarLock) {
            scalarState = scalarState.copy(toast = text, toastSet = true)
            if (scalarDrainPosted) false else {
                scalarDrainPosted = true
                true
            }
        }
        if (schedule) renderHandler.post(scalarDrain)
    }

    fun setDownloadProgress(progress: Int, status: String? = null, detail: String? = null) {
        if (!RustUiBridge.isLoaded) return
        val schedule = synchronized(scalarLock) {
            scalarState = scalarState.copy(
                progress = progress,
                progressSet = true,
                status = status ?: scalarState.status,
                detail = detail ?: scalarState.detail,
            )
            if (scalarDrainPosted) false else {
                scalarDrainPosted = true
                true
            }
        }
        if (schedule) renderHandler.post(scalarDrain)
    }

    fun setDownloadProgressBatch(packed: ByteArray) {
        if (!RustUiBridge.isLoaded) return
        val schedule = synchronized(scalarLock) {
            scalarState = scalarState.copy(downloadBatch = packed, downloadBatchSet = true)
            if (scalarDrainPosted) false else {
                scalarDrainPosted = true
                true
            }
        }
        if (schedule) renderHandler.post(scalarDrain)
    }

    private val scalarDrain = Runnable {
        val snapshot = synchronized(scalarLock) {
            scalarDrainPosted = false
            scalarState
        }
        if (handle != 0L) {
            val touched = applyScalarsOnRenderThread(snapshot)
            if (surfaceAttached && (touched || !renderPaused)) scheduleNextFrameOnRenderThread()
        }
    }

    private fun applyScalarsOnRenderThread(
        snapshot: ScalarState = synchronized(scalarLock) { scalarState },
    ): Boolean {
        if (handle == 0L || !surfaceAttached) return false
        var changed = false
        if (snapshot.toastSet) {
            RustUiBridge.nativeSetToast(handle, snapshot.toast.toByteArray(Charsets.UTF_8))
            changed = true
        }
        if (snapshot.progressSet) {
            RustUiBridge.nativeSetProgress(
                handle,
                snapshot.progress,
                snapshot.status?.toByteArray(Charsets.UTF_8),
                snapshot.detail?.toByteArray(Charsets.UTF_8),
            )
            changed = true
        }
        if (snapshot.downloadBatchSet && snapshot.downloadBatch != null) {
            RustUiBridge.nativeSetDownloadProgress(handle, snapshot.downloadBatch)
            changed = true
        }
        return changed
    }

    fun uploadThumb(thumbId: Long, width: Int, height: Int, argb: IntArray) {
        if (!RustUiBridge.isLoaded || thumbId == 0L) return
        val bytes = argb.size.toLong() * 4L
        if (bytes > MAX_PENDING_THUMB_BYTES) return
        val schedule = synchronized(thumbLock) {
            pendingThumbs.remove(thumbId)?.let { pendingThumbBytes -= it.argb.size.toLong() * 4L }
            while (pendingThumbs.isNotEmpty() &&
                (pendingThumbs.size >= MAX_PENDING_THUMBS || pendingThumbBytes + bytes > MAX_PENDING_THUMB_BYTES)
            ) {
                val oldest = pendingThumbs.keys.first()
                pendingThumbs.remove(oldest)?.let { pendingThumbBytes -= it.argb.size.toLong() * 4L }
            }
            pendingThumbs[thumbId] = PendingThumb(thumbId, width, height, argb)
            pendingThumbBytes += bytes
            if (thumbDrainPosted) false else {
                thumbDrainPosted = true
                true
            }
        }
        if (schedule) renderHandler.post(thumbDrain)
    }

    private val thumbDrain = Runnable {
        if (handle == 0L || !surfaceAttached) {
            synchronized(thumbLock) { thumbDrainPosted = false }
            return@Runnable
        }
        val batch = synchronized(thumbLock) {
            thumbDrainPosted = false
            val values = pendingThumbs.values.toList()
            pendingThumbs.clear()
            pendingThumbBytes = 0L
            values
        }
        if (batch.isEmpty()) return@Runnable
        for (thumb in batch) {
            RustUiBridge.nativeUploadThumbArgb(handle, thumb.id, thumb.w, thumb.h, thumb.argb, false)
        }
        if (!renderPaused) scheduleNextFrameOnRenderThread()
    }

    fun setWallpaper(file: File?, audio: Boolean) {
        renderHandler.post {
            wallpaper.select(file, audio)
            if (surfaceAttached) wallpaper.setActive(handle, !renderPaused)
        }
    }

    private fun onRenderPauseChanged(paused: Boolean) {
        if (!RustUiBridge.isLoaded) return
        renderHandler.post {
            if (surfaceAttached) wallpaper.setActive(handle, !paused)
            lastFrameNanos = 0L
            if (!paused && surfaceAttached && handle != 0L) {
                scheduleNextFrameOnRenderThread()
            } else if (paused) {
                choreographer?.removeFrameCallback(frameCallback)
                vsyncScheduled.set(false)
            }
        }
    }

    fun dispatchBack() {
        if (!RustUiBridge.isLoaded) return
        renderHandler.post {
            if (handle != 0L) {
                RustUiBridge.nativeBack(handle)
                drainActionsOnRenderThread()
                if (surfaceAttached && !renderPaused) {
                    scheduleNextFrameOnRenderThread()
                }
            }
        }
    }

    fun release() {
        holder.removeCallback(this)
        if (!RustUiBridge.isLoaded) {
            renderThread.quitSafely()
            return
        }
        renderHandler.post {
            choreographer?.removeFrameCallback(frameCallback)
            vsyncScheduled.set(false)
            surfaceAttached = false
            iconsUploaded = false
            if (handle != 0L) {
                wallpaper.closeSurface()
                RustUiBridge.nativeSetSurface(handle, null)
                RustUiBridge.nativeDestroy(handle)
                handle = 0L
            }
            renderThread.quitSafely()
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        if (!RustUiBridge.isLoaded) return
        val surface = holder.surface
        renderHandler.post {
            if (handle == 0L) return@post
            if (RustUiBridge.nativeSetSurface(handle, surface)) {
                surfaceAttached = true
                if (!iconsUploaded) {
                    RustUiBridge.uploadAllIcons(context.applicationContext, handle, density)
                    iconsUploaded = true
                }
                val thumbs = synchronized(thumbLock) {
                    val values = pendingThumbs.values.toList()
                    pendingThumbs.clear()
                    pendingThumbBytes = 0L
                    thumbDrainPosted = false
                    values
                }
                for (t in thumbs) {
                    RustUiBridge.nativeUploadThumbArgb(handle, t.id, t.w, t.h, t.argb, false)
                }
                latestState?.let { RustUiBridge.nativeSetState(handle, it) }
                applyScalarsOnRenderThread()
                lastFrameNanos = 0L
                if (!renderPaused) {
                    wallpaper.setActive(handle, true)
                    scheduleNextFrameOnRenderThread()
                }
            }
        }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (!RustUiBridge.isLoaded) return
        renderHandler.post {
            if (handle != 0L && width > 0 && height > 0) {
                RustUiBridge.nativeResize(handle, width, height, density)
                if (surfaceAttached && !renderPaused) {
                    scheduleNextFrameOnRenderThread()
                }
            }
        }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        if (!RustUiBridge.isLoaded) return
        val latch = java.util.concurrent.CountDownLatch(1)
        renderHandler.post {
            choreographer?.removeFrameCallback(frameCallback)
            vsyncScheduled.set(false)
            surfaceAttached = false
            // EGLContext, uploaded textures and queued thumbnails survive surface detach/reattach.
            if (handle != 0L) {
                wallpaper.closeSurface()
                RustUiBridge.nativeSetSurface(handle, null)
            }
            mainHandler.post { onSurfaceReset() }
            latch.countDown()
        }
        runCatching { latch.await(400, java.util.concurrent.TimeUnit.MILLISECONDS) }
    }

    private var pinchDistance = 0f

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!RustUiBridge.isLoaded || renderPaused) return false
        val act = event.actionMasked
        if (event.pointerCount == 2) {
            val distance = kotlin.math.hypot(event.getX(1) - event.x, event.getY(1) - event.y)
            val factor = if (pinchDistance > 0f) distance / pinchDistance else 1f
            pinchDistance = if (act == MotionEvent.ACTION_POINTER_UP) 0f else distance
            val focusX = (event.x + event.getX(1)) * .5f
            val focusY = (event.y + event.getY(1)) * .5f
            renderHandler.post {
                if (handle != 0L && surfaceAttached && !renderPaused) {
                    RustUiBridge.nativeTouch(handle, 10, focusX, focusY)
                    RustUiBridge.nativeTouch(handle, 11, factor, 0f)
                    scheduleNextFrameOnRenderThread()
                }
            }
            return true
        }
        pinchDistance = 0f
        if (act !in 0..3) return true
        val x = event.x
        val y = event.y
        renderHandler.post {
            if (handle != 0L && surfaceAttached && !renderPaused) {
                RustUiBridge.nativeTouch(handle, act, x, y)
                drainActionsOnRenderThread()
                scheduleNextFrameOnRenderThread()
            }
        }
        return true
    }

    private fun scheduleNextFrameOnRenderThread() {
        if (surfaceAttached && !renderPaused && handle != 0L && vsyncScheduled.compareAndSet(false, true)) {
            choreographer?.postFrameCallback(frameCallback)
        }
    }

    private fun drainActionsOnRenderThread() {
        while (handle != 0L) {
            val raw = RustUiBridge.nativePollAction(handle) ?: break
            val act = String(raw, Charsets.UTF_8)
            if (act.isNotEmpty()) {
                mainHandler.post { onAction(act) }
            }
        }
    }

    private companion object {
        private const val MAX_PENDING_THUMBS = 160
        private const val MAX_PENDING_THUMB_BYTES = 64L * 1024L * 1024L
    }
}
