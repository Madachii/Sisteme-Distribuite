package ro.ubm.distfs.node;

import ro.ubm.distfs.common.Message;
import ro.ubm.distfs.common.Role;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Table of the nodes this node has heard from, built from heartbeats.
 * A node is ACTIV while its heartbeats arrive, SUSPECT once it has been silent for longer than
 * its adaptive threshold and CAZUT once silent for longer than {@code failAfter}.
 * Any new heartbeat brings it back to ACTIV.
 *
 * <p>The adaptive threshold is the mean plus {@value #SIGMAS} standard deviations of the last
 * {@value #WINDOW} intervals between the node's heartbeats. Until {@value #MIN_SAMPLES} intervals
 * have been seen the fixed {@code suspectAfter} is used instead.</p>
 */
public final class Membership {

    static final int WINDOW = 100;
    static final double SIGMAS = 4;
    static final int MIN_SAMPLES = 10;

    public enum Health { ACTIV, SUSPECT, CAZUT }

    public record Member(Message.Heartbeat heartbeat, Instant lastSeen, Health health) {
    }

    private final Duration suspectAfter;
    private final Duration failAfter;
    private final Map<UUID, Member> members = new ConcurrentHashMap<>();
    private final Map<UUID, IntervalWindow> intervals = new ConcurrentHashMap<>();
    private volatile Runnable onCoordinatorLost;

    public Membership(Duration suspectAfter, Duration failAfter) {
        this.suspectAfter = Objects.requireNonNull(suspectAfter, "suspectAfter");
        this.failAfter = Objects.requireNonNull(failAfter, "failAfter");
    }

    public void onHeartbeat(Message.Heartbeat heartbeat) {
        Instant now = Instant.now();
        Member previous = members.put(
                heartbeat.node().id(),
                new Member(heartbeat, now, Health.ACTIV)
        );

        // A gap that ended in CAZUT is an outage, not a sample of the heartbeat rhythm.
        if (previous != null && previous.health() != Health.CAZUT) {
            intervals.computeIfAbsent(heartbeat.node().id(), id -> new IntervalWindow(WINDOW))
                    .add(silenceMs(previous, now));
        }

        if (previous == null) {
            log(heartbeat, "ACTIV: nod nou");
        } else if (previous.health() == Health.SUSPECT) {
            log(heartbeat, "ACTIV: a revenit din SUSPECT dupa " + silenceMs(previous, now) + " ms");
        } else if (previous.health() == Health.CAZUT) {
            log(heartbeat, "ACTIV: a revenit din CAZUT dupa " + silenceMs(previous, now)
                    + " ms, fara repornire -> declaratia CAZUT a fost gresita");
        }
    }

    /**
     * Registers a listener invoked whenever a COORDINATOR node transitions to CAZUT.
     */
    public void setOnCoordinatorLost(Runnable onCoordinatorLost) {
        this.onCoordinatorLost = onCoordinatorLost;
    }

    /**
     * A node announced that it is stopping normally: it is CAZUT now, without waiting for timeouts.
     */
    public void onBye(Message.Bye bye) {
        boolean[] transitioned = {false};
        Member member = members.computeIfPresent(bye.nodeId(), (id, current) -> {
            if (current.health() == Health.CAZUT) {
                return current;
            }
            transitioned[0] = true;
            return new Member(current.heartbeat(), current.lastSeen(), Health.CAZUT);
        });

        if (member != null && transitioned[0]) {
            log(member.heartbeat(), "CAZUT: a trimis BYE (oprire normala)");
            if (member.heartbeat().role() == Role.COORDINATOR) {
                notifyCoordinatorLost();
            }
        }
    }

    /**
     * Moves every node whose last heartbeat is too old to SUSPECT or CAZUT.
     */
    public void sweep() {
        Instant now = Instant.now();

        for (Member member : members.values()) {
            UUID id = member.heartbeat().node().id();
            Duration silence = Duration.between(member.lastSeen(), now);
            long suspectMs = suspectThresholdMs(id);
            Health next = healthAfter(silence, suspectMs);

            if (next.compareTo(member.health()) <= 0) {
                continue;
            }

            Member updated = new Member(member.heartbeat(), member.lastSeen(), next);
            if (members.replace(id, member, updated)) {
                String reason = next + ": niciun heartbeat de " + silence.toMillis() + " ms (prag "
                        + (next == Health.CAZUT ? failAfter.toMillis() : suspectMs) + " ms)";
                log(member.heartbeat(), reason);
                if (next == Health.CAZUT && member.heartbeat().role() == Role.COORDINATOR) {
                    notifyCoordinatorLost();
                }
            }
        }
    }

    /**
     * Snapshot of all known nodes, oldest node ID first.
     */
    public List<Member> members() {
        return members.values().stream()
                .sorted(Comparator.comparing(member -> member.heartbeat().node().id()))
                .toList();
    }

    /**
     * Looks up one node by ID.
     */
    public Optional<Member> find(UUID id) {
        return Optional.ofNullable(members.get(id));
    }

    /**
     * The ACTIV coordinator, if this node currently hears one.
     */
    public Optional<Member> coordinator() {
        return members().stream()
                .filter(member -> member.heartbeat().role() == Role.COORDINATOR)
                .filter(member -> member.health() == Health.ACTIV)
                .findFirst();
    }

    /**
     * The node listening for TCP at {@code host:tcpPort}, preferring ACTIV and newest node ID.
     */
    public Optional<Member> findByAddress(String host, int tcpPort) {
        return members.values().stream()
                .filter(member -> member.heartbeat().node().host().equals(host))
                .filter(member -> member.heartbeat().node().tcpPort() == tcpPort)
                .min(Comparator.comparing(Member::health)
                        .thenComparing(Comparator.comparing((Member m) -> m.heartbeat().node().id()).reversed()));
    }

    private long suspectThresholdMs(UUID nodeId) {
        IntervalWindow window = intervals.get(nodeId);
        if (window == null || window.count() < MIN_SAMPLES) {
            return suspectAfter.toMillis();
        }
        return (long) Math.ceil(window.threshold(SIGMAS));
    }

    private void notifyCoordinatorLost() {
        Runnable listener = onCoordinatorLost;
        if (listener != null) {
            listener.run();
        }
    }

    private Health healthAfter(Duration silence, long suspectMs) {
        if (silence.compareTo(failAfter) > 0) {
            return Health.CAZUT;
        }
        if (silence.toMillis() > suspectMs) {
            return Health.SUSPECT;
        }
        return Health.ACTIV;
    }

    private static long silenceMs(Member member, Instant now) {
        return Duration.between(member.lastSeen(), now).toMillis();
    }

    private static void log(Message.Heartbeat heartbeat, String event) {
        System.out.printf("[membership] %s %s:%d%s %s%n",
                heartbeat.node().id(),
                heartbeat.node().host(),
                heartbeat.node().tcpPort(),
                heartbeat.role() == Role.COORDINATOR ? " (coordinator)" : "",
                event);
    }

    /**
     * Circular window of the last {@code capacity} inter-heartbeat intervals for one node,
     * maintaining running sum and sum of squares for O(1) mean + k * stddev.
     */
    private static final class IntervalWindow {

        private final long[] intervals;
        private int next;
        private int count;
        private long sum;
        private double sumOfSquares;

        IntervalWindow(int capacity) {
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

        synchronized double threshold(double k) {
            double mean = (double) sum / count;
            double variance = Math.max(0, sumOfSquares / count - mean * mean);
            return mean + k * Math.sqrt(variance);
        }
    }
}
