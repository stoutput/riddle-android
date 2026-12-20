package com.stoutput.riddleandroid;

import java.util.Arrays;

/** Hold the initial samples until we can distinguish writing from a settings hold. */
final class StrokeBuffer {
    interface Sink { void point(float x, float y, int pressure); }

    private final Sink sink;
    private float[] samples = new float[48];
    private int count;

    StrokeBuffer(Sink sink) { this.sink = sink; }

    void reset() { count = 0; }

    void add(float x, float y, int pressure) {
        if (count == samples.length) samples = Arrays.copyOf(samples, count * 2);
        samples[count++] = x;
        samples[count++] = y;
        samples[count++] = pressure;
    }

    void flush() {
        for (int i = 0; i < count; i += 3) {
            sink.point(samples[i], samples[i + 1], (int) samples[i + 2]);
        }
        reset();
    }
}
