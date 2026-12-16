package com.imaa.gestures.gesture

/**
 * Discrete actions that can be assigned to a one-shot gesture (Tap, LongPress,
 * SecondaryTap, Back, Flick UP, Flick DOWN). Persisted by [id].
 */
enum class GestureAction(val id: String) {
    NONE("none"),
    TAP("tap"),
    LONG_PRESS("long_press"),
    BACK("back"),
    HOME("home"),
    RECENTS("recents"),
    NOTIFICATIONS("notifications"),
    QUICK_SETTINGS("quick_settings"),
    POWER_DIALOG("power_dialog"),
    LOCK_SCREEN("lock_screen"),
    SCREENSHOT("screenshot"),
    PLAY_PAUSE("play_pause"),
    NEXT_TRACK("next_track"),
    PREV_TRACK("prev_track"),
    VOLUME_UP("volume_up"),
    VOLUME_DOWN("volume_down"),
    SWIPE_UP("swipe_up"),
    SWIPE_DOWN("swipe_down"),
    SWIPE_LEFT("swipe_left"),
    SWIPE_RIGHT("swipe_right");

    companion object {
        fun fromId(id: String?): GestureAction =
            values().firstOrNull { it.id == id } ?: NONE
    }
}

/**
 * Continuous behaviours that can be assigned to a drag gesture (pinch + drag).
 * Each behaviour interprets the locked drag axis differently:
 *   VOLUME           — vertical: up raises, down lowers
 *   SEEK             — horizontal: right fast-forward, left rewind
 *   SCROLL           — vertical: continuous fling loop
 *   SWIPE_HORIZONTAL — horizontal: continuous left/right swipe loop
 */
enum class ContinuousAction(val id: String) {
    NONE("none"),
    VOLUME("volume"),
    SEEK("seek"),
    SCROLL("scroll"),
    SWIPE_HORIZONTAL("swipe_horizontal");

    companion object {
        fun fromId(id: String?): ContinuousAction =
            values().firstOrNull { it.id == id } ?: NONE
    }
}
