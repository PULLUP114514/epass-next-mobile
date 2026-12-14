package cc.iccmc.epass.cast;

import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class CastBitrateTest {
    private final CastBitrate rate = new CastBitrate();

    private int window(int busyMs, int frameBytes) {
        for (int i = 0; i < 10; i++)
            assertEquals(0, rate.sent(i * 100, i * 100 + busyMs, frameBytes));
        return rate.sent(1000, 1000 + busyMs, frameBytes);
    }

    @Test public void slowWritesReduceRateAndStopAtFloor() {
        assertEquals(1_250_000, window(90, 10000));
        assertEquals(625_000, window(90, 5000));
        assertEquals(CastBitrate.MIN, window(90, 5000));
        assertEquals(0, window(90, 5000));
    }

    @Test public void recoveryRequiresSustainedActiveTraffic() {
        assertEquals(1_250_000, window(90, 10000));
        assertEquals(0, window(2, 16000));
        assertEquals(0, window(2, 16000));
        assertEquals(0, rate.sent(0, 1, 100));
        assertEquals(0, rate.sent(3000, 3001, 100));
        assertEquals(0, window(2, 16000));
        assertEquals(0, window(2, 16000));
        assertEquals(1_450_000, window(2, 16000));
    }

    @Test public void keyframeBurstDoesNotLowerRate() {
        assertEquals(0, rate.sent(0, 250, 80000));
        assertEquals(0, rate.sent(1000, 1001, 5000));
        for (int i = 0; i < 6; i++) assertEquals(0, window(1, 32000));
    }
}
