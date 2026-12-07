package ro.ubm.distfs.node;

/**
 * The last {@code capacity} intervals between the heartbeats of one node, with their mean and
 * standard deviation. Old intervals are overwritten, so the statistics follow the network as it
 * changes. Thread-safe: the receiver adds while the sweeper reads.
 */
final class IntervalWindow {

    private final long[] intervals;
    private int next;
    private int count;
    private long sum;
    private double sumOfSquares;

    IntervalWindow(int capacity) {
        if (capacity < 1) {
            throw new IllegalArgumentException("capacity must be positive");
        }
        this.intervals = new long[capacity];
    }

    synchronized void add(long intervalMs) {
        if (count == intervals.length) {
            long dropped = intervals[next];
            sum -= dropped;
            sumOfSquares -= (double) dropped * dropped;
        } else {
            count++;
        }

        intervals[next] = intervalMs;
        sum += intervalMs;
        sumOfSquares += (double) intervalMs * intervalMs;
        next = (next + 1) % intervals.length;
    }

    synchronized int count() {
        return count;
    }

    /**
     * {@code mean + k * stddev} of the intervals in the window, in ms.
     */
    synchronized double threshold(double k) {
        double mean = (double) sum / count;
        // Population variance; clamped because the running sums can drift slightly below 0.
        double variance = Math.max(0, sumOfSquares / count - mean * mean);
        return mean + k * Math.sqrt(variance);
    }
}
