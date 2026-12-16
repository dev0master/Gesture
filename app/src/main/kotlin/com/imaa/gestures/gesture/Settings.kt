package com.imaa.gestures.gesture

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * App-wide preference store. Backed by [SharedPreferences] but exposed as
 * [StateFlow]s so the live foreground service can react to changes from the
 * Settings screen without restarting.
 *
 * Initialize once from [com.imaa.gestures.ImaaApplication.onCreate] before
 * any consumer reads. Subsequent calls are cheap no-ops.
 */
object Settings {

    enum class PointerMode { ANCHORED, FREE }

    // ---- Defaults & ranges ----
    const val DEFAULT_POINTER_MODE = "anchored"
    const val DEFAULT_FREE_SMOOTHING_BETA = 0.007f
    const val MIN_FREE_SMOOTHING_BETA = 0.001f
    const val MAX_FREE_SMOOTHING_BETA = 0.05f
    const val DEFAULT_DRAG_ACTIVATION_NORM = 0.06f
    const val MIN_DRAG_ACTIVATION_NORM = 0.04f
    const val MAX_DRAG_ACTIVATION_NORM = 0.12f
    const val DEFAULT_SHOW_HAND_LANDMARKS = true

    // ---- Default action mappings (preserve current behaviour) ----
    val DEFAULT_ACTION_TAP = GestureAction.TAP
    val DEFAULT_ACTION_LONG_PRESS = GestureAction.LONG_PRESS
    val DEFAULT_ACTION_SECONDARY_TAP = GestureAction.NONE
    val DEFAULT_ACTION_BACK = GestureAction.BACK
    val DEFAULT_ACTION_FLICK_UP = GestureAction.SWIPE_UP
    val DEFAULT_ACTION_FLICK_DOWN = GestureAction.SWIPE_DOWN
    val DEFAULT_ACTION_PINCH_VERTICAL = ContinuousAction.VOLUME
    val DEFAULT_ACTION_PINCH_HORIZONTAL = ContinuousAction.SEEK
    val DEFAULT_ACTION_TWO_FINGER_HORIZONTAL = ContinuousAction.SWIPE_HORIZONTAL

    // ---- Backing flows ----
    private val _pointerMode = MutableStateFlow(PointerMode.ANCHORED)
    val pointerMode: StateFlow<PointerMode> = _pointerMode.asStateFlow()

    private val _freeSmoothingBeta = MutableStateFlow(DEFAULT_FREE_SMOOTHING_BETA)
    val freeSmoothingBeta: StateFlow<Float> = _freeSmoothingBeta.asStateFlow()

    private val _dragActivationNorm = MutableStateFlow(DEFAULT_DRAG_ACTIVATION_NORM)
    val dragActivationNorm: StateFlow<Float> = _dragActivationNorm.asStateFlow()

    private val _showHandLandmarks = MutableStateFlow(DEFAULT_SHOW_HAND_LANDMARKS)
    val showHandLandmarks: StateFlow<Boolean> = _showHandLandmarks.asStateFlow()

    // ---- Action mapping flows ----
    private val _tapAction = MutableStateFlow(DEFAULT_ACTION_TAP)
    val tapAction: StateFlow<GestureAction> = _tapAction.asStateFlow()

    private val _longPressAction = MutableStateFlow(DEFAULT_ACTION_LONG_PRESS)
    val longPressAction: StateFlow<GestureAction> = _longPressAction.asStateFlow()

    private val _secondaryTapAction = MutableStateFlow(DEFAULT_ACTION_SECONDARY_TAP)
    val secondaryTapAction: StateFlow<GestureAction> = _secondaryTapAction.asStateFlow()

    private val _backAction = MutableStateFlow(DEFAULT_ACTION_BACK)
    val backAction: StateFlow<GestureAction> = _backAction.asStateFlow()

    private val _flickUpAction = MutableStateFlow(DEFAULT_ACTION_FLICK_UP)
    val flickUpAction: StateFlow<GestureAction> = _flickUpAction.asStateFlow()

    private val _flickDownAction = MutableStateFlow(DEFAULT_ACTION_FLICK_DOWN)
    val flickDownAction: StateFlow<GestureAction> = _flickDownAction.asStateFlow()

    private val _pinchVerticalAction = MutableStateFlow(DEFAULT_ACTION_PINCH_VERTICAL)
    val pinchVerticalAction: StateFlow<ContinuousAction> = _pinchVerticalAction.asStateFlow()

    private val _pinchHorizontalAction = MutableStateFlow(DEFAULT_ACTION_PINCH_HORIZONTAL)
    val pinchHorizontalAction: StateFlow<ContinuousAction> = _pinchHorizontalAction.asStateFlow()

    private val _twoFingerHorizontalAction = MutableStateFlow(DEFAULT_ACTION_TWO_FINGER_HORIZONTAL)
    val twoFingerHorizontalAction: StateFlow<ContinuousAction> = _twoFingerHorizontalAction.asStateFlow()

    @Volatile private var initialized: Boolean = false

    fun init(context: Context) {
        if (initialized) return
        initialized = true
        val prefs = prefs(context)
        _pointerMode.value = readPointerMode(prefs)
        _freeSmoothingBeta.value = readSmoothing(prefs)
        _dragActivationNorm.value = readDragActivation(prefs)
        _showHandLandmarks.value = readShowLandmarks(prefs)
        _tapAction.value = readDiscrete(prefs, KEY_ACTION_TAP, DEFAULT_ACTION_TAP)
        _longPressAction.value = readDiscrete(prefs, KEY_ACTION_LONG_PRESS, DEFAULT_ACTION_LONG_PRESS)
        _secondaryTapAction.value = readDiscrete(prefs, KEY_ACTION_SECONDARY_TAP, DEFAULT_ACTION_SECONDARY_TAP)
        _backAction.value = readDiscrete(prefs, KEY_ACTION_BACK, DEFAULT_ACTION_BACK)
        _flickUpAction.value = readDiscrete(prefs, KEY_ACTION_FLICK_UP, DEFAULT_ACTION_FLICK_UP)
        _flickDownAction.value = readDiscrete(prefs, KEY_ACTION_FLICK_DOWN, DEFAULT_ACTION_FLICK_DOWN)
        _pinchVerticalAction.value = readContinuous(prefs, KEY_ACTION_PINCH_VERTICAL, DEFAULT_ACTION_PINCH_VERTICAL)
        _pinchHorizontalAction.value = readContinuous(prefs, KEY_ACTION_PINCH_HORIZONTAL, DEFAULT_ACTION_PINCH_HORIZONTAL)
        _twoFingerHorizontalAction.value = readContinuous(prefs, KEY_ACTION_TWO_FINGER_HORIZONTAL, DEFAULT_ACTION_TWO_FINGER_HORIZONTAL)

        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    fun setPointerMode(context: Context, mode: PointerMode) {
        prefs(context).edit { putString(KEY_POINTER_MODE, mode.toPrefValue()) }
    }

    fun setFreeSmoothingBeta(context: Context, beta: Float) {
        prefs(context).edit {
            putFloat(KEY_FREE_SMOOTHING, beta.coerceIn(MIN_FREE_SMOOTHING_BETA, MAX_FREE_SMOOTHING_BETA))
        }
    }

    fun setDragActivationNorm(context: Context, value: Float) {
        prefs(context).edit {
            putFloat(KEY_DRAG_ACTIVATION, value.coerceIn(MIN_DRAG_ACTIVATION_NORM, MAX_DRAG_ACTIVATION_NORM))
        }
    }

    fun setShowHandLandmarks(context: Context, enabled: Boolean) {
        prefs(context).edit { putBoolean(KEY_SHOW_HAND_LANDMARKS, enabled) }
    }

    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { p, key ->
        when (key) {
            KEY_POINTER_MODE -> _pointerMode.value = readPointerMode(p)
            KEY_FREE_SMOOTHING -> _freeSmoothingBeta.value = readSmoothing(p)
            KEY_DRAG_ACTIVATION -> _dragActivationNorm.value = readDragActivation(p)
            KEY_SHOW_HAND_LANDMARKS -> _showHandLandmarks.value = readShowLandmarks(p)
            KEY_ACTION_TAP -> _tapAction.value = readDiscrete(p, KEY_ACTION_TAP, DEFAULT_ACTION_TAP)
            KEY_ACTION_LONG_PRESS -> _longPressAction.value = readDiscrete(p, KEY_ACTION_LONG_PRESS, DEFAULT_ACTION_LONG_PRESS)
            KEY_ACTION_SECONDARY_TAP -> _secondaryTapAction.value = readDiscrete(p, KEY_ACTION_SECONDARY_TAP, DEFAULT_ACTION_SECONDARY_TAP)
            KEY_ACTION_BACK -> _backAction.value = readDiscrete(p, KEY_ACTION_BACK, DEFAULT_ACTION_BACK)
            KEY_ACTION_FLICK_UP -> _flickUpAction.value = readDiscrete(p, KEY_ACTION_FLICK_UP, DEFAULT_ACTION_FLICK_UP)
            KEY_ACTION_FLICK_DOWN -> _flickDownAction.value = readDiscrete(p, KEY_ACTION_FLICK_DOWN, DEFAULT_ACTION_FLICK_DOWN)
            KEY_ACTION_PINCH_VERTICAL -> _pinchVerticalAction.value = readContinuous(p, KEY_ACTION_PINCH_VERTICAL, DEFAULT_ACTION_PINCH_VERTICAL)
            KEY_ACTION_PINCH_HORIZONTAL -> _pinchHorizontalAction.value = readContinuous(p, KEY_ACTION_PINCH_HORIZONTAL, DEFAULT_ACTION_PINCH_HORIZONTAL)
            KEY_ACTION_TWO_FINGER_HORIZONTAL -> _twoFingerHorizontalAction.value = readContinuous(p, KEY_ACTION_TWO_FINGER_HORIZONTAL, DEFAULT_ACTION_TWO_FINGER_HORIZONTAL)
        }
    }

    private fun readPointerMode(p: SharedPreferences): PointerMode =
        when (p.getString(KEY_POINTER_MODE, DEFAULT_POINTER_MODE)) {
            "free" -> PointerMode.FREE
            else -> PointerMode.ANCHORED
        }

    private fun readSmoothing(p: SharedPreferences): Float =
        p.getFloat(KEY_FREE_SMOOTHING, DEFAULT_FREE_SMOOTHING_BETA)
            .coerceIn(MIN_FREE_SMOOTHING_BETA, MAX_FREE_SMOOTHING_BETA)

    private fun readDragActivation(p: SharedPreferences): Float =
        p.getFloat(KEY_DRAG_ACTIVATION, DEFAULT_DRAG_ACTIVATION_NORM)
            .coerceIn(MIN_DRAG_ACTIVATION_NORM, MAX_DRAG_ACTIVATION_NORM)

    private fun readShowLandmarks(p: SharedPreferences): Boolean =
        p.getBoolean(KEY_SHOW_HAND_LANDMARKS, DEFAULT_SHOW_HAND_LANDMARKS)

    private fun readDiscrete(
        p: SharedPreferences,
        key: String,
        default: GestureAction,
    ): GestureAction = GestureAction.fromId(p.getString(key, default.id))

    private fun readContinuous(
        p: SharedPreferences,
        key: String,
        default: ContinuousAction,
    ): ContinuousAction = ContinuousAction.fromId(p.getString(key, default.id))

    private fun PointerMode.toPrefValue(): String = when (this) {
        PointerMode.FREE -> "free"
        PointerMode.ANCHORED -> "anchored"
    }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    const val PREF_NAME = "imaa_settings"
    const val KEY_POINTER_MODE = "pointer_mode"
    const val KEY_FREE_SMOOTHING = "free_smoothing_beta"
    const val KEY_DRAG_ACTIVATION = "drag_activation_norm"
    const val KEY_SHOW_HAND_LANDMARKS = "show_hand_landmarks"

    const val KEY_ACTION_TAP = "action_tap"
    const val KEY_ACTION_LONG_PRESS = "action_long_press"
    const val KEY_ACTION_SECONDARY_TAP = "action_secondary_tap"
    const val KEY_ACTION_BACK = "action_back"
    const val KEY_ACTION_FLICK_UP = "action_flick_up"
    const val KEY_ACTION_FLICK_DOWN = "action_flick_down"
    const val KEY_ACTION_PINCH_VERTICAL = "action_pinch_vertical"
    const val KEY_ACTION_PINCH_HORIZONTAL = "action_pinch_horizontal"
    const val KEY_ACTION_TWO_FINGER_HORIZONTAL = "action_two_finger_horizontal"
}
