package ro.ubm.distfs.coordinator;

import ro.ubm.distfs.common.Connection;
import ro.ubm.distfs.common.Message;
import ro.ubm.distfs.common.NodeInfo;
import ro.ubm.distfs.coordinator.MetadataStore.FileMeta;
import ro.ubm.distfs.node.Membership;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * The coordinator part of a node running with {@code Role.COORDINATOR}: it owns the file
 * metadata and answers coordinator requests. The node keeps serving its own storage messages;
 * it hands every request here first.
 */
public final class Coordinator implements AutoCloseable {

    /**
     * A file still PENDING this long after ALLOC is dropped (docs/cerinte.md, section 2).
     */
    public static final Duration PENDING_TTL = Duration.ofSeconds(60);

    // How often PENDING files are checked; a file can outlive the TTL by at most this much.
    private static final Duration GC_INTERVAL = Duration.ofSeconds(5);
    private static final int REPLICATION_FACTOR = 2;

    private final Membership membership;
    private final Duration pendingTtl;
    private final MetadataStore metadata = new MetadataStore();

    private volatile ScheduledExecutorService scheduler;

    public Coordinator(Membership membership) {
        this(membership, PENDING_TTL);
    }

    public Coordinator(Membership membership, Duration pendingTtl) {
        this.membership = Objects.requireNonNull(membership, "membership");
        this.pendingTtl = Objects.requireNonNull(pendingTtl, "pendingTtl");
        if (pendingTtl.isNegative() || pendingTtl.isZero()) {
            throw new IllegalArgumentException("pendingTtl must be positive");
        }
    }

    /**
     * Starts the garbage collector for PENDING files.
     */
    public void start() {
        long period = Math.min(GC_INTERVAL.toMillis(), pendingTtl.toMillis());
        scheduler = Executors.newSingleThreadScheduledExecutor(
                Thread.ofPlatform().name("coordinator-gc").daemon().factory());
        scheduler.scheduleAtFixedRate(this::collectPending, period, period, TimeUnit.MILLISECONDS);
    }

    void collectPending() {
        try {
            for (FileMeta file : metadata.removePendingBefore(Instant.now().minus(pendingTtl))) {
                System.out.printf("[gc] %s (%s) PENDING for more than %d s, removed%n",
                        file.id(), file.name(), pendingTtl.toSeconds());
                dropCopies(file);
            }
        } catch (RuntimeException e) {
            // An exception would cancel the scheduled task for good.
            System.err.println("[gc] failed: " + e);
        }
    }

    @Override
    public void close() {
        ScheduledExecutorService active = scheduler;
        if (active != null) {
            active.shutdownNow();
            scheduler = null;
        }
    }

    /**
     * Serves a coordinator request.
     *
     * @return false if the message is not one the coordinator handles; nothing was sent then
     */
    public boolean handle(Message request, Connection connection) throws IOException {
        switch (request) {
            case Message.Alloc alloc -> handleAlloc(alloc, connection);
            case Message.Commit commit -> handleCommit(commit, connection);
            case Message.Discover ignored -> handleDiscover(connection);
            case Message.Del del -> handleDel(del, connection);
            case Message.ListFiles list -> handleList(list, connection);
            case Message.Locate locate -> handleLocate(locate, connection);
            default -> {
                return false;
            }
        }
        return true;
    }

    // ALLOC <name> <size> -> NODES <fileId> <idA> <hostA:portA> <idB> <hostB:portB>
    private void handleAlloc(Message.Alloc alloc, Connection connection) throws IOException {
        List<Message.Nodes.Replica> replicas = membership.members().stream()
                .filter(member -> member.health() == Membership.Health.ACTIV)
                .filter(member -> member.heartbeat().freeBytes() >= alloc.size())
                .sorted(Comparator.comparingLong((Membership.Member m) -> m.heartbeat().freeBytes()).reversed())
                .limit(REPLICATION_FACTOR)
                .map(member -> Message.Nodes.Replica.of(member.heartbeat().node()))
                .toList();

        if (replicas.size() < REPLICATION_FACTOR) {
            connection.send(new Message.Error("Need " + REPLICATION_FACTOR + " ACTIV nodes with at least "
                    + alloc.size() + " free bytes"));
            return;
        }

        FileMeta file;
        try {
            List<UUID> replicaIds = replicas.stream().map(Message.Nodes.Replica::id).toList();
            file = metadata.allocate(alloc.name(), alloc.size(), replicaIds);
        } catch (IllegalStateException e) {
            connection.send(new Message.Error(e.getMessage()));
            return;
        }

        System.out.printf("[alloc] %s (%s, %d bytes) -> %s%n", file.id(), file.name(), file.size(),
                replicas.stream().map(Message.Nodes.Replica::address).toList());
        connection.send(new Message.Nodes(file.id(), replicas));
    }

    // COMMIT <fileId> <sha256> <nodeId>...
    private void handleCommit(Message.Commit commit, Connection connection) throws IOException {
        FileMeta file = metadata.commit(commit.fileId(), commit.checksum(), commit.replicas()).orElse(null);
        if (file == null) {
            connection.send(new Message.Error("Unknown file " + commit.fileId()));
            return;
        }

        System.out.printf("[commit] %s (%s, %d bytes) on %s%n", file.id(), file.name(), file.size(), file.replicas());
        connection.send(new Message.Ok());
    }

    // DISCOVER -> MEMBERS, straight from the membership table
    private void handleDiscover(Connection connection) throws IOException {
        Instant now = Instant.now();
        List<Message.Members.Member> members = membership.members().stream()
                .map(member -> new Message.Members.Member(
                        member.heartbeat().node(),
                        member.heartbeat().role(),
                        member.health().name(),
                        member.heartbeat().freeBytes(),
                        Math.max(0, Duration.between(member.lastSeen(), now).toMillis())))
                .toList();

        connection.send(new Message.Members(members));
    }

    // LIST [<limit>] [<offset>] -> FILES, only COMMITTED files, in upload order
    private void handleList(Message.ListFiles list, Connection connection) throws IOException {
        MetadataStore.Page page = metadata.list(list.limit(), list.offset());
        List<Message.FileList.Entry> files = page.files().stream()
                .map(file -> new Message.FileList.Entry(file.id(), file.name(), file.size(), file.createdAt()))
                .toList();

        connection.send(new Message.FileList(page.total(), files));
    }

    // LOCATE <name|id> -> LOCATIONS or NOT_FOUND
    private void handleLocate(Message.Locate locate, Connection connection) throws IOException {
        FileMeta file = metadata.find(locate.nameOrId()).orElse(null);
        if (file == null) {
            connection.send(new Message.NotFound());
            return;
        }

        List<Message.Locations.Replica> replicas = file.replicas().stream()
                .flatMap(id -> membership.find(id).stream())
                .map(member -> new Message.Locations.Replica(member.heartbeat().node(), member.health().name()))
                .toList();

        connection.send(new Message.Locations(file.id(), file.name(), file.size(), file.checksum(), replicas));
    }

    // DEL <name|id>
    private void handleDel(Message.Del del, Connection connection) throws IOException {
        FileMeta file = metadata.remove(del.nameOrId()).orElse(null);
        if (file == null) {
            connection.send(new Message.NotFound());
            return;
        }

        System.out.printf("[del] %s (%s)%n", file.id(), file.name());
        connection.send(new Message.Ok());
        dropCopies(file);
    }

    /**
     * Tells every replica of {@code file} to delete its copy in the background.
     */
    void dropCopies(FileMeta file) {
        for (UUID replica : file.replicas()) {
            Thread.ofVirtual().name("drop-" + file.id()).start(() -> drop(file.id(), replica));
        }
    }

    private void drop(UUID fileId, UUID replica) {
        Membership.Member member = membership.find(replica).orElse(null);
        if (member == null || member.health() == Membership.Health.CAZUT) {
            System.err.printf("[drop] %s: node %s is not reachable, its copy stays on disk%n", fileId, replica);
            return;
        }

        NodeInfo node = member.heartbeat().node();
        try (Connection connection = Connection.open(InetSocketAddress.createUnresolved(node.host(), node.tcpPort()))) {
            connection.send(new Message.Drop(fileId));
            Message reply = connection.receive();
            if (!(reply instanceof Message.Ok) && !(reply instanceof Message.NotFound)) {
                System.err.printf("[drop] %s on %s: %s%n", fileId, replica, reply.encode());
            }
        } catch (IOException e) {
            System.err.printf("[drop] %s on %s failed: %s%n", fileId, replica, e.getMessage());
        }
    }
}
