package ro.ubm.distfs.node;

import ro.ubm.distfs.common.Connection;
import ro.ubm.distfs.common.NodeInfo;
import ro.ubm.distfs.common.message.Election;
import ro.ubm.distfs.common.message.Leader;
import ro.ubm.distfs.common.message.Message;
import ro.ubm.distfs.common.message.Ok;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Bully leader election: when the current coordinator becomes CAZUT, nodes with a higher ID
 * bully lower-ID nodes out of the race until the highest-ID live node promotes itself to
 * COORDINATOR and announces {@code COORDINATOR <leaderId>} to the rest.
 */
final class BullyElection implements AutoCloseable {

    private static final Duration RPC_TIMEOUT = Duration.ofMillis(1500);
    private static final Duration COORDINATOR_WAIT = Duration.ofSeconds(3);

    private final UUID selfId;
    private final Membership membership;
    private final Runnable onElected;
    private final Runnable onDemoted;

    private final AtomicBoolean inProgress = new AtomicBoolean(false);
    private volatile CountDownLatch victoryLatch = new CountDownLatch(0);
    private volatile boolean closed;

    BullyElection(UUID selfId, Membership membership, Runnable onElected, Runnable onDemoted) {
        this.selfId = Objects.requireNonNull(selfId, "selfId");
        this.membership = Objects.requireNonNull(membership, "membership");
        this.onElected = Objects.requireNonNull(onElected, "onElected");
        this.onDemoted = Objects.requireNonNull(onDemoted, "onDemoted");
    }

    /**
     * Starts an election in the background if one is not already running.
     */
    void triggerElection() {
        if (closed) {
            return;
        }
        Thread.ofVirtual().name("bully-election").start(this::runElection);
    }

    /**
     * Handles {@code ELECTION <senderId>}: answers OK right away and, if this node has a higher ID,
     * takes over the election.
     */
    void onElection(Election election, Connection connection) throws IOException {
        connection.send(new Ok());
        if (!closed && selfId.compareTo(election.senderId()) > 0) {
            triggerElection();
        }
    }

    /**
     * Handles {@code COORDINATOR <leaderId>}: accepts the new coordinator and steps down if this
     * node previously thought it was coordinator.
     */
    void onLeader(Leader leader, Connection connection) throws IOException {
        connection.send(new Ok());
        victoryLatch.countDown();
        if (!leader.leaderId().equals(selfId)) {
            onDemoted.run();
            System.out.printf("[bully] accepted COORDINATOR %s%n", leader.leaderId());
        }
    }

    private void runElection() {
        if (closed || !inProgress.compareAndSet(false, true)) {
            return;
        }

        boolean retry = false;
        try {
            System.out.printf("[bully] %s starting election%n", selfId);

            List<NodeInfo> higher = membership.members().stream()
                    .filter(member -> member.health() != Membership.Health.CAZUT)
                    .map(member -> member.heartbeat().node())
                    .filter(node -> node.id().compareTo(selfId) > 0)
                    .toList();

            // Arm the latch before probing higher nodes so an early COORDINATOR victory is not missed.
            CountDownLatch latch = new CountDownLatch(1);
            victoryLatch = latch;

            if (!anyHigherAlive(higher)) {
                if (!closed) {
                    System.out.printf("[bully] %s won election, becoming COORDINATOR%n", selfId);
                    onElected.run();
                    announceVictory();
                }
                return;
            }

            boolean announced = latch.await(COORDINATOR_WAIT.toMillis(), TimeUnit.MILLISECONDS);
            if (!announced && !closed && membership.coordinator().isEmpty()) {
                System.out.printf("[bully] %s timed out waiting for COORDINATOR, retrying%n", selfId);
                retry = true;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            inProgress.set(false);
        }

        if (retry && !closed) {
            triggerElection();
        }
    }

    private boolean anyHigherAlive(List<NodeInfo> higher) throws InterruptedException {
        if (higher.isEmpty()) {
            return false;
        }

        AtomicBoolean gotOk = new AtomicBoolean(false);
        CountDownLatch done = new CountDownLatch(higher.size());
        for (NodeInfo peer : higher) {
            Thread.ofVirtual().name("bully-probe-" + peer.tcpPort()).start(() -> {
                try {
                    if (sendElection(peer)) {
                        gotOk.set(true);
                    }
                } finally {
                    done.countDown();
                }
            });
        }
        done.await(RPC_TIMEOUT.toMillis() + 200, TimeUnit.MILLISECONDS);
        return gotOk.get();
    }

    private boolean sendElection(NodeInfo peer) {
        InetSocketAddress address = InetSocketAddress.createUnresolved(peer.host(), peer.tcpPort());
        try (Connection connection = Connection.open(address, RPC_TIMEOUT)) {
            connection.send(new Election(selfId));
            Message reply = connection.receive();
            return reply instanceof Ok;
        } catch (IOException e) {
            return false;
        }
    }

    private void announceVictory() {
        List<NodeInfo> peers = membership.members().stream()
                .filter(member -> member.health() != Membership.Health.CAZUT)
                .map(member -> member.heartbeat().node())
                .filter(node -> !node.id().equals(selfId))
                .toList();

        for (NodeInfo peer : peers) {
            Thread.ofVirtual().name("bully-announce-" + peer.tcpPort()).start(() -> {
                InetSocketAddress address = InetSocketAddress.createUnresolved(peer.host(), peer.tcpPort());
                try (Connection connection = Connection.open(address, RPC_TIMEOUT)) {
                    connection.send(new Leader(selfId));
                    connection.receive();
                } catch (IOException e) {
                    System.err.printf("[bully] COORDINATOR announce to %s:%d failed: %s%n",
                            peer.host(), peer.tcpPort(), e.getMessage());
                }
            });
        }
    }

    @Override
    public void close() {
        closed = true;
        victoryLatch.countDown();
    }
}
