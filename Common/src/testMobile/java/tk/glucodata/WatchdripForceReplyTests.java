package tk.glucodata;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Intent;
import android.os.Looper;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class WatchdripForceReplyTests {

    @Test
    public void dispatchForcedUpdate_runsOffMainThread() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        CountDownLatch latch = new CountDownLatch(1);
        AtomicBoolean ranOnMainThread = new AtomicBoolean(true);
        try {
            watchdrip.dispatchForcedUpdate(executor, "com.example.watchdrip", null, () -> {
                ranOnMainThread.set(Looper.myLooper() == Looper.getMainLooper());
                latch.countDown();
            });
            assertTrue("Timed out waiting for background reply", latch.await(5, TimeUnit.SECONDS));
            assertFalse("Reply must run off the main thread so IOB snapshot can compute fresh", ranOnMainThread.get());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void dispatchForcedUpdate_swallowsRejectionAndWorkExceptions() {
        watchdrip.dispatchForcedUpdate(
                command -> {
                    throw new RejectedExecutionException("full");
                },
                "com.example.watchdrip",
                null,
                () -> {
                });

        AtomicBoolean ran = new AtomicBoolean(false);
        watchdrip.dispatchForcedUpdate(
                Runnable::run,
                "com.example.watchdrip",
                null,
                () -> {
                    ran.set(true);
                    throw new IllegalStateException("boom");
                });
        assertTrue(ran.get());
    }

    @Test
    public void onReceive_ignoresNullOrEmptyIntent() {
        watchdrip receiver = new watchdrip();
        receiver.onReceive(RuntimeEnvironment.getApplication(), null);
        receiver.onReceive(RuntimeEnvironment.getApplication(), new Intent());
    }
}
