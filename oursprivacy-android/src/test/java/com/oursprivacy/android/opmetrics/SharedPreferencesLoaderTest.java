package com.oursprivacy.android.opmetrics;

import static org.junit.Assert.assertFalse;

import android.content.Context;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class SharedPreferencesLoaderTest {

    @Test
    public void loadingThreadEndsOnceThePreferencesAreLoaded() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        AtomicReference<Thread> loading = new AtomicReference<>();
        new SharedPreferencesLoader()
                .loadPreferences(context, "loader-test", prefs -> loading.set(Thread.currentThread()))
                .get(5, TimeUnit.SECONDS);

        loading.get().join(2_000);
        assertFalse("the loading thread is still alive", loading.get().isAlive());
    }
}
