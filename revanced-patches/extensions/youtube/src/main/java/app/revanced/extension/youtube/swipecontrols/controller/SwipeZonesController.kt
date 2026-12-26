package app.revanced.extension.youtube.swipecontrols.controller

import android.app.Activity
import android.util.TypedValue
import android.view.ViewGroup
import app.revanced.extension.shared.ResourceType
import app.revanced.extension.shared.Utils
import app.revanced.extension.youtube.shared.PlayerType
import app.revanced.extension.youtube.swipecontrols.misc.Rectangle
import app.revanced.extension.youtube.swipecontrols.misc.applyDimension
import java.lang.ref.WeakReference
import kotlin.math.min

/**
 * Y- Axis:
 * -------- 0
 *        ^
 * dead   | 40dp
 *        v
 * -------- yDeadTop
 *        ^
 * swipe  |
 *        v
 * -------- yDeadBtm
 *        ^
 * dead   | 80dp
 *        v
 * -------- screenHeight
 *
 * X- Axis:
 *  0    xBrigStart    xBrigEnd    xVolStart     xVolEnd   screenWidth
 *  |          |            |          |            |          |
 *  |  sideDead|    1/3     |    1/3   |    1/3     | sideDead |
 *  | <------> |  <------>  | <------> |  <------>  | <------> |
 *  |   dead   | brightness |  middle  |   volume   |   dead   |
 *             | <--------------------------------> |
 *                              1/1
 */
@Suppress("PrivatePropertyName")
class SwipeZonesController(
    private val host: Activity,
    private val fallbackScreenRect: () -> Rectangle,
) {
    /**
     * 20dp, in pixels
     */
    private val _20dp = 20.applyDimension(host, TypedValue.COMPLEX_UNIT_DIP)

    /**
     * 40dp, in pixels
     */
    private val _40dp = 40.applyDimension(host, TypedValue.COMPLEX_UNIT_DIP)

    /**
     * 80dp, in pixels
     */
    private val _80dp = 80.applyDimension(host, TypedValue.COMPLEX_UNIT_DIP)

    /**
     * id for R.id.player_view
     */
    private val playerViewId = Utils.getResourceIdentifier(
        host, ResourceType.ID, "player_view")

    /**
     * reference to R.id.player_view
     */
    private var playerViewRef: WeakReference<ViewGroup> = WeakReference(null)

    private val windowLocation = IntArray(2)

    /**
     * rectangle of the area that is effectively usable for swipe controls
     */
    private val effectiveSwipeRect: Rectangle
        get() {
            val p = computePlayerRect() ?: fallbackScreenRect()
            val isFullscreen = PlayerType.current == PlayerType.WATCH_WHILE_FULLSCREEN
            val sideDead = if (isFullscreen) _20dp else 0
            val topDead = if (isFullscreen) _40dp else min(_20dp, p.height / 6)
            val bottomDead = if (isFullscreen) _80dp else min(_20dp, p.height / 6)
            return Rectangle(
                p.x + sideDead,
                p.y + topDead,
                (p.width - sideDead * 2).coerceAtLeast(0),
                (p.height - topDead - bottomDead).coerceAtLeast(0),
            )
        }

    /**
     * the full usable rectangle of the player (for horizontal seek gestures)
     */
    val playerArea: Rectangle
        get() = effectiveSwipeRect

    /**
     * the raw window-coordinate rectangle of the player view, or null if not visible
     */
    fun playerWindowRect(): Rectangle? = computePlayerRect()

    /**
     * the rectangle of the volume control zone
     */
    val volume: Rectangle
        get() {
            val eRect = effectiveSwipeRect
            val zoneWidth = eRect.width / 3
            return Rectangle(
                eRect.right - zoneWidth,
                eRect.top,
                zoneWidth,
                eRect.height,
            )
        }

    /**
     * the rectangle of the screen brightness control zone
     */
    val brightness: Rectangle
        get() {
            val eRect = effectiveSwipeRect
            val zoneWidth = eRect.width / 3
            return Rectangle(
                eRect.left,
                eRect.top,
                zoneWidth,
                eRect.height,
            )
        }

    private fun computePlayerRect(): Rectangle? {
        var playerView = playerViewRef.get()
        if (playerView == null || !playerView.isAttachedToWindow) {
            playerView = host.findViewById(playerViewId)
            if (playerView != null) {
                playerViewRef = WeakReference(playerView)
            }
        }
        val pv = playerView ?: return null
        if (!pv.isShown || pv.width <= 0 || pv.height <= 0) return null

        pv.getLocationInWindow(windowLocation)
        val surface = pv.getChildAt(0)
        val width = if (surface != null && surface.width > 0) {
            val playerWidthWithPadding = surface.width + (surface.x.toInt() * 2)
            min(pv.width, playerWidthWithPadding)
        } else {
            pv.width
        }
        return Rectangle(
            windowLocation[0],
            windowLocation[1],
            width,
            pv.height,
        )
    }
}
