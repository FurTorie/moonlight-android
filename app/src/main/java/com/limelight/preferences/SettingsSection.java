package com.limelight.preferences;

import androidx.annotation.DrawableRes;
import androidx.annotation.StringRes;

import com.limelight.R;

/**
 * Entries of the settings menu. Every PreferenceCategory of preferences.xml belongs to exactly one.
 */
enum SettingsSection {
    IMAGE(R.string.section_image, R.string.section_image_summary, R.drawable.ic_section_image,
            "group_image_quality", "group_image_display", "group_image_custom", "group_image_external"),
    SMOOTH(R.string.section_smooth, R.string.section_smooth_summary, R.drawable.ic_section_smooth,
            "group_smooth_pacing", "group_smooth_latency"),
    AUDIO(R.string.section_audio, R.string.section_audio_summary, R.drawable.ic_section_audio,
            "group_audio_output", "group_audio_microphone", "group_audio_camera"),
    GAMEPAD(R.string.section_gamepad, R.string.section_gamepad_summary, R.drawable.ic_section_gamepad,
            "group_gamepad_general", "group_gamepad_rumble", "group_gamepad_motion", "group_gamepad_mouse", "group_gamepad_compat"),
    TOUCH(R.string.section_touch, R.string.section_touch_summary, R.drawable.ic_section_touch,
            "group_touch_screen", "group_touch_sensitivity", "group_touch_mouse", "group_touch_trackpad"),
    KEYBOARD(R.string.section_keyboard, R.string.section_keyboard_summary, R.drawable.ic_section_keyboard,
            "group_keyboard_physical", "group_keyboard_screen", "group_keyboard_custom"),
    CONTROLS(R.string.section_controls, R.string.section_controls_summary, R.drawable.ic_section_controls,
            "category_onscreen_controls", "category_special_key_layout"),
    APP(R.string.section_app, R.string.section_app_summary, R.drawable.ic_section_app,
            "group_app_general", "group_app_stream", "group_app_clipboard"),
    STATS(R.string.section_stats, R.string.section_stats_summary, R.drawable.ic_section_stats,
            "group_stats_overlay", "group_stats_logs"),
    ABOUT(R.string.section_about, R.string.section_about_summary, R.drawable.ic_section_about,
            "group_about_help");

    @StringRes final int title;
    @StringRes final int summary;
    @DrawableRes final int icon;
    final String[] groups;

    SettingsSection(@StringRes int title, @StringRes int summary, @DrawableRes int icon, String... groups) {
        this.title = title;
        this.summary = summary;
        this.icon = icon;
        this.groups = groups;
    }

    boolean contains(String groupKey) {
        for (String group : groups) {
            if (group.equals(groupKey)) {
                return true;
            }
        }
        return false;
    }
}
