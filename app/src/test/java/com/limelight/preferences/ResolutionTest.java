package com.limelight.preferences;

import static org.junit.Assert.assertEquals;

import android.content.Context;

import androidx.preference.PreferenceManager;
import androidx.test.core.app.ApplicationProvider;

import com.limelight.shadows.ShadowMoonBridge;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = android.app.Application.class, shadows = ShadowMoonBridge.class)
public class ResolutionTest {
    private static void assertResolution(String stored, int width, int height) {
        Context context = ApplicationProvider.getApplicationContext();
        PreferenceManager.getDefaultSharedPreferences(context).edit()
                .putString(PreferenceConfiguration.RESOLUTION_PREF_STRING, stored).commit();
        PreferenceConfiguration config = PreferenceConfiguration.readPreferences(context);
        assertEquals(width, config.width);
        assertEquals(height, config.height);
    }

    @Test
    public void oddDimensionsAreRoundedDownForTheEncoder() {
        assertResolution("3039x1440", 3038, 1440);
        assertResolution("1440x3039", 1440, 3038);
    }

    @Test
    public void evenDimensionsAreKept() {
        assertResolution("2560x1600", 2560, 1600);
    }
}
