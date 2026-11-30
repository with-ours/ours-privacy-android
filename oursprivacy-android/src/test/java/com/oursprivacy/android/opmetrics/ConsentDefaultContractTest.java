package com.oursprivacy.android.opmetrics;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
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
 * Parity contract for consent defaults. {@code optedOutByDefault(true)} is a soft
 * default recomputed on every launch; only an explicit {@code optOutTracking()} or
 * {@code optInTracking()} is stored and survives a restart.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
@LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
public class ConsentDefaultContractTest {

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
    public void pc01_defaultOptOutKeepsConfiguredVisitorIdAndDefaultsAndQueuesNothing()
            throws Exception {
        OursPrivacyAPI op = launch(OursPrivacyInitOptions.builder()
                .optedOutByDefault(true)
                .visitorId("configured-visitor")
                .defaultEventProperties(new JSONObject().put("plan", "trial"))
                .build());

        assertTrue(op.hasOptedOutTracking());
        assertEquals("configured-visitor", op.getVisitorId());
        op.track("while_opted_out");
        assertTrue(op.awaitWorkerIdle(IDLE_TIMEOUT_MS));
        assertEquals("nothing is queued while opted out by default", 0, queue().length());
        assertTrue("configured default event properties are kept",
                preferences().getString("default_event_properties", "").contains("trial"));

        op.optInTracking();
        op.track("after_opt_in");
        assertTrue(op.awaitWorkerIdle(IDLE_TIMEOUT_MS));
        JSONObject event = queuedEvent("after_opt_in");
        assertEquals("configured-visitor", event.getString("visitor_id"));
        assertEquals("trial", event.getJSONObject("eventProperties").getString("plan"));
    }

    @Test
    public void pc02_defaultOptOutIsNotStoredAndTheNextLaunchWithTheOptionOffIsOptedIn()
            throws Exception {
        OursPrivacyAPI install = launch(OursPrivacyInitOptions.builder().build());
        String visitorId = install.getVisitorId();
        restart(install);

        OursPrivacyAPI defaulted = launch(OursPrivacyInitOptions.builder()
                .optedOutByDefault(true).build());
        assertTrue(defaulted.hasOptedOutTracking());
        assertEquals("the default opt-out does not rotate the visitor ID",
                visitorId, defaulted.getVisitorId());
        assertFalse("the default opt-out is not stored", preferences().contains("opt_out"));
        restart(defaulted);

        OursPrivacyAPI next = launch(OursPrivacyInitOptions.builder()
                .optedOutByDefault(false).build());
        assertFalse("the next launch with the option off is opted in",
                next.hasOptedOutTracking());
        assertEquals(visitorId, next.getVisitorId());
        assertFalse(preferences().contains("opt_out"));
    }

    @Test
    public void pc03_explicitOptOutSurvivesRestartWithTheOptionOff() throws Exception {
        OursPrivacyAPI first = launch(OursPrivacyInitOptions.builder()
                .optedOutByDefault(true).build());
        first.optOutTracking();
        restart(first);

        OursPrivacyAPI restarted = launch(OursPrivacyInitOptions.builder()
                .optedOutByDefault(false).build());
        assertTrue(restarted.hasOptedOutTracking());
        restarted.track("after_restart");
        assertTrue(restarted.awaitWorkerIdle(IDLE_TIMEOUT_MS));
        assertEquals(0, queue().length());
    }

    @Test
    public void pc03_explicitOptInSurvivesRestartWithTheOptionOn() throws Exception {
        OursPrivacyAPI first = launch(OursPrivacyInitOptions.builder()
                .optedOutByDefault(true).build());
        first.optInTracking();
        restart(first);

        OursPrivacyAPI restarted = launch(OursPrivacyInitOptions.builder()
                .optedOutByDefault(true).build());
        assertFalse(restarted.hasOptedOutTracking());
        restarted.track("after_restart");
        assertTrue(restarted.awaitWorkerIdle(IDLE_TIMEOUT_MS));
        assertEquals(1, count("after_restart"));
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

    private int count(String eventName) throws Exception {
        int count = 0;
        JSONArray queue = queue();
        for (int i = 0; i < queue.length(); i++) {
            if (eventName.equals(queue.getJSONObject(i).getString("event"))) count++;
        }
        return count;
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
