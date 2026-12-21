package com.oursprivacy.android.opmetrics;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.test.core.app.ApplicationProvider;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;

/**
 * Parity contract for deep links: an empty {@code ours_visitor_id=} or
 * {@code utm_source=} parameter is ignored, as if it were absent.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
@LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
public class EmptyLinkParamsContractTest {

    private static final String TOKEN = "test-token-empty-link";
    private static final long IDLE_TIMEOUT_MS = 5_000;

    private Context mContext;
    private OursPrivacyAPI mApi;

    @Before
    public void setUp() {
        mContext = ApplicationProvider.getApplicationContext();
        preferences().edit().clear().commit();
        AnalyticsMessages.sTestRemoteService = new CapturingRemoteService();
    }

    @After
    public void tearDown() {
        try {
            if (mApi != null) mApi.shutdownForTests();
        } finally {
            AnalyticsMessages.sTestRemoteService = null;
        }
    }

    @Test
    public void pc13_emptyLinkParamsAreIgnored() throws Exception {
        mApi = new OursPrivacyAPI(mContext);
        mApi.initialize(TOKEN, null);
        String visitorId = mApi.getVisitorId();

        mApi.trackDeepLink("app://x?ours_visitor_id=&utm_source=");
        assertTrue(mApi.awaitWorkerIdle(IDLE_TIMEOUT_MS));

        assertEquals("an empty ours_visitor_id leaves the visitor ID unchanged",
                visitorId, mApi.getVisitorId());
        JSONObject opened = queuedEvent("$deep_link_opened");
        assertNotNull(opened);
        assertEquals(visitorId, opened.getString("visitor_id"));
        assertFalse("an empty utm_source is not sent",
                opened.getJSONObject("defaultProperties").has("utm_source"));
        mApi.track("after_link");
        assertTrue(mApi.awaitWorkerIdle(IDLE_TIMEOUT_MS));
        assertFalse("an empty utm_source is not kept for later events",
                queuedEvent("after_link").toString().contains("utm_source"));
    }

    @Test
    public void pc13_emptyLinkParamsAreIgnoredByTheParser() {
        Attribution.Result result = Attribution.parseAttributionFromURL(
                "app://x?ours_visitor_id=&utm_source=&gclid=&utm_medium=email");
        assertNull(result.oursVisitorId);
        assertFalse(result.utmParams.has("utm_source"));
        assertFalse(result.clickIds.has("gclid"));
        assertEquals("email", result.utmParams.optString("utm_medium"));
    }

    private SharedPreferences preferences() {
        return mContext.getSharedPreferences("com.oursprivacy.android.OursPrivacy",
                Context.MODE_PRIVATE);
    }

    private JSONObject queuedEvent(String eventName) throws Exception {
        JSONArray queue = new JSONArray(preferences().getString("event_queue", "[]"));
        for (int i = 0; i < queue.length(); i++) {
            if (eventName.equals(queue.getJSONObject(i).getString("event"))) {
                return queue.getJSONObject(i);
            }
        }
        return null;
    }
}
