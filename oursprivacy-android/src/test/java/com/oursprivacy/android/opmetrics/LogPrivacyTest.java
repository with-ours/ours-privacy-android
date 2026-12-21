package com.oursprivacy.android.opmetrics;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.test.core.app.ApplicationProvider;

import com.oursprivacy.android.util.OPLog;

import org.json.JSONException;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowLog;

import java.io.IOException;
import java.util.List;

/** Warnings are on by default, so no log may carry what an exception quotes. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
@LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
public class LogPrivacyTest {

    private static final String TAG = "LogPrivacyTest";
    private int mLevel;

    @Before
    public void setUp() {
        mLevel = OPLog.getLevel();
        OPLog.setLevel(OPLog.VERBOSE);
        ShadowLog.clear();
    }

    @After
    public void tearDown() {
        OPLog.setLevel(mLevel);
    }

    @Test
    public void exceptionsAreLoggedByTypeAndStackWithoutTheirMessage() {
        JSONException quoted = null;
        try {
            new JSONObject("{\"diagnosis\": secret-diagnosis");
        } catch (JSONException e) {
            quoted = e;
        }
        IOException failure = new IOException("https://example.com/secret", quoted);

        OPLog.v(TAG, "v failed", failure);
        OPLog.d(TAG, "d failed", failure);
        OPLog.i(TAG, "i failed", failure);
        OPLog.w(TAG, "w failed", failure);
        OPLog.e(TAG, "e failed", failure);

        List<ShadowLog.LogItem> logs = ShadowLog.getLogsForTag(TAG);
        assertEquals(5, logs.size());
        for (ShadowLog.LogItem log : logs) {
            assertNull(log.throwable);
            assertFalse(log.msg, log.msg.contains("secret"));
            assertTrue(log.msg, log.msg.contains(" failed: java.io.IOException"));
            assertTrue(log.msg, log.msg.contains("Caused by: org.json.JSONException"));
            assertTrue(log.msg, log.msg.contains("LogPrivacyTest.java:"));
        }
    }

    @Test
    public void aMissingExceptionStillLogsTheMessage() {
        OPLog.w(TAG, "nothing thrown", null);

        assertEquals("nothing thrown", ShadowLog.getLogsForTag(TAG).get(0).msg);
    }

    @Test
    public void startupTrackingAndUnreadableStorageLogNoData() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        context.getSharedPreferences("com.oursprivacy.android.OursPrivacy", Context.MODE_PRIVATE)
                .edit().clear()
                .putString("event_queue", "[{\"diagnosis\": secret-stored")
                .commit();
        AnalyticsMessages.sTestRemoteService = new CapturingRemoteService();
        OursPrivacyAPI op = new OursPrivacyAPI(context);
        try {
            op.initialize("secret-token",
                    OursPrivacyInitOptions.builder().visitorId("secret-visitor").build());
            op.track("secret-event", new JSONObject().put("diagnosis", "secret-diagnosis"));
            op.flush();
            assertTrue(op.awaitWorkerIdle(5_000));
        } finally {
            op.shutdownForTests();
            AnalyticsMessages.sTestRemoteService = null;
        }

        boolean reported = false;
        for (ShadowLog.LogItem log : ShadowLog.getLogs()) {
            if (log.tag == null || !log.tag.startsWith("OursPrivacy.")) continue;
            String text = log.msg + (log.throwable == null ? "" : " " + log.throwable);
            reported |= text.contains("not valid JSON");
            assertFalse(text, text.contains("secret"));
        }
        assertTrue("the unreadable queue is reported", reported);
    }
}
