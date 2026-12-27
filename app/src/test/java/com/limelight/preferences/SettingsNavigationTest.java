package com.limelight.preferences;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;

import androidx.preference.Preference;
import androidx.preference.PreferenceGroup;

import com.limelight.R;
import com.limelight.shadows.ShadowMoonBridge;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, shadows = {ShadowMoonBridge.class}, application = android.app.Application.class)
public class SettingsNavigationTest {
    private StreamSettings activity;
    private StreamSettings.SettingsFragment fragment;

    private void open() {
        ActivityController<StreamSettings> controller = Robolectric.buildActivity(StreamSettings.class).setup();
        activity = controller.get();
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        fragment = (StreamSettings.SettingsFragment) activity.getSupportFragmentManager().findFragmentById(R.id.stream_settings);
        assertNotNull(fragment);
    }

    private boolean isShown(String key) {
        Preference preference = fragment.findPreference(key);
        assertNotNull(key, preference);
        return preference.isVisible() && preference.getParent().isVisible();
    }

    private void click(int index) {
        LinearLayout sections = activity.findViewById(R.id.settings_sections);
        sections.getChildAt(index).performClick();
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
    }

    @Test
    @Config(qualifiers = "w1100dp-h700dp")
    public void everyGroupBelongsToExactlyOneSection() {
        open();
        PreferenceGroup screen = fragment.getPreferenceScreen();
        for (int i = 0; i < screen.getPreferenceCount(); i++) {
            String key = screen.getPreference(i).getKey();
            int owners = 0;
            for (SettingsSection section : SettingsSection.values()) {
                owners += section.contains(key) ? 1 : 0;
            }
            assertEquals(key, 1, owners);
        }
    }

    @Test
    @Config(qualifiers = "w1100dp-h700dp")
    public void tabletShowsSectionsBesideTheirSettings() {
        open();
        assertEquals(View.VISIBLE, activity.findViewById(R.id.settings_navigation).getVisibility());
        assertTrue(isShown("list_resolution"));
        assertFalse(isShown("checkbox_enable_microphone"));

        click(SettingsSection.AUDIO.ordinal());
        assertFalse(isShown("list_resolution"));
        assertTrue(isShown("checkbox_enable_microphone"));
        assertFalse(fragment.goBack());
    }

    @Test
    @Config(qualifiers = "w400dp-h800dp")
    public void phoneOpensOneSectionAtATime() {
        open();
        assertEquals(View.GONE, activity.findViewById(R.id.settings_content).getVisibility());

        click(SettingsSection.GAMEPAD.ordinal());
        assertEquals(View.GONE, activity.findViewById(R.id.settings_navigation).getVisibility());
        assertTrue(isShown("seekbar_deadzone"));

        assertTrue(fragment.goBack());
        assertEquals(View.VISIBLE, activity.findViewById(R.id.settings_navigation).getVisibility());
        assertFalse(fragment.goBack());
    }

    @Test
    @Config(qualifiers = "w400dp-h800dp")
    public void searchCoversEverySectionAndCanBeCleared() {
        open();
        EditText search = activity.findViewById(R.id.settings_search);
        search.setText("MICROPHONE");
        assertTrue(isShown("checkbox_enable_microphone"));
        assertFalse(isShown("list_resolution"));

        search.setText("zzzz");
        assertEquals(View.VISIBLE, activity.findViewById(R.id.settings_no_result).getVisibility());

        assertTrue(fragment.goBack());
        assertEquals(View.GONE, activity.findViewById(R.id.settings_content).getVisibility());
    }

    @Test
    @Config(qualifiers = "w1100dp-h700dp")
    public void currentValuesAreShown() {
        open();
        assertTrue(fragment.findPreference("list_fps").getSummary().toString().startsWith("60"));
        String bitrate = ((SeekBarPreference) fragment.findPreference("seekbar_bitrate_kbps")).getValueText();
        assertTrue(fragment.findPreference("seekbar_bitrate_kbps").getSummary().toString().startsWith(bitrate));
    }

    @Test
    public void searchIgnoresCaseAndAccents() {
        assertEquals("debit video", SettingsNavigator.normalize("Débit VIDÉO"));
    }
}
