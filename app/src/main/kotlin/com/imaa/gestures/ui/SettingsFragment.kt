package com.imaa.gestures.ui

import android.content.SharedPreferences
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SeekBarPreference
import androidx.preference.SwitchPreferenceCompat
import com.imaa.gestures.R
import com.imaa.gestures.gesture.Settings as ImaaSettings

/**
 * Renders [R.xml.preferences].
 *
 * The Settings singleton is the source of truth — when SharedPreferences
 * changes, its registered listener pushes the new value onto its StateFlows,
 * which the foreground / accessibility services collect.
 *
 * For each gesture-action ListPreference we install a [SummaryProvider] that
 * shows the short gesture description (so the user understands which gesture
 * they're configuring) plus the currently selected action.
 */
class SettingsFragment : PreferenceFragmentCompat(),
    SharedPreferences.OnSharedPreferenceChangeListener {

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceManager.sharedPreferencesName = ImaaSettings.PREF_NAME
        setPreferencesFromResource(R.xml.preferences, rootKey)

        configureSmoothingSeekBar()
        configureDragActivationSeekBar()
        configureGestureActionPreferences()
        configureResetButton()
    }

    override fun onResume() {
        super.onResume()
        prefs().registerOnSharedPreferenceChangeListener(this)
    }

    override fun onPause() {
        super.onPause()
        prefs().unregisterOnSharedPreferenceChangeListener(this)
    }

    override fun onSharedPreferenceChanged(prefs: SharedPreferences?, key: String?) = Unit

    private fun configureSmoothingSeekBar() {
        val pref = findPreference<SeekBarPreference>(KEY_SMOOTHING_UI) ?: return
        pref.min = 1
        pref.max = 50
        val current = prefs().getFloat(
            ImaaSettings.KEY_FREE_SMOOTHING,
            ImaaSettings.DEFAULT_FREE_SMOOTHING_BETA,
        )
        pref.value = betaToProgress(current)
        pref.setOnPreferenceChangeListener { _, newValue ->
            val progress = (newValue as? Int) ?: return@setOnPreferenceChangeListener false
            prefs().edit()
                .putFloat(ImaaSettings.KEY_FREE_SMOOTHING, progressToBeta(progress))
                .apply()
            true
        }
    }

    private fun configureDragActivationSeekBar() {
        val pref = findPreference<SeekBarPreference>(KEY_DRAG_UI) ?: return
        pref.min = 40
        pref.max = 120
        val current = prefs().getFloat(
            ImaaSettings.KEY_DRAG_ACTIVATION,
            ImaaSettings.DEFAULT_DRAG_ACTIVATION_NORM,
        )
        pref.value = (current * 1000f).toInt().coerceIn(40, 120)
        pref.setOnPreferenceChangeListener { _, newValue ->
            val progress = (newValue as? Int) ?: return@setOnPreferenceChangeListener false
            prefs().edit()
                .putFloat(ImaaSettings.KEY_DRAG_ACTIVATION, progress / 1000f)
                .apply()
            true
        }
    }

    private fun configureGestureActionPreferences() {
        // Discrete gestures: use action_entries / action_values from the standard list.
        configureGestureMapping(
            key = ImaaSettings.KEY_ACTION_TAP,
            descriptionRes = R.string.gesture_tap_desc,
        )
        configureGestureMapping(
            key = ImaaSettings.KEY_ACTION_LONG_PRESS,
            descriptionRes = R.string.gesture_long_press_desc,
        )
        configureGestureMapping(
            key = ImaaSettings.KEY_ACTION_SECONDARY_TAP,
            descriptionRes = R.string.gesture_secondary_tap_desc,
        )
        configureGestureMapping(
            key = ImaaSettings.KEY_ACTION_BACK,
            descriptionRes = R.string.gesture_back_desc,
        )
        configureGestureMapping(
            key = ImaaSettings.KEY_ACTION_FLICK_UP,
            descriptionRes = R.string.gesture_flick_up_desc,
        )
        configureGestureMapping(
            key = ImaaSettings.KEY_ACTION_FLICK_DOWN,
            descriptionRes = R.string.gesture_flick_down_desc,
        )
        // Continuous (drag) gestures.
        configureGestureMapping(
            key = ImaaSettings.KEY_ACTION_PINCH_VERTICAL,
            descriptionRes = R.string.gesture_pinch_vertical_desc,
        )
        configureGestureMapping(
            key = ImaaSettings.KEY_ACTION_PINCH_HORIZONTAL,
            descriptionRes = R.string.gesture_pinch_horizontal_desc,
        )
        configureGestureMapping(
            key = ImaaSettings.KEY_ACTION_TWO_FINGER_HORIZONTAL,
            descriptionRes = R.string.gesture_two_finger_horizontal_desc,
        )
    }

    /**
     * Wire a [ListPreference] to display "<description>\nCurrent: <selected entry>"
     * as its summary. The summary updates automatically whenever the value changes.
     */
    private fun configureGestureMapping(key: String, descriptionRes: Int) {
        val pref = findPreference<ListPreference>(key) ?: return
        val description = getString(descriptionRes)
        // Build a custom summary combining the description and current selection.
        pref.summaryProvider = Preference.SummaryProvider<ListPreference> { p ->
            val entry = p.entry?.toString() ?: getString(R.string.action_none)
            getString(R.string.settings_action_summary_format, description, entry)
        }
    }

    private fun configureResetButton() {
        val pref = findPreference<Preference>(KEY_RESET) ?: return
        pref.setOnPreferenceClickListener {
            AlertDialog.Builder(requireContext())
                .setTitle(R.string.settings_reset_confirm_title)
                .setMessage(R.string.settings_reset_confirm_message)
                .setPositiveButton(R.string.settings_reset_confirm_yes) { _, _ -> resetToDefaults() }
                .setNegativeButton(R.string.settings_reset_confirm_no, null)
                .show()
            true
        }
    }

    private fun resetToDefaults() {
        prefs().edit()
            .putString(ImaaSettings.KEY_POINTER_MODE, ImaaSettings.DEFAULT_POINTER_MODE)
            .putFloat(ImaaSettings.KEY_FREE_SMOOTHING, ImaaSettings.DEFAULT_FREE_SMOOTHING_BETA)
            .putFloat(ImaaSettings.KEY_DRAG_ACTIVATION, ImaaSettings.DEFAULT_DRAG_ACTIVATION_NORM)
            .putBoolean(ImaaSettings.KEY_SHOW_HAND_LANDMARKS, ImaaSettings.DEFAULT_SHOW_HAND_LANDMARKS)
            .putString(ImaaSettings.KEY_ACTION_TAP, ImaaSettings.DEFAULT_ACTION_TAP.id)
            .putString(ImaaSettings.KEY_ACTION_LONG_PRESS, ImaaSettings.DEFAULT_ACTION_LONG_PRESS.id)
            .putString(ImaaSettings.KEY_ACTION_SECONDARY_TAP, ImaaSettings.DEFAULT_ACTION_SECONDARY_TAP.id)
            .putString(ImaaSettings.KEY_ACTION_BACK, ImaaSettings.DEFAULT_ACTION_BACK.id)
            .putString(ImaaSettings.KEY_ACTION_FLICK_UP, ImaaSettings.DEFAULT_ACTION_FLICK_UP.id)
            .putString(ImaaSettings.KEY_ACTION_FLICK_DOWN, ImaaSettings.DEFAULT_ACTION_FLICK_DOWN.id)
            .putString(ImaaSettings.KEY_ACTION_PINCH_VERTICAL, ImaaSettings.DEFAULT_ACTION_PINCH_VERTICAL.id)
            .putString(ImaaSettings.KEY_ACTION_PINCH_HORIZONTAL, ImaaSettings.DEFAULT_ACTION_PINCH_HORIZONTAL.id)
            .putString(ImaaSettings.KEY_ACTION_TWO_FINGER_HORIZONTAL, ImaaSettings.DEFAULT_ACTION_TWO_FINGER_HORIZONTAL.id)
            .apply()

        // Refresh the visible UI without recreating the fragment.
        findPreference<ListPreference>(ImaaSettings.KEY_POINTER_MODE)?.value =
            ImaaSettings.DEFAULT_POINTER_MODE
        findPreference<SeekBarPreference>(KEY_SMOOTHING_UI)?.value =
            betaToProgress(ImaaSettings.DEFAULT_FREE_SMOOTHING_BETA)
        findPreference<SeekBarPreference>(KEY_DRAG_UI)?.value =
            (ImaaSettings.DEFAULT_DRAG_ACTIVATION_NORM * 1000f).toInt()
        findPreference<SwitchPreferenceCompat>(ImaaSettings.KEY_SHOW_HAND_LANDMARKS)
            ?.isChecked = ImaaSettings.DEFAULT_SHOW_HAND_LANDMARKS

        findPreference<ListPreference>(ImaaSettings.KEY_ACTION_TAP)?.value =
            ImaaSettings.DEFAULT_ACTION_TAP.id
        findPreference<ListPreference>(ImaaSettings.KEY_ACTION_LONG_PRESS)?.value =
            ImaaSettings.DEFAULT_ACTION_LONG_PRESS.id
        findPreference<ListPreference>(ImaaSettings.KEY_ACTION_SECONDARY_TAP)?.value =
            ImaaSettings.DEFAULT_ACTION_SECONDARY_TAP.id
        findPreference<ListPreference>(ImaaSettings.KEY_ACTION_BACK)?.value =
            ImaaSettings.DEFAULT_ACTION_BACK.id
        findPreference<ListPreference>(ImaaSettings.KEY_ACTION_FLICK_UP)?.value =
            ImaaSettings.DEFAULT_ACTION_FLICK_UP.id
        findPreference<ListPreference>(ImaaSettings.KEY_ACTION_FLICK_DOWN)?.value =
            ImaaSettings.DEFAULT_ACTION_FLICK_DOWN.id
        findPreference<ListPreference>(ImaaSettings.KEY_ACTION_PINCH_VERTICAL)?.value =
            ImaaSettings.DEFAULT_ACTION_PINCH_VERTICAL.id
        findPreference<ListPreference>(ImaaSettings.KEY_ACTION_PINCH_HORIZONTAL)?.value =
            ImaaSettings.DEFAULT_ACTION_PINCH_HORIZONTAL.id
        findPreference<ListPreference>(ImaaSettings.KEY_ACTION_TWO_FINGER_HORIZONTAL)?.value =
            ImaaSettings.DEFAULT_ACTION_TWO_FINGER_HORIZONTAL.id

        Toast.makeText(requireContext(), R.string.settings_reset_done, Toast.LENGTH_SHORT).show()
    }

    private fun prefs(): SharedPreferences =
        requireContext().applicationContext
            .getSharedPreferences(ImaaSettings.PREF_NAME, 0)

    private fun progressToBeta(progress: Int): Float {
        val frac = (progress - 1).coerceAtLeast(0) / 49f
        return ImaaSettings.MIN_FREE_SMOOTHING_BETA +
            frac * (ImaaSettings.MAX_FREE_SMOOTHING_BETA - ImaaSettings.MIN_FREE_SMOOTHING_BETA)
    }

    private fun betaToProgress(beta: Float): Int {
        val span = ImaaSettings.MAX_FREE_SMOOTHING_BETA - ImaaSettings.MIN_FREE_SMOOTHING_BETA
        if (span <= 0f) return 1
        val frac = ((beta - ImaaSettings.MIN_FREE_SMOOTHING_BETA) / span).coerceIn(0f, 1f)
        return (1 + frac * 49f).toInt().coerceIn(1, 50)
    }

    private companion object {
        // SeekBar UI keys — distinct from the underlying float keys to keep
        // the integer-progress preference value separate from the float we
        // actually consume in the detector.
        const val KEY_SMOOTHING_UI = "free_smoothing_ui"
        const val KEY_DRAG_UI = "drag_activation_ui"
        const val KEY_RESET = "reset_defaults"
    }
}
