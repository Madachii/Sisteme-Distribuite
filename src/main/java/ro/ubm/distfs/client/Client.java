package ro.ubm.distfs.client;

import ro.ubm.distfs.common.AtomicFile;
import ro.ubm.distfs.common.Connection;
import ro.ubm.distfs.common.Message;
import ro.ubm.distfs.common.Protocol;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Talks to the coordinator for metadata and directly to storage nodes for file bytes.
 */
public final class Client {

    private final InetSocketAddress coordinator;

    public Client(InetSocketAddress coordinator) {
        this.coordinator = Objects.requireNonNull(coordinator, "coordinator");
    }

    /**
     * Asks the coordinator to allocate an ID and 2 storage nodes for a new file.
     */
    public Message.Nodes alloc(String name, long size) throws IOException {
        try (Connection connection = Connection.open(coordinator)) {
            connection.send(new Message.Alloc(name, size));

            Message reply = connection.receive();
            if (reply instanceof Message.Nodes nodes) {
                return nodes;
            }
            if (reply instanceof Message.Error error) {
                throw new IOException("Coordinator refused ALLOC: " + error.reason());
            }
            throw new IOException("Unexpected reply: " + reply.encode());
        }
    }

    public UUID put(String name, Path file) throws IOException {
        if (!Protocol.isValidName(name)) {
            throw new IOException("Invalid name '" + name + "': no spaces or '/' allowed");
        }
        if (!Files.isRegularFile(file)) {
            throw new IOException("Not a file: " + file);
        }

        long size = Files.size(file);
        String checksum;
        try (InputStream fileIn = Files.newInputStream(file)) {
            checksum = Protocol.checksum(fileIn, size);
        }

        Message.Nodes allocated = alloc(name, size);
        Message.Nodes.Replica primary = allocated.replicas().getFirst();
        String nextNode = allocated.replicas().size() > 1 ? allocated.replicas().get(1).address() : null;

        try (Connection connection = Connection.open(primary.socketAddress());
             InputStream fileIn = Files.newInputStream(file)) {

            connection.send(new Message.Put(allocated.fileId(), name, size, checksum, nextNode), fileIn, size);

            Message reply = connection.receive();
            if (reply instanceof Message.Stored) {
                return allocated.fileId();
            }
            if (reply instanceof Message.Error error) {
                throw new IOException("Node refused file: " + error.reason());
            }
            throw new IOException("Unexpected reply: " + reply.encode());
        }
    }

    /**
     * The nodes of the cluster as the coordinator sees them.
     */
    public List<Message.Members.Member> discover() throws IOException {
        try (Connection connection = Connection.open(coordinator)) {
            connection.send(new Message.Discover());

            Message reply = connection.receive();
            if (reply instanceof Message.Members members) {
                return members.members();
            }
            if (reply instanceof Message.Error error) {
                throw new IOException("Coordinator refused DISCOVER: " + error.reason());
            }
            throw new IOException("Unexpected reply: " + reply.encode());
        }
    }

    /**
     * One page of the files that can be downloaded, in upload order.
     */
    public Message.FileList list(int limit, int offset) throws IOException {
        try (Connection connection = Connection.open(coordinator)) {
            connection.send(new Message.ListFiles(limit, offset));

            Message reply = connection.receive();
            if (reply instanceof Message.FileList files) {
                return files;
            }
            if (reply instanceof Message.Error error) {
                throw new IOException("Coordinator refused LIST: " + error.reason());
            }
            throw new IOException("Unexpected reply: " + reply.encode());
        }
    }

    /**
     * Deletes a file from the cluster.
     *
     * @return false if the coordinator has no such file
     */
    public boolean delete(String nameOrId) throws IOException {
        try (Connection connection = Connection.open(coordinator)) {
            connection.send(new Message.Del(nameOrId));

            Message reply = connection.receive();
            if (reply instanceof Message.Ok) {
                return true;
            }
            if (reply instanceof Message.NotFound) {
                return false;
            }
            if (reply instanceof Message.Error error) {
                throw new IOException("Coordinator refused DEL: " + error.reason());
            }
            throw new IOException("Unexpected reply: " + reply.encode());
        }
    }

    /**
     * Looks up a file's metadata and replica locations on the coordinator.
     */
    public Optional<Message.Locations> locate(String nameOrId) throws IOException {
        try (Connection connection = Connection.open(coordinator)) {
            connection.send(new Message.Locate(nameOrId));

            Message reply = connection.receive();
            if (reply instanceof Message.Locations locations) {
                return Optional.of(locations);
            }
            if (reply instanceof Message.NotFound) {
                return Optional.empty();
            }
            if (reply instanceof Message.Error error) {
                throw new IOException("Coordinator refused LOCATE: " + error.reason());
            }
            throw new IOException("Unexpected reply: " + reply.encode());
        }
    }

    /**
     * Locates a file on the coordinator and downloads it from an available replica, falling back
     * to another replica if one is unreachable or corrupted.
     *
     * @return false if the coordinator does not know the file
     */
    public boolean get(String nameOrId, Path destination) throws IOException {
        Message.Locations locations = locate(nameOrId).orElse(null);
        if (locations == null) {
            return false;
        }
        if (locations.replicas().isEmpty()) {
            throw new IOException("No known replicas for " + nameOrId);
        }

        List<Message.Locations.Replica> ordered = locations.replicas().stream()
                .sorted(Comparator.comparingInt(replica -> healthRank(replica.health())))
                .toList();

        IOException lastFailure = null;
        for (Message.Locations.Replica replica : ordered) {
            try {
                if (getFromNode(replica.socketAddress(), locations.id(), locations.checksum(), destination)) {
                    return true;
                }
            } catch (IOException e) {
                lastFailure = e;
            }
        }

        if (lastFailure != null) {
            throw new IOException("All replicas failed for " + nameOrId + ": " + lastFailure.getMessage(), lastFailure);
        }
        throw new IOException("File missing on all known replicas for " + nameOrId);
    }

    private static int healthRank(String health) {
        return switch (health) {
            case "ACTIV" -> 0;
            case "SUSPECT" -> 1;
            default -> 2;
        };
    }

    private boolean getFromNode(InetSocketAddress node, UUID id, String expectedChecksum, Path destination)
            throws IOException {
        try (Connection connection = Connection.open(node)) {
            connection.send(new Message.Get(id));

            Message reply = connection.receive();
            if (reply instanceof Message.NotFound) {
                return false;
            }
            if (!(reply instanceof Message.File file)) {
                throw new IOException("Unexpected reply: " + reply.encode());
            }

            if (expectedChecksum != null && !file.checksum().equalsIgnoreCase(expectedChecksum)) {
                throw new IOException("Replica checksum mismatch: expected " + expectedChecksum + ", got " + file.checksum());
            }

            String expected = expectedChecksum != null ? expectedChecksum : file.checksum();
            AtomicFile.write(destination, out -> connection.receiveBody(out, file.size(), expected));
            return true;
        }
    }
}
