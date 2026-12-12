package it.unimi.dsi.fastutil.longs;

public interface LongSet {
    long[] toLongArray();

    boolean remove(long value);
}
