package com.limelight.nvstream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.test.core.app.ApplicationProvider;

import com.limelight.nvstream.av.audio.AudioRenderer;
import com.limelight.nvstream.av.video.VideoDecoderRenderer;
import com.limelight.nvstream.http.ComputerDetails;
import com.limelight.nvstream.jni.MoonBridge;
import com.limelight.shadows.ShadowMoonBridge;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.lang.reflect.Field;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * NEW-C1: leaving the game while the connection worker is still in the host
 * handshake (or waiting for the connection slot) must cancel it, must never
 * start the native stream, and must not leak a permit of the static
 * connectionAllowed semaphore.
 */
@Config(sdk = {33}, shadows = {ShadowMoonBridge.class})
@RunWith(RobolectricTestRunner.class)
public class NvConnectionCancelTest {

    private Context appContext;

    @Before
    public void setUp() {
        ShadowMoonBridge.resetCounters();
        appContext = ApplicationProvider.getApplicationContext();
    }

    @Test
    public void stopDuringHandshakeCancelsWorkerWithoutStartingNativeStream() throws Exception {
        int permitsBefore = connectionAllowed().availablePermits();
        BlockingConnection connection = new BlockingConnection(appContext);
        CountingListener listener = new CountingListener();

        connection.start(null, new NoopVideoDecoderRenderer(), listener);
        assertTrue("worker never reached the host handshake", connection.entered.await(5, TimeUnit.SECONDS));
        assertEquals(1, listener.stageStarting.get());

        connection.stop();
        assertEquals(1, ShadowMoonBridge.interruptCalls);
        assertEquals(1, ShadowMoonBridge.stopCalls);
        assertEquals("worker must not have started the native stream", 0, ShadowMoonBridge.startCalls);

        connection.releaseHandshake.countDown();
        Thread.sleep(700);

        assertEquals("cancelled worker must not call LiStartConnection", 0, ShadowMoonBridge.startCalls);
        assertEquals(0, listener.connectionStarted.get());
        assertEquals("cancelling a connection that never took the slot must not add a permit",
                permitsBefore, connectionAllowed().availablePermits());
    }

    @Test
    public void normalStartThenStopReleasesExactlyOnePermit() throws Exception {
        int permitsBefore = connectionAllowed().availablePermits();
        BlockingConnection connection = new BlockingConnection(appContext);
        CountingListener listener = new CountingListener();

        connection.start(null, new NoopVideoDecoderRenderer(), listener);
        assertTrue(connection.entered.await(5, TimeUnit.SECONDS));
        connection.releaseHandshake.countDown();
        waitForStartCalls(1);
        assertEquals(permitsBefore - 1, connectionAllowed().availablePermits());

        connection.stop();
        assertEquals(permitsBefore, connectionAllowed().availablePermits());
        assertEquals(1, ShadowMoonBridge.stopCalls);

        // A second stop() for an already stopped connection must not release
        // another permit (which would allow two concurrent native streams).
        connection.stop();
        assertEquals(permitsBefore, connectionAllowed().availablePermits());
    }

    @Test
    public void cancelledWaiterDoesNotStartAfterTheHolderReleases() throws Exception {
        int permitsBefore = connectionAllowed().availablePermits();
        BlockingConnection holder = new BlockingConnection(appContext);
        CountingListener holderListener = new CountingListener();
        holder.start(null, new NoopVideoDecoderRenderer(), holderListener);
        assertTrue(holder.entered.await(5, TimeUnit.SECONDS));
        holder.releaseHandshake.countDown();
        waitForStartCalls(1);
        assertEquals(permitsBefore - 1, connectionAllowed().availablePermits());

        BlockingConnection waiter = new BlockingConnection(appContext);
        waiter.start(null, new NoopVideoDecoderRenderer(), new CountingListener());
        assertTrue(waiter.entered.await(5, TimeUnit.SECONDS));
        waiter.releaseHandshake.countDown();
        // Give the waiter time to reach connectionAllowed.acquire().
        Thread.sleep(500);
        assertEquals(1, ShadowMoonBridge.startCalls);

        // The user backs out of the queued connection before the slot frees up.
        waiter.stop();
        holder.stop();
        Thread.sleep(700);

        assertEquals("cancelled waiter must not start the native stream", 1, ShadowMoonBridge.startCalls);
        assertEquals("waiter must return the permit it took after cancellation",
                permitsBefore, connectionAllowed().availablePermits());
    }

    private static Semaphore connectionAllowed() throws Exception {
        Field field = NvConnection.class.getDeclaredField("connectionAllowed");
        field.setAccessible(true);
        return (Semaphore) field.get(null);
    }

    private static void waitForStartCalls(int expected) throws Exception {
        long deadline = System.currentTimeMillis() + 5000;
        while (ShadowMoonBridge.startCalls != expected && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
        assertEquals(expected, ShadowMoonBridge.startCalls);
    }

    private static class BlockingConnection extends NvConnection {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch releaseHandshake = new CountDownLatch(1);

        BlockingConnection(Context appContext) {
            super(appContext, new ComputerDetails.AddressTuple("127.0.0.1", 47989), 47984,
                    "test-unique-id", new StreamConfiguration.Builder()
                            // ShadowMoonBridge replaces MoonBridge's static initializer, so its
                            // static AudioConfiguration constants are null under Robolectric.
                            .setAudioConfiguration(new MoonBridge.AudioConfiguration(2, 0x3))
                            .build(), null, null);
        }

        @Override
        protected boolean startApp() {
            entered.countDown();
            try {
                if (!releaseHandshake.await(10, TimeUnit.SECONDS)) {
                    throw new AssertionError("test did not release the handshake");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return true;
        }
    }

    private static class NoopVideoDecoderRenderer extends VideoDecoderRenderer {
        @Override
        public int setup(int format, int width, int height, int redrawRate) {
            return 0;
        }

        @Override
        public void start() {
        }

        @Override
        public void stop() {
        }

        @Override
        public int submitDecodeUnit(byte[] decodeUnitData, int decodeUnitLength, int decodeUnitType,
                                    int frameNumber, int frameType, char frameHostProcessingLatency,
                                    long receiveTimeMs, long enqueueTimeMs) {
            return 0;
        }

        @Override
        public void cleanup() {
        }

        @Override
        public int getCapabilities() {
            return 0;
        }

        @Override
        public void setHdrMode(boolean enabled, byte[] hdrMetadata) {
        }
    }

    private static class CountingListener implements NvConnectionListener {
        final AtomicInteger stageStarting = new AtomicInteger();
        final AtomicInteger connectionStarted = new AtomicInteger();
        final AtomicInteger stageFailed = new AtomicInteger();

        @Override
        public void stageStarting(String stage) {
            stageStarting.incrementAndGet();
        }

        @Override
        public void stageComplete(String stage) {
        }

        @Override
        public boolean stageFailed(String stage, int portFlags, int errorCode) {
            stageFailed.incrementAndGet();
            return false;
        }

        @Override
        public void connectionStarted() {
            connectionStarted.incrementAndGet();
        }

        @Override
        public void connectionTerminated(int errorCode) {
        }

        @Override
        public void connectionStatusUpdate(int connectionStatus) {
        }

        @Override
        public void displayMessage(String message) {
        }

        @Override
        public void displayTransientMessage(String message) {
        }

        @Override
        public void rumble(short controllerNumber, short lowFreqMotor, short highFreqMotor) {
        }

        @Override
        public void rumbleTriggers(short controllerNumber, short leftTrigger, short rightTrigger) {
        }

        @Override
        public void setHdrMode(boolean enabled, byte[] hdrMetadata) {
        }

        @Override
        public void setMotionEventState(short controllerNumber, byte motionType, short reportRateHz) {
        }

        @Override
        public void setControllerLED(short controllerNumber, byte r, byte g, byte b) {
        }

        @Override
        public void setAdaptiveTriggers(short controllerNumber, byte eventFlags, byte typeLeft,
                                        byte typeRight, byte[] left, byte[] right) {
        }

        @Override
        public void dualSenseAudio(short controllerNumber, short sequence, short frameCount,
                                   byte channels, byte flags, byte[] pcm) {
        }
    }
}
