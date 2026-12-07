package ro.ubm.distfs.node;

import ro.ubm.distfs.common.Connection;
import ro.ubm.distfs.common.Protocol;
import ro.ubm.distfs.common.Role;
import ro.ubm.distfs.common.TcpServer;
import ro.ubm.distfs.common.message.Commit;
import ro.ubm.distfs.common.message.Drop;
import ro.ubm.distfs.common.message.Error;
import ro.ubm.distfs.common.message.File;
import ro.ubm.distfs.common.message.Get;
import ro.ubm.distfs.common.message.Message;
import ro.ubm.distfs.common.message.NotFound;
import ro.ubm.distfs.common.message.Ok;
import ro.ubm.distfs.common.message.Put;
import ro.ubm.distfs.common.message.Stored;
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
 * decides what a request means. A node started with {@code --role COORDINATOR} also runs a
 * {@link Coordinator}, which gets every request first.
 */
public final class StorageNode implements AutoCloseable {

    private final NodeConfig config;
    private final Membership membership;
    private final Coordinator coordinator;

    private TcpServer tcp;
    private Discovery discovery;
    private FileStore store;

    public StorageNode(NodeConfig config) {
        this.config = config;
        this.membership = new Membership(config.suspectAfter(), config.failAfter());
        this.coordinator = config.role() == Role.COORDINATOR ? new Coordinator(membership) : null;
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

    public Membership membership() {
        return membership;
    }

    private void serve(Message request, Connection connection) throws IOException {
        if (coordinator != null && coordinator.handle(request, connection)) {
            return;
        }

        switch (request) {
            case Put put -> handlePut(put, connection);
            case Get get -> handleGet(get, connection);
            case Drop drop -> handleDrop(drop, connection);
            default -> connection.send(new Error("Unknown message: " + request.type()));
        }
    }

    // PUT <fileId> <name> <size> <sha256> [<nextHost:port>]
    private void handlePut(Put put, Connection connection) throws IOException {
        try {
            store.write(put.fileId(), connection.body(), put.size(), put.checksum());
        } catch (IOException e) {
            connection.send(new Error(e.getMessage()));
            return;
        }
        System.out.printf("[put] stored %s (%s, %d bytes)%n", put.fileId(), put.name(), put.size());

        // TODO(#28): forward to put.nextNode() as REPLICATE; on failure answer ERROR without COMMIT.

        // The client only hears STORED once the coordinator has the file as COMMITTED, so a
        // file is never reported stored while it could still vanish from the metadata.
        try {
            commit(put);
        } catch (IOException e) {
            System.err.printf("[commit] %s failed: %s%n", put.fileId(), e.getMessage());
            store.delete(put.fileId()); // nobody will ever ask for these bytes
            connection.send(new Error("COMMIT failed: " + e.getMessage()));
            return;
        }

        connection.send(new Stored());
    }

    /**
     * Tells the coordinator that the copies of {@code put} are written: this node and, if the
     * file was forwarded, the next one.
     */
    private void commit(Put put) throws IOException {
        Membership.Member coordinatorNode = membership.coordinator()
                .orElseThrow(() -> new IOException("no ACTIV coordinator"));

        List<UUID> replicas = new ArrayList<>();
        replicas.add(config.self().id());
        if (put.nextNode() != null) {
            replicas.add(nodeAt(put.nextNode()));
        }

        InetSocketAddress address = InetSocketAddress.createUnresolved(
                coordinatorNode.heartbeat().node().host(), coordinatorNode.heartbeat().node().tcpPort());
        try (Connection coordinatorConnection = Connection.open(address)) {
            coordinatorConnection.send(new Commit(put.fileId(), put.checksum(), replicas));

            Message reply = coordinatorConnection.receive();
            if (reply instanceof Error error) {
                throw new IOException(error.reason());
            }
            if (!(reply instanceof Ok)) {
                throw new IOException("unexpected reply " + reply.encode());
            }
        }
    }

    // host:port as sent in PUT -> the ID of the node listening there
    private UUID nodeAt(String hostPort) throws IOException {
        int colon = hostPort.lastIndexOf(':');
        try {
            String host = hostPort.substring(0, colon);
            int port = Integer.parseInt(hostPort.substring(colon + 1));
            return membership.findByAddress(host, port)
                    .map(member -> member.heartbeat().node().id())
                    .orElseThrow(() -> new IOException("no known node at " + hostPort));
        } catch (IndexOutOfBoundsException | NumberFormatException e) {
            throw new IOException("bad node address " + hostPort, e);
        }
    }

    // GET <fileId>
    private void handleGet(Get get, Connection connection) throws IOException {
        Path path = store.find(get.fileId());
        if (path == null) {
            connection.send(new NotFound());
            return;
        }

        long size = Files.size(path);
        String checksum;
        try (InputStream fileIn = Files.newInputStream(path)) {
            checksum = Protocol.checksum(fileIn, size);
        }

        try (InputStream fileIn = Files.newInputStream(path)) {
            connection.send(new File(size, checksum), fileIn, size);
        }
        System.out.printf("[get] sent %s (%d bytes)%n", get.fileId(), size);
    }

    // DROP <fileId>
    private void handleDrop(Drop drop, Connection connection) throws IOException {
        if (store.delete(drop.fileId())) {
            System.out.printf("[drop] deleted %s%n", drop.fileId());
            connection.send(new Ok());
        } else {
            connection.send(new NotFound());
        }
    }

    @Override
    public void close() {
        if (coordinator != null) {
            coordinator.close();
        }

        if (discovery != null) {
            discovery.close();
            discovery = null;
        }

        if (tcp != null) {
            try {
                tcp.close();
            } catch (IOException e) {
                System.err.println("[tcp] close failed: " + e.getMessage());
            } finally {
                tcp = null;
            }
        }
    }
}
