package app.revanced.extension.youtube.swipecontrols.controller.gesture

import android.view.MotionEvent
import app.revanced.extension.youtube.swipecontrols.SwipeControlsHostActivity
import app.revanced.extension.youtube.swipecontrols.controller.gesture.core.BaseGestureController
import app.revanced.extension.youtube.swipecontrols.controller.gesture.core.SwipeDetector
import app.revanced.extension.youtube.swipecontrols.misc.contains
import app.revanced.extension.youtube.swipecontrols.misc.toPoint

/**
 * provides the press-to-swipe (PtS) swipe controls experience
 *
 * @param controller reference to the main swipe controller
 */
class PressToSwipeController(
    private val controller: SwipeControlsHostActivity,
) : BaseGestureController(controller) {
    /**
     * monitors if the user is currently in a swipe session.
     */
    private var isInSwipeSession = false

    override val shouldForceInterceptEvents: Boolean
        get() = isInSwipeSession && didConsumeSwipe && (
            currentSwipe == SwipeDetector.SwipeDirection.VERTICAL ||
                currentSwipe == SwipeDetector.SwipeDirection.HORIZONTAL
            )

    override fun shouldDropMotion(motionEvent: MotionEvent): Boolean = false

    override fun isInSwipeZone(motionEvent: MotionEvent): Boolean =
        motionEvent.toPoint() in controller.zones.playerArea

    override fun isInVerticalSwipeZone(motionEvent: MotionEvent): Boolean {
        val inVolumeZone = controller.config.enableVolumeControls &&
            (motionEvent.toPoint() in controller.zones.volume)
        val inBrightnessZone = controller.config.enableBrightnessControl &&
            (motionEvent.toPoint() in controller.zones.brightness)
        return inVolumeZone || inBrightnessZone
    }

    override fun onUp(motionEvent: MotionEvent) {
        super.onUp(motionEvent)
        isInSwipeSession = false
    }

    override fun onLongPress(motionEvent: MotionEvent) {
        // enter swipe session with feedback
        isInSwipeSession = true
        controller.overlay.onEnterSwipeSession()

        // send GestureDetector a ACTION_CANCEL event so it will handle further events
        motionEvent.action = MotionEvent.ACTION_CANCEL
        detector.onTouchEvent(motionEvent)
    }

    override fun onSwipe(
        from: MotionEvent,
        to: MotionEvent,
        distanceX: Double,
        distanceY: Double,
    ): Boolean {
        if (!isInSwipeSession) return false
        return when (currentSwipe) {
            SwipeDetector.SwipeDirection.HORIZONTAL ->
                if (from.toPoint() in controller.zones.playerArea) {
                    updateHorizontalSeek(from, to)
                } else {
                    false
                }
            SwipeDetector.SwipeDirection.VERTICAL -> when (from.toPoint()) {
                in controller.zones.volume -> {
                    scrollVolume(distanceY)
                    true
                }
                in controller.zones.brightness -> {
                    scrollBrightness(distanceY)
                    true
                }
                else -> false
            }
            else -> false
        }
    }
}
