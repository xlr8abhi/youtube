package app.revanced.extension.youtube.swipecontrols.controller.gesture.core

import android.view.GestureDetector
import android.view.MotionEvent
import app.revanced.extension.youtube.patches.ClipRecordPatch
import app.revanced.extension.youtube.patches.VideoInformation
import app.revanced.extension.youtube.swipecontrols.SwipeControlsHostActivity
import kotlin.math.abs
import kotlin.math.max

/**
 * the common base of all [GestureController] classes.
 * handles most of the boilerplate code needed for gesture detection
 *
 * @param controller reference to the main swipe controller
 */
abstract class BaseGestureController(
    private val controller: SwipeControlsHostActivity,
) : GestureController,
    GestureDetector.SimpleOnGestureListener(),
    SwipeDetector by SwipeDetectorImpl(
        controller.config.swipeMagnitudeThreshold.toDouble(),
    ),
    VolumeAndBrightnessScroller by VolumeAndBrightnessScrollerImpl(
        controller,
        controller.audio,
        controller.screen,
        controller.overlay,
        10,
        1,
        controller.config.volumeSwipeSensitivity,
    ) {

    /**
     * the main gesture detector that powers everything
     */
    @Suppress("LeakingThis")
    protected val detector = GestureDetector(controller, this).apply {
        setIsLongpressEnabled(controller.config.shouldEnablePressToSwipe)
    }

    /**
     * were downstream event cancelled already? used in [onScroll]
     */
    private var didCancelDownstream = false

    /**
     * did [onSwipe] consume at least one scroll event in the current gesture?
     */
    protected var didConsumeSwipe = false

    private var isSeeking = false
    private var lastSeekX = 0f
    private var lastSeekEventTimeMs = 0L
    private var smoothedSpeedDpPerSec = 0f
    private var seekOffsetMs = 0f
    private var seekStartTimeMs = 0L
    private var seekVideoLengthMs = 0L
    private var seekTargetTimeMs = 0L

    override fun submitTouchEvent(motionEvent: MotionEvent): Boolean {
        // ignore if swipe is disabled
        if (!controller.config.enableSwipeControls) {
            return false
        }

        // create a copy of the event so we can modify it
        // without causing any issues downstream
        val me = MotionEvent.obtain(motionEvent)

        // check if we should drop this motion
        val dropped = shouldDropMotion(me)
        if (dropped) {
            me.action = MotionEvent.ACTION_CANCEL
        }

        // send the event to the detector
        // if we force intercept events, the event is always consumed
        val consumed = detector.onTouchEvent(me) || shouldForceInterceptEvents

        // invoke the custom onUp handler
        if (me.action == MotionEvent.ACTION_UP || me.action == MotionEvent.ACTION_CANCEL) {
            onUp(me)
        }

        // recycle the copy
        val isDownOutsideVerticalZone =
            me.actionMasked == MotionEvent.ACTION_DOWN && !isInVerticalSwipeZone(me)
        me.recycle()

        // Let ACTION_DOWN in the middle region pass through to YouTube so native
        // vertical maximize/minimize gestures continue to work.
        if (isDownOutsideVerticalZone) {
            return false
        }

        // do not consume dropped events
        // or events outside of any swipe zone
        return !dropped && consumed && isInSwipeZone(me)
    }

    /**
     * custom handler for [MotionEvent.ACTION_UP] event, because GestureDetector doesn't offer that :|
     *
     * @param motionEvent the motion event
     */
    open fun onUp(motionEvent: MotionEvent) {
        finishHorizontalSeek(motionEvent.action == MotionEvent.ACTION_UP)
        didCancelDownstream = false
        didConsumeSwipe = false
        resetSwipe()
        resetScroller()
    }

    protected fun updateHorizontalSeek(from: MotionEvent, to: MotionEvent): Boolean {
        val density = controller.resources.displayMetrics.density.coerceAtLeast(1f)
        if (!isSeeking) {
            val length = VideoInformation.getVideoLength()
            if (length <= 0L) return false
            isSeeking = true
            lastSeekX = to.x
            lastSeekEventTimeMs = to.eventTime
            smoothedSpeedDpPerSec = BASE_SPEED_DP_PER_SEC
            seekOffsetMs = 0f
            seekStartTimeMs = VideoInformation.getVideoTime().coerceIn(0L, length)
            seekVideoLengthMs = length
            seekTargetTimeMs = seekStartTimeMs
        } else {
            val deltaDp = (to.x - lastSeekX) / density
            val dtMs = max(1L, to.eventTime - lastSeekEventTimeMs)
            lastSeekX = to.x
            lastSeekEventTimeMs = to.eventTime

            val instantSpeedDpPerSec = abs(deltaDp) / (dtMs / 1000f)
            smoothedSpeedDpPerSec = smoothedSpeedDpPerSec * 0.65f + instantSpeedDpPerSec * 0.35f
            val speedFactor = (smoothedSpeedDpPerSec / BASE_SPEED_DP_PER_SEC).coerceIn(0.5f, 10f)
            val msPerDp = BASE_MS_PER_DP * speedFactor

            val minOffset = if (ClipRecordPatch.isRecording()) 0f else -seekStartTimeMs.toFloat()
            seekOffsetMs = (seekOffsetMs + deltaDp * msPerDp)
                .coerceIn(minOffset, (seekVideoLengthMs - seekStartTimeMs).toFloat())
            seekTargetTimeMs = (seekStartTimeMs + seekOffsetMs.toLong()).coerceIn(0L, seekVideoLengthMs)
        }
        controller.overlay.onSeekChanged(
            seekTargetTimeMs - seekStartTimeMs,
            seekTargetTimeMs,
            seekVideoLengthMs,
        )
        return true
    }

    private fun finishHorizontalSeek(commit: Boolean) {
        if (!isSeeking) return
        val target = seekTargetTimeMs
        isSeeking = false
        if (commit && seekVideoLengthMs > 0L) {
            VideoInformation.seekTo(target)
        }
    }

    private companion object {
        const val BASE_SPEED_DP_PER_SEC = 150f
        const val BASE_MS_PER_DP = 90f
    }

    override fun onScroll(
        from: MotionEvent?,
        to: MotionEvent,
        distanceX: Float,
        distanceY: Float,
    ): Boolean {
        if (from == null) {
            return false
        }

        // submit to swipe detector
        submitForSwipe(from, to, distanceX, distanceY)

        // call swipe callback if in a swipe
        return if (currentSwipe != SwipeDetector.SwipeDirection.NONE) {
            val consumed = onSwipe(
                from,
                to,
                distanceX.toDouble(),
                distanceY.toDouble(),
            )
            if (consumed) {
                didConsumeSwipe = true
            }

            // if the swipe was consumed, cancel downstream events once
            if (consumed && !didCancelDownstream) {
                didCancelDownstream = true
                MotionEvent.obtain(from).let {
                    it.action = MotionEvent.ACTION_CANCEL
                    controller.dispatchDownstreamTouchEvent(it)
                    it.recycle()
                }
            }

            consumed
        } else {
            false
        }
    }

    /**
     * should [submitTouchEvent] force- intercept all touch events?
     */
    abstract val shouldForceInterceptEvents: Boolean

    /**
     * check if provided motion event is in any active swipe zone?
     *
     * @param motionEvent the event to check
     * @return is the event in any active swipe zone?
     */
    abstract fun isInSwipeZone(motionEvent: MotionEvent): Boolean

    /**
     * check if provided motion event is in a vertical (volume/brightness) swipe zone.
     */
    open fun isInVerticalSwipeZone(motionEvent: MotionEvent): Boolean = false

    /**
     * check if a touch event should be dropped.
     * when a event is dropped, the gesture detector received a [MotionEvent.ACTION_CANCEL] event and the event is not consumed
     *
     * @param motionEvent the event to check
     * @return should the event be dropped?
     */
    abstract fun shouldDropMotion(motionEvent: MotionEvent): Boolean

    /**
     * handler for swipe events, once a swipe is detected.
     * the direction of the swipe can be accessed in [currentSwipe]
     *
     * @param from start event of the swipe
     * @param to end event of the swipe
     * @param distanceX the horizontal distance of the swipe
     * @param distanceY the vertical distance of the swipe
     * @return was the event consumed?
     */
    abstract fun onSwipe(
        from: MotionEvent,
        to: MotionEvent,
        distanceX: Double,
        distanceY: Double,
    ): Boolean
}
