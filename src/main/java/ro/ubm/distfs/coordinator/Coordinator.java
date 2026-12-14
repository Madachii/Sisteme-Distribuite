package ro.ubm.distfs.coordinator;

import ro.ubm.distfs.common.Connection;
import ro.ubm.distfs.common.NodeInfo;
import ro.ubm.distfs.common.message.Alloc;
import ro.ubm.distfs.common.message.Commit;
import ro.ubm.distfs.common.message.Del;
import ro.ubm.distfs.common.message.Discover;
import ro.ubm.distfs.common.message.Drop;
import ro.ubm.distfs.common.message.Error;
import ro.ubm.distfs.common.message.FileList;
import ro.ubm.distfs.common.message.ListFiles;
import ro.ubm.distfs.common.message.Locate;
import ro.ubm.distfs.common.message.Locations;
import ro.ubm.distfs.common.message.Members;
import ro.ubm.distfs.common.message.Message;
import ro.ubm.distfs.common.message.Nodes;
import ro.ubm.distfs.common.message.NotFound;
import ro.ubm.distfs.common.message.Ok;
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
 * The coordinator part of a node started with {@code --role COORDINATOR}: it owns the file
 * metadata and answers the messages addressed to the coordinator. The node keeps serving its own
 * storage messages; it hands a request here first.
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

    private ScheduledExecutorService scheduler;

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

    /**
     * Forgets the files that stayed PENDING longer than the TTL: the upload died somewhere between
     * ALLOC and COMMIT (client gone, PUT or REPLICATE failed). Their names become free again and
     * whatever copies the allocated nodes already wrote are dropped. A COMMIT that arrives later
     * is refused, and the node that sent it deletes its copy.
     */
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
        if (scheduler != null) {
            scheduler.shutdownNow();
            scheduler = null;
        }
    }

    public MetadataStore metadata() {
        return metadata;
    }

    public Membership membership() {
        return membership;
    }

    /**
     * Serves a coordinator request.
     *
     * @return false if the message is not one the coordinator handles; nothing was sent then
     */
    public boolean handle(Message request, Connection connection) throws IOException {
        switch (request) {
            case Alloc alloc -> handleAlloc(alloc, connection);
            case Commit commit -> handleCommit(commit, connection);
            case Discover ignored -> handleDiscover(connection);
            case Del del -> handleDel(del, connection);
            case ListFiles list -> handleList(list, connection);
            case Locate locate -> handleLocate(locate, connection);
            default -> {
                return false;
            }
        }
        return true;
    }

    // ALLOC <name> <size> -> NODES <fileId> <idA> <hostA:portA> <idB> <hostB:portB>
    private void handleAlloc(Alloc alloc, Connection connection) throws IOException {
        List<NodeInfo> chosen = membership.members().stream()
                .filter(member -> member.health() == Membership.Health.ACTIV)
                .filter(member -> member.heartbeat().freeBytes() >= alloc.size())
                .sorted(Comparator.comparingLong((Membership.Member m) -> m.heartbeat().freeBytes()).reversed())
                .limit(REPLICATION_FACTOR)
                .map(member -> member.heartbeat().node())
                .toList();

        if (chosen.size() < REPLICATION_FACTOR) {
            connection.send(new Error("Need " + REPLICATION_FACTOR + " ACTIV nodes with at least "
                    + alloc.size() + " free bytes"));
            return;
        }

        FileMeta file;
        try {
            List<UUID> replicaIds = chosen.stream().map(NodeInfo::id).toList();
            file = metadata.allocate(alloc.name(), alloc.size(), replicaIds);
        } catch (IllegalStateException e) {
            connection.send(new Error(e.getMessage()));
            return;
        }

        List<Nodes.Replica> replicas = chosen.stream().map(Nodes.Replica::of).toList();
        System.out.printf("[alloc] %s (%s, %d bytes) -> %s%n", file.id(), file.name(), file.size(),
                replicas.stream().map(Nodes.Replica::address).toList());
        connection.send(new Nodes(file.id(), replicas));
    }

    // COMMIT <fileId> <sha256> <nodeId>...
    private void handleCommit(Commit commit, Connection connection) throws IOException {
        FileMeta file = metadata.commit(commit.fileId(), commit.checksum(), commit.replicas()).orElse(null);
        if (file == null) {
            // Never allocated, deleted meanwhile, or PENDING for too long and collected.
            connection.send(new Error("Unknown file " + commit.fileId()));
            return;
        }

        System.out.printf("[commit] %s (%s, %d bytes) on %s%n", file.id(), file.name(), file.size(), file.replicas());
        connection.send(new Ok());
    }

    // DISCOVER -> MEMBERS, straight from the membership table
    private void handleDiscover(Connection connection) throws IOException {
        Instant now = Instant.now();
        List<Members.Member> members = membership.members().stream()
                .map(member -> new Members.Member(
                        member.heartbeat().node(),
                        member.heartbeat().role(),
                        member.health().name(),
                        member.heartbeat().freeBytes(),
                        Math.max(0, Duration.between(member.lastSeen(), now).toMillis())))
                .toList();

        connection.send(new Members(members));
    }

    // LIST [<limit>] [<offset>] -> FILES, only COMMITTED files, in upload order
    private void handleList(ListFiles list, Connection connection) throws IOException {
        MetadataStore.Page page = metadata.page(list.limit(), list.offset());
        List<FileList.Entry> files = page.files().stream()
                .map(file -> new FileList.Entry(file.id(), file.name(), file.size(), file.createdAt()))
                .toList();

        connection.send(new FileList(page.total(), files));
    }

    // LOCATE <name|id> -> LOCATIONS or NOT_FOUND
    private void handleLocate(Locate locate, Connection connection) throws IOException {
        FileMeta file = metadata.find(locate.nameOrId()).orElse(null);
        if (file == null) {
            connection.send(new NotFound());
            return;
        }

        List<Locations.Replica> replicas = file.replicas().stream()
                .flatMap(id -> membership.find(id).stream())
                .map(member -> new Locations.Replica(member.heartbeat().node(), member.health().name()))
                .toList();

        connection.send(new Locations(file.id(), file.name(), file.size(), file.checksum(), replicas));
    }

    // DEL <name|id>
    private void handleDel(Del del, Connection connection) throws IOException {
        FileMeta file = metadata.remove(del.nameOrId()).orElse(null);
        if (file == null) {
            connection.send(new NotFound());
            return;
        }

        System.out.printf("[del] %s (%s)%n", file.id(), file.name());
        // Out of the metadata the file is gone for every client already; the bytes on the nodes
        // are cleaned up afterwards, so a dead replica cannot hold up the answer.
        connection.send(new Ok());
        dropCopies(file);
    }

    /**
     * Tells every replica of {@code file} to delete its copy, in the background. A replica that is
     * CAZUT or does not answer keeps an orphan copy, which only costs disk space: no metadata
     * points at it any more.
     */
    void dropCopies(FileMeta file) {
        for (UUID replica : file.replicas()) {
            Thread.ofVirtual().name("drop-" + file.id()).start(() -> drop(file.id(), replica));
        }
    }

    private void drop(UUID fileId, UUID replica) {
        Membership.Member member = membership.members().stream()
                .filter(candidate -> candidate.heartbeat().node().id().equals(replica))
                .findFirst()
                .orElse(null);
        if (member == null || member.health() == Membership.Health.CAZUT) {
            System.err.printf("[drop] %s: node %s is not reachable, its copy stays on disk%n", fileId, replica);
            return;
        }

        NodeInfo node = member.heartbeat().node();
        try (Connection connection = Connection.open(InetSocketAddress.createUnresolved(node.host(), node.tcpPort()))) {
            connection.send(new Drop(fileId));
            Message reply = connection.receive();
            if (!(reply instanceof Ok) && !(reply instanceof NotFound)) {
                System.err.printf("[drop] %s on %s: %s%n", fileId, replica, reply.encode());
            }
        } catch (IOException e) {
            System.err.printf("[drop] %s on %s failed: %s%n", fileId, replica, e.getMessage());
        }
    }
}
