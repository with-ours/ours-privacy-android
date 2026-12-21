package com.oursprivacy.android.opmetrics;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Bundle;

import androidx.test.core.app.ApplicationProvider;

import com.oursprivacy.android.util.OfflineMode;
import com.oursprivacy.android.util.ProxyServerInteractor;
import com.oursprivacy.android.util.RemoteService;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowSystemClock;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import javax.net.ssl.SSLSocketFactory;

/** A 5xx with {@code Retry-After} holds automatic uploads for that long. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
@LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
public class RetryAfterTest {

    private static final String PREFS_NAME = "com.oursprivacy.android.OursPrivacy";
    private static final long IDLE_TIMEOUT_MS = 5_000;

    private final UnavailableService mServer = new UnavailableService();
    private OursPrivacyAPI mApi;

    @Before
    public void setUp() {
        Context context = ApplicationProvider.getApplicationContext();
        PackageInfo packageInfo = Shadows.shadowOf(context.getPackageManager())
                .getInternalMutablePackageInfo(context.getPackageName());
        if (packageInfo.applicationInfo.metaData == null) {
            packageInfo.applicationInfo.metaData = new Bundle();
        }
        Bundle config = packageInfo.applicationInfo.metaData;
        config.putInt("com.oursprivacy.android.Config.FlushInterval", 10_000);
        config.putInt("com.oursprivacy.android.Config.BulkUploadLimit", 3);
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit();
        AnalyticsMessages.sTestRemoteService = mServer;
        mApi = new OursPrivacyAPI(context);
        mApi.initialize("test-token-retry", OursPrivacyInitOptions.builder().build());
    }

    @After
    public void tearDown() {
        try {
            mApi.shutdownForTests();
        } finally {
            AnalyticsMessages.sTestRemoteService = null;
        }
    }

    @Test
    public void periodicFlushWaitsForRetryAfter() {
        mServer.retryAfter = "60";
        mApi.track("queued");
        mApi.flush();
        settle();
        assertEquals(1, mServer.requests.get());

        advance(Duration.ofSeconds(30));
        assertEquals("flushed before Retry-After elapsed", 1, mServer.requests.get());

        advance(Duration.ofSeconds(31));
        assertEquals(2, mServer.requests.get());
    }

    @Test
    public void newEventsDoNotUploadBeforeRetryAfter() {
        mServer.retryAfter = "60";
        mApi.track("queued");
        mApi.flush();
        settle();
        for (int i = 0; i < 5; i++) mApi.track("more_" + i);
        settle();
        assertEquals("a full queue ignored Retry-After", 1, mServer.requests.get());

        mApi.flush();
        settle();
        assertEquals("an explicit flush still uploads", 2, mServer.requests.get());
    }

    @Test
    public void serverErrorWithoutRetryAfterWaitsForTheNextInterval() {
        mApi.track("queued");
        mApi.flush();
        settle();
        advance(Duration.ofSeconds(5));
        assertEquals(1, mServer.requests.get());
        advance(Duration.ofSeconds(6));
        assertEquals(2, mServer.requests.get());
    }

    private void advance(Duration duration) {
        ShadowSystemClock.advanceBy(duration);
        settle();
    }

    private void settle() {
        assertTrue(mApi.awaitWorkerIdle(IDLE_TIMEOUT_MS));
    }

    private static final class UnavailableService implements RemoteService {
        final AtomicInteger requests = new AtomicInteger();
        volatile String retryAfter;

        @Override
        public boolean isOnline(Context context, OfflineMode offlineMode) { return true; }

        @Override
        public void checkIsOursPrivacyBlocked() {}

        @Override
        public byte[] performRequest(String endpointUrl, ProxyServerInteractor interactor,
                                     Map<String, Object> params, String body,
                                     SSLSocketFactory socketFactory)
                throws ServiceUnavailableException {
            requests.incrementAndGet();
            throw new ServiceUnavailableException("Service Unavailable", retryAfter);
        }
    }
}
