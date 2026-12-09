package dev.chunkobservatory;

record Activity(long ticks, long placed, long broken) {
    static final Activity ZERO = new Activity(0, 0, 0);

    Activity plus(Activity other) {
        return new Activity(ticks + other.ticks, placed + other.placed, broken + other.broken);
    }
}
