package limn.graphics;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;

/**
 * What a piece of work took of the processor, for a test that holds work to a time: the time its
 * own thread ran, which a machine busy with something else does not stretch as it stretches the
 * clock's. A reading that is held to three seconds and takes half of one was timed at 3097 ms by
 * the clock on a build machine shared with others, with nothing wrong in it.
 */
final class ProcessorTime {

    private static final ThreadMXBean THREADS = ManagementFactory.getThreadMXBean();

    /** How many times work that took its limit or longer is run before that is its answer. */
    private static final int RUNS = 3;

    private ProcessorTime() { }

    /**
     * The time the calling thread has run, in nanoseconds, and the clock's where the JVM keeps
     * none: only the difference of two answers means anything.
     */
    static long now() {
        return THREADS.isCurrentThreadCpuTimeSupported() ? THREADS.getCurrentThreadCpuTime() : System.nanoTime();
    }

    /**
     * What {@code work} took, in nanoseconds: of the first run if that is under {@code limitNanos},
     * and otherwise the least of three. Work that is slow is slow each time it is run, and a pause
     * that was the machine's is not there three times in a row; so the limit stays what it was.
     * The work is run on the calling thread, and time it hands to another thread is not counted.
     */
    static long of(long limitNanos, Runnable work) {
        long least = Long.MAX_VALUE;
        for (int run = 0; run < RUNS && least >= limitNanos; run++) {
            long start = now();
            work.run();
            least = Math.min(least, now() - start);
        }
        return least;
    }
}
