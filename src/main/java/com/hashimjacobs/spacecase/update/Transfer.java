package com.hashimjacobs.spacecase.update;

import java.util.Locale;
import java.util.function.LongSupplier;

/**
 * How far a download has got and how fast it is going, for the update screen's bar.
 *
 * Fed from the download's thread and read from the JavaFX one, so every method locks. It knows
 * nothing about the toolkit, and takes its clock as an argument, so the arithmetic and the wording
 * can be tested without a display or a wait.
 */
public final class Transfer {

    /**
     * How often the screen is told to redraw. A download reports every 64 KB, which on a fast line
     * is hundreds of times a second -- far more than anyone can read, and each one a job queued on
     * the JavaFX thread.
     */
    private static final long REPAINT_NANOS = 100_000_000L;
    /** The speed is measured over at least this long, so one slow read does not make it jump. */
    private static final long WINDOW_NANOS = 1_000_000_000L;
    private static final double SECOND = 1_000_000_000.0;

    private final LongSupplier clock;
    private long done;
    private long total = -1;
    private boolean painted;
    private long lastPaint;
    private long windowStart;
    private long windowDone;
    private double speed = -1;

    public Transfer() {
        this(System::nanoTime);
    }

    /** @param clock nanoseconds, from any fixed starting point */
    Transfer(LongSupplier clock) {
        this.clock = clock;
        this.windowStart = clock.getAsLong();
    }

    /**
     * Records where the download stands.
     *
     * @param total the file's size, or -1 when the server did not say
     * @return whether the screen should redraw: on the first report, the last, and ten times a
     *         second in between
     */
    public synchronized boolean sample(long done, long total) {
        long now = clock.getAsLong();
        this.done = done;
        this.total = total;
        long elapsed = now - windowStart;
        if (elapsed >= WINDOW_NANOS) {
            double latest = (done - windowDone) / (elapsed / SECOND);
            // Half the last figure and half this one: steady enough to read, quick enough to follow.
            speed = speed < 0 ? latest : (speed + latest) / 2;
            windowStart = now;
            windowDone = done;
        }
        boolean complete = total > 0 && done >= total;
        if (painted && !complete && now - lastPaint < REPAINT_NANOS) {
            return false;
        }
        painted = true;
        lastPaint = now;
        return true;
    }

    /** 0..1, or -1 when the size is unknown and a bar can only say "something is arriving". */
    public synchronized double fraction() {
        return total > 0 ? Math.min(1.0, done / (double) total) : -1;
    }

    /** "41.3 of 96.0 MB, 3.2 MB/s": the speed appears once a second has been measured. */
    public synchronized String summary() {
        String amount = total > 0 ? amount(done, unit(total)) + " of " + size(total) : size(done);
        return speed < 0 ? amount : amount + ", " + size(Math.round(speed)) + "/s";
    }

    private static String size(long bytes) {
        long unit = unit(bytes);
        return amount(bytes, unit) + " " + (unit == 1 ? "B" : unit == 1024 ? "KB" : "MB");
    }

    /** The largest of B, KB and MB that {@code bytes} is at least one of. Releases are not gigabytes. */
    private static long unit(long bytes) {
        return bytes >= 1024 * 1024 ? 1024 * 1024 : bytes >= 1024 ? 1024 : 1;
    }

    private static String amount(long bytes, long unit) {
        // Locale.ROOT so the decimal point does not become a comma beside English words.
        return unit == 1 ? Long.toString(bytes) : String.format(Locale.ROOT, "%.1f", bytes / (double) unit);
    }
}
