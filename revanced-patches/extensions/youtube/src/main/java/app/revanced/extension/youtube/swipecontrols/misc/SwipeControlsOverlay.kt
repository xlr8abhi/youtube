package app.revanced.extension.youtube.swipecontrols.misc

/**
 * Interface for all overlays for swipe controls
 */
interface SwipeControlsOverlay {
    /**
     * called when the currently set volume level was changed
     *
     * @param newVolume the new volume level
     * @param maximumVolume the maximum volume index
     */
    fun onVolumeChanged(newVolume: Int, maximumVolume: Int)

    /**
     * called when the currently set screen brightness was changed
     *
     * @param brightness the new screen brightness, in percent (range 0.0 - 100.0)
     */
    fun onBrightnessChanged(brightness: Double)

    /**
     * called when a horizontal seek gesture updates the target playback position
     *
     * @param deltaMillis relative seek offset in milliseconds (positive = forward, negative = backward)
     * @param targetMillis target playback position in milliseconds
     * @param durationMillis total video duration in milliseconds
     */
    fun onSeekChanged(deltaMillis: Long, targetMillis: Long, durationMillis: Long)

    /**
     * called when a new swipe-session has started
     */
    fun onEnterSwipeSession()
}
