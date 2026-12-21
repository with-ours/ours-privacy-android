package com.oursprivacy.android.opmetrics;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.os.Bundle;

import androidx.test.core.app.ApplicationProvider;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;

import java.util.ArrayList;
import java.util.List;

/**
 * Parity contract for the identity an opt-out leaves behind, and for default
 * properties and attribution, which live in memory for one launch.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
@LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
public class OptOutIdentityContractTest {

    private static final String TOKEN = "test-token-consent";
    private static final String PREFS_NAME = "com.oursprivacy.android.OursPrivacy";
    private static final long IDLE_TIMEOUT_MS = 5_000;

    private Context mContext;
    private final List<OursPrivacyAPI> mInstances = new ArrayList<>();

    @Before
    public void setUp() {
        mContext = ApplicationProvider.getApplicationContext();
        PackageInfo packageInfo = Shadows.shadowOf(mContext.getPackageManager())
                .getInternalMutablePackageInfo(mContext.getPackageName());
        if (packageInfo.applicationInfo.metaData == null) {
            packageInfo.applicationInfo.metaData = new Bundle();
        }
        packageInfo.applicationInfo.metaData.putInt(
                "com.oursprivacy.android.Config.FlushInterval", 60_000);
        preferences().edit().clear().commit();
        AnalyticsMessages.sTestRemoteService = new CapturingRemoteService();
    }

    @After
    public void tearDown() {
        try {
            for (OursPrivacyAPI op : mInstances) op.shutdownForTests();
        } finally {
            mInstances.clear();
            AnalyticsMessages.sTestRemoteService = null;
        }
    }

    @Test
    public void pc05_eventsAfterAnOptOutRotationAreManuallySet() throws Exception {
        OursPrivacyAPI op = launch(OursPrivacyInitOptions.builder().build());
        String before = op.getVisitorId();
        op.optOutTracking();
        assertNotEquals(before, op.getVisitorId());

        op.optInTracking();
        op.track("after_opt_in");
        assertTrue(op.awaitWorkerIdle(IDLE_TIMEOUT_MS));
        assertTrue(queuedEvent("after_opt_in").getBoolean("_is_manually_set_id"));
        restart(op);

        OursPrivacyAPI restarted = launch(OursPrivacyInitOptions.builder().build());
        restarted.track("after_restart");
        assertTrue(restarted.awaitWorkerIdle(IDLE_TIMEOUT_MS));
        assertTrue(queuedEvent("after_restart").getBoolean("_is_manually_set_id"));
    }

    @Test
    public void pc06_defaultPropertiesAndAttributionAreGoneAfterARestart() throws Exception {
        OursPrivacyAPI op = launch(OursPrivacyInitOptions.builder()
                .initialURL("https://example.com/?utm_source=spring")
                .defaultEventProperties(new JSONObject().put("plan", "trial"))
                .defaultUserCustomProperties(new JSONObject().put("tier", "gold"))
                .defaultUserConsentProperties(new JSONObject().put("ads", true))
                .build());
        op.track("first_launch");
        assertTrue(op.awaitWorkerIdle(IDLE_TIMEOUT_MS));
        String first = queuedEvent("first_launch").toString();
        for (String value : new String[]{"trial", "gold", "ads", "spring"}) {
            assertTrue(value + " is sent in the launch that set it", first.contains(value));
        }
        assertNothingStored();
        restart(op);

        assertSecondLaunchSendsNoDefaults();
    }

    @Test
    public void pc06_defaultsStoredByAnOlderVersionAreDeletedAndNotSent() throws Exception {
        preferences().edit()
                .putString("visitor_id", "existing-visitor")
                .putString("default_event_properties", "{\"plan\":\"trial\"}")
                .putString("default_user_custom_properties", "{\"tier\":\"gold\"}")
                .putString("default_user_consent_properties", "{\"ads\":true}")
                .putString("attribution_default_properties", "{\"utm_source\":\"spring\"}")
                .commit();

        assertSecondLaunchSendsNoDefaults();
        assertNothingStored();
        assertEquals("existing-visitor", preferences().getString("visitor_id", null));
    }

    private void assertSecondLaunchSendsNoDefaults() throws Exception {
        OursPrivacyAPI op = launch(OursPrivacyInitOptions.builder().build());
        op.track("second_launch");
        assertTrue(op.awaitWorkerIdle(IDLE_TIMEOUT_MS));
        String event = queuedEvent("second_launch").toString();
        for (String value : new String[]{"trial", "gold", "ads", "spring"}) {
            assertFalse(value + " came back after a restart", event.contains(value));
        }
    }

    private void assertNothingStored() {
        for (String key : new String[]{"default_event_properties", "default_user_custom_properties",
                "default_user_consent_properties", "attribution_default_properties"}) {
            assertFalse(key + " is stored", preferences().contains(key));
        }
    }

    private OursPrivacyAPI launch(OursPrivacyInitOptions options) {
        OursPrivacyAPI op = new OursPrivacyAPI(mContext);
        mInstances.add(op);
        op.initialize(TOKEN, options);
        return op;
    }

    private static void restart(OursPrivacyAPI op) {
        assertTrue(op.awaitWorkerIdle(IDLE_TIMEOUT_MS));
        op.shutdownForTests();
    }

    private SharedPreferences preferences() {
        return mContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    private JSONArray queue() throws Exception {
        return new JSONArray(preferences().getString("event_queue", "[]"));
    }

    private JSONObject queuedEvent(String eventName) throws Exception {
        JSONArray queue = queue();
        for (int i = 0; i < queue.length(); i++) {
            if (eventName.equals(queue.getJSONObject(i).getString("event"))) {
                return queue.getJSONObject(i);
            }
        }
        throw new AssertionError("no queued " + eventName);
    }
}
