package cc.iccmc.epass.cast;

final class CastBitrate {
    static final int MAX = 2_500_000;
    static final int MIN = 400_000;
    private int bitrate = MAX;
    private int clearWindows;
    private int frames;
    private long start, busy, bytes;

    // TCP can absorb a short keyframe burst. React to sustained backpressure over a full second.
    int sent(long beforeMs, long afterMs, int size) {
        if (frames++ == 0) start = beforeMs;
        busy += afterMs - beforeMs;
        bytes += size;
        long elapsed = afterMs - start;
        if (elapsed < 1000) return 0;

        int next = bitrate;
        long delivered = bytes * 8000 / elapsed;
        if (busy * 2 >= elapsed) {
            clearWindows = 0;
            long target = Math.min(bitrate * 3L / 4, delivered * 4 / 5);
            next = (int) Math.max(Math.max(MIN, bitrate / 2), target);
        } else if (frames >= 8 && busy * 5 < elapsed && delivered >= bitrate / 2) {
            if (++clearWindows >= 3) {
                next = Math.min(MAX, bitrate + 200_000);
                clearWindows = 0;
            }
        } else {
            clearWindows = 0;
        }
        frames = 0;
        busy = bytes = 0;
        if (next == bitrate) return 0;
        bitrate = next;
        return next;
    }
}
