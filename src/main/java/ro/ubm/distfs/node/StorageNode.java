package ro.ubm.distfs.node;

import ro.ubm.distfs.common.Connection;
import ro.ubm.distfs.common.Message;
import ro.ubm.distfs.common.Protocol;
import ro.ubm.distfs.common.Role;
import ro.ubm.distfs.common.TcpServer;
import ro.ubm.distfs.coordinator.Coordinator;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * A storage node: the file store, the membership view, discovery and the messages it serves.
 * The sockets themselves belong to {@link TcpServer} and {@link Discovery}; this class only
 * decides what a request means. A node running as {@code COORDINATOR} also runs a
 * {@link Coordinator}, which gets every request first.
 */
public final class StorageNode implements AutoCloseable {

    private final NodeConfig config;
    private final Membership membership;
    private final BullyElection bully;

    private volatile Coordinator coordinator;
    private volatile TcpServer tcp;
    private volatile Discovery discovery;
    private FileStore store;

    public StorageNode(NodeConfig config) {
        this.config = config;
        this.membership = new Membership(config.suspectAfter(), config.failAfter());
        this.coordinator = config.role() == Role.COORDINATOR ? new Coordinator(membership) : null;
        this.bully = new BullyElection(config.self().id(), membership, this::becomeCoordinator, this::stepDown);
        this.membership.setOnCoordinatorLost(bully::triggerElection);
    }

    public void start() throws IOException {
        try {
            store = new FileStore(Path.of("data", config.self().id().toString()));

            tcp = new TcpServer(config.self().tcpPort(), this::serve);
            tcp.start();

            discovery = new Discovery(config, membership);
            discovery.start();

            if (coordinator != null) {
                coordinator.start();
            }
        } catch (IOException e) {
            close();
            throw e;
        }

        System.out.println(config);
    }

    /**
     * Starts the node and blocks until the process is interrupted or the JVM shuts down.
     * The node is closed on the way out.
     */
    public void run() throws IOException, InterruptedException {
        start();
        Runtime.getRuntime().addShutdownHook(new Thread(this::close, "node-shutdown"));
        System.out.println("Press Ctrl+C to stop.");
        try {
            // Parks this thread: Main passes the exit code of call() straight to System.exit,
            // so returning here would end the process. Ctrl+C ends it through the hook above.
            Thread.currentThread().join();
        } catch (InterruptedException e) {
            close();
            throw e;
        }
    }

    private synchronized void becomeCoordinator() {
        if (coordinator == null) {
            Coordinator elected = new Coordinator(membership);
            elected.start();
            coordinator = elected;
        }
        if (discovery != null) {
            discovery.setRole(Role.COORDINATOR);
        }
    }

    private synchronized void stepDown() {
        if (coordinator != null) {
            coordinator.close();
            coordinator = null;
        }
        if (discovery != null) {
            discovery.setRole(Role.NODE);
        }
    }

    private void serve(Message request, Connection connection) throws IOException {
        Coordinator activeCoordinator = coordinator;
        if (activeCoordinator != null && activeCoordinator.handle(request, connection)) {
            return;
        }

        switch (request) {
            case Message.Put put -> handlePut(put, connection);
            case Message.Replicate replicate -> handleReplicate(replicate, connection);
            case Message.Get get -> handleGet(get, connection);
            case Message.Drop drop -> handleDrop(drop, connection);
            case Message.Election election -> bully.onElection(election, connection);
            case Message.Leader leader -> bully.onLeader(leader, connection);
            default -> {
                String tag = request.encode().split(" ", 2)[0];
                connection.send(new Message.Error("Unknown message: " + tag));
            }
        }
    }

    // PUT <fileId> <name> <size> <sha256> [<nextHost:port>]
    private void handlePut(Message.Put put, Connection connection) throws IOException {
        try {
            store.write(put.fileId(), connection.body(), put.size(), put.checksum());
        } catch (IOException e) {
            connection.send(new Message.Error(e.getMessage()));
            return;
        }
        System.out.printf("[put] stored %s (%s, %d bytes)%n", put.fileId(), put.name(), put.size());

        InetSocketAddress nextAddress;
        try {
            nextAddress = put.nextNode() != null ? addressOf(put.nextNode()) : null;
        } catch (IOException e) {
            store.delete(put.fileId());
            connection.send(new Message.Error(e.getMessage()));
            return;
        }

        if (nextAddress != null) {
            try {
                replicate(put, nextAddress);
            } catch (IOException e) {
                System.err.printf("[replicate] %s to %s failed: %s%n", put.fileId(), put.nextNode(), e.getMessage());
                store.delete(put.fileId());
                connection.send(new Message.Error("REPLICATE to " + put.nextNode() + " failed: " + e.getMessage()));
                return;
            }
        }

        // The client only hears STORED once the coordinator has the file as COMMITTED.
        try {
            commit(put, nextAddress);
        } catch (IOException e) {
            System.err.printf("[commit] %s failed: %s%n", put.fileId(), e.getMessage());
            store.delete(put.fileId());
            if (nextAddress != null) {
                dropReplica(put.fileId(), nextAddress);
            }
            connection.send(new Message.Error("COMMIT failed: " + e.getMessage()));
            return;
        }

        connection.send(new Message.Stored());
    }

    /**
     * Forwards the verified local copy to {@code nextAddress} as REPLICATE and awaits STORED.
     */
    private void replicate(Message.Put put, InetSocketAddress nextAddress) throws IOException {
        Path path = store.find(put.fileId());
        if (path == null) {
            throw new IOException("local copy of " + put.fileId() + " is gone");
        }

        Message reply;
        try (Connection next = Connection.open(nextAddress);
             InputStream fileIn = Files.newInputStream(path)) {
            next.send(Message.Replicate.of(put), fileIn, put.size());
            reply = next.receive();
        }

        switch (reply) {
            case Message.Stored ignored ->
                    System.out.printf("[replicate] %s confirmed STORED by %s%n", put.fileId(), put.nextNode());
            case Message.Error error -> throw new IOException(error.reason());
            default -> throw new IOException("unexpected reply " + reply.encode());
        }
    }

    private void dropReplica(UUID fileId, InetSocketAddress nextAddress) {
        try (Connection next = Connection.open(nextAddress)) {
            next.send(new Message.Drop(fileId));
            next.receive();
        } catch (IOException e) {
            System.err.printf("[drop] %s on %s failed: %s%n", fileId, nextAddress, e.getMessage());
        }
    }

    // REPLICATE <fileId> <name> <size> <sha256> -> STORED once on disk, or ERROR
    private void handleReplicate(Message.Replicate replicate, Connection connection) throws IOException {
        try {
            store.write(replicate.fileId(), connection.body(), replicate.size(), replicate.checksum());
        } catch (IOException e) {
            System.err.printf("[replicate] %s not stored: %s%n", replicate.fileId(), e.getMessage());
            connection.send(new Message.Error(e.getMessage()));
            return;
        }
        System.out.printf("[replicate] stored %s (%s, %d bytes)%n",
                replicate.fileId(), replicate.name(), replicate.size());
        connection.send(new Message.Stored());
    }

    private void commit(Message.Put put, InetSocketAddress nextAddress) throws IOException {
        Membership.Member coordinatorNode = membership.coordinator()
                .orElseThrow(() -> new IOException("no ACTIV coordinator"));

        List<UUID> replicas = new ArrayList<>();
        replicas.add(config.self().id());
        if (nextAddress != null) {
            UUID nextId = membership.findByAddress(nextAddress.getHostString(), nextAddress.getPort())
                    .map(member -> member.heartbeat().node().id())
                    .orElseThrow(() -> new IOException("no known node at " + put.nextNode()));
            replicas.add(nextId);
        }

        InetSocketAddress address = InetSocketAddress.createUnresolved(
                coordinatorNode.heartbeat().node().host(), coordinatorNode.heartbeat().node().tcpPort());
        try (Connection coordinatorConnection = Connection.open(address)) {
            coordinatorConnection.send(new Message.Commit(put.fileId(), put.checksum(), replicas));

            Message reply = coordinatorConnection.receive();
            if (reply instanceof Message.Error error) {
                throw new IOException(error.reason());
            }
            if (!(reply instanceof Message.Ok)) {
                throw new IOException("unexpected reply " + reply.encode());
            }
        }
    }

    private static InetSocketAddress addressOf(String hostPort) throws IOException {
        int colon = hostPort.lastIndexOf(':');
        try {
            String host = hostPort.substring(0, colon);
            int port = Integer.parseInt(hostPort.substring(colon + 1));
            return InetSocketAddress.createUnresolved(host, port);
        } catch (IndexOutOfBoundsException | IllegalArgumentException e) {
            throw new IOException("bad node address " + hostPort, e);
        }
    }

    // GET <fileId>
    private void handleGet(Message.Get get, Connection connection) throws IOException {
        Path path = store.find(get.fileId());
        if (path == null) {
            connection.send(new Message.NotFound());
            return;
        }

        long size = Files.size(path);
        String checksum;
        try (InputStream fileIn = Files.newInputStream(path)) {
            checksum = Protocol.checksum(fileIn, size);
        }

        try (InputStream fileIn = Files.newInputStream(path)) {
            connection.send(new Message.File(size, checksum), fileIn, size);
        }
        System.out.printf("[get] sent %s (%d bytes)%n", get.fileId(), size);
    }

    // DROP <fileId>
    private void handleDrop(Message.Drop drop, Connection connection) throws IOException {
        if (store.delete(drop.fileId())) {
            System.out.printf("[drop] deleted %s%n", drop.fileId());
            connection.send(new Message.Ok());
        } else {
            connection.send(new Message.NotFound());
        }
    }

    @Override
    public void close() {
        bully.close();

        Coordinator activeCoordinator = coordinator;
        if (activeCoordinator != null) {
            activeCoordinator.close();
            coordinator = null;
        }

        Discovery activeDiscovery = discovery;
        if (activeDiscovery != null) {
            activeDiscovery.close();
            discovery = null;
        }

        TcpServer activeTcp = tcp;
        if (activeTcp != null) {
            try {
                activeTcp.close();
            } catch (IOException e) {
                System.err.println("[tcp] close failed: " + e.getMessage());
            } finally {
                tcp = null;
            }
        }
    }
}
