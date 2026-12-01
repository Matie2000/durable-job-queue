package dev.yefymovych.jobqueue.support;

import java.util.random.RandomGenerator;

/** A "random" source that always returns the same value from {@code nextDouble()}. */
public final class FixedRandom implements RandomGenerator {

    private final double value;

    public FixedRandom(double value) {
        this.value = value;
    }

    @Override
    public double nextDouble() {
        return value;
    }

    @Override
    public long nextLong() {
        throw new UnsupportedOperationException("only nextDouble is used");
    }
}
