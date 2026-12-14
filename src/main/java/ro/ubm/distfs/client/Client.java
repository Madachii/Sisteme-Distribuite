package ro.ubm.distfs.client;

import ro.ubm.distfs.common.AtomicFile;
import ro.ubm.distfs.common.Connection;
import ro.ubm.distfs.common.Protocol;
import ro.ubm.distfs.common.message.Alloc;
import ro.ubm.distfs.common.message.Del;
import ro.ubm.distfs.common.message.Discover;
import ro.ubm.distfs.common.message.Error;
import ro.ubm.distfs.common.message.File;
import ro.ubm.distfs.common.message.FileList;
import ro.ubm.distfs.common.message.Get;
import ro.ubm.distfs.common.message.ListFiles;
import ro.ubm.distfs.common.message.Locate;
import ro.ubm.distfs.common.message.Locations;
import ro.ubm.distfs.common.message.Members;
import ro.ubm.distfs.common.message.Message;
import ro.ubm.distfs.common.message.Nodes;
import ro.ubm.distfs.common.message.NotFound;
import ro.ubm.distfs.common.message.Ok;
import ro.ubm.distfs.common.message.Put;
import ro.ubm.distfs.common.message.Stored;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Talks to storage nodes and to the coordinator over TCP.
 */
public final class Client {

    /**
     * Asks the coordinator to allocate an ID and 2 storage nodes for a new file.
     */
    public Nodes alloc(InetSocketAddress coordinator, String name, long size) throws IOException {
        try (Connection connection = Connection.open(coordinator)) {
            connection.send(new Alloc(name, size));

            Message reply = connection.receive();
            if (reply instanceof Nodes nodes) {
                return nodes;
            }
            if (reply instanceof Error error) {
                throw new IOException("Coordinator refused ALLOC: " + error.reason());
            }
            throw new IOException("Unexpected reply: " + reply.encode());
        }
    }

    public UUID put(InetSocketAddress coordinator, String name, Path file) throws IOException {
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

        Nodes allocated = alloc(coordinator, name, size);
        Nodes.Replica primary = allocated.replicas().get(0);
        String nextNode = allocated.replicas().size() > 1 ? allocated.replicas().get(1).address() : null;

        try (Connection connection = Connection.open(primary.socketAddress());
             InputStream fileIn = Files.newInputStream(file)) {

            connection.send(new Put(allocated.fileId(), name, size, checksum, nextNode), fileIn, size);

            Message reply = connection.receive();
            if (reply instanceof Stored) {
                return allocated.fileId();
            }
            if (reply instanceof Error error) {
                throw new IOException("Node refused file: " + error.reason());
            }
            throw new IOException("Unexpected reply: " + reply.encode());
        }
    }

    /**
     * The nodes of the cluster as the coordinator sees them.
     */
    public List<Members.Member> discover(InetSocketAddress coordinator) throws IOException {
        try (Connection connection = Connection.open(coordinator)) {
            connection.send(new Discover());

            Message reply = connection.receive();
            if (reply instanceof Members members) {
                return members.members();
            }
            if (reply instanceof Error error) {
                throw new IOException("Coordinator refused DISCOVER: " + error.reason());
            }
            throw new IOException("Unexpected reply: " + reply.encode());
        }
    }

    /**
     * One page of the files that can be downloaded, in upload order.
     */
    public FileList list(InetSocketAddress coordinator, int limit, int offset) throws IOException {
        try (Connection connection = Connection.open(coordinator)) {
            connection.send(new ListFiles(limit, offset));

            Message reply = connection.receive();
            if (reply instanceof FileList files) {
                return files;
            }
            if (reply instanceof Error error) {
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
    public boolean delete(InetSocketAddress coordinator, String nameOrId) throws IOException {
        try (Connection connection = Connection.open(coordinator)) {
            connection.send(new Del(nameOrId));

            Message reply = connection.receive();
            if (reply instanceof Ok) {
                return true;
            }
            if (reply instanceof NotFound) {
                return false;
            }
            if (reply instanceof Error error) {
                throw new IOException("Coordinator refused DEL: " + error.reason());
            }
            throw new IOException("Unexpected reply: " + reply.encode());
        }
    }

    /**
     * Looks up a file's metadata and replica locations on the coordinator.
     */
    public Optional<Locations> locate(InetSocketAddress coordinator, String nameOrId) throws IOException {
        try (Connection connection = Connection.open(coordinator)) {
            connection.send(new Locate(nameOrId));

            Message reply = connection.receive();
            if (reply instanceof Locations locations) {
                return Optional.of(locations);
            }
            if (reply instanceof NotFound) {
                return Optional.empty();
            }
            if (reply instanceof Error error) {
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
    public boolean get(InetSocketAddress coordinator, String nameOrId, Path destination) throws IOException {
        Locations locations = locate(coordinator, nameOrId).orElse(null);
        if (locations == null) {
            return false;
        }
        if (locations.replicas().isEmpty()) {
            throw new IOException("No known replicas for " + nameOrId);
        }

        List<Locations.Replica> ordered = locations.replicas().stream()
                .sorted(Comparator.comparingInt(replica -> healthRank(replica.health())))
                .toList();

        IOException lastFailure = null;
        for (Locations.Replica replica : ordered) {
            try {
                if (get(replica.socketAddress(), locations.id(), locations.checksum(), destination)) {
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

    /**
     * Saves the file to {@code destination} only if its checksum matches the one sent by the node.
     *
     * @return false if the node does not have the file
     */
    public boolean get(InetSocketAddress node, UUID id, Path destination) throws IOException {
        return get(node, id, null, destination);
    }

    private boolean get(InetSocketAddress node, UUID id, String expectedChecksum, Path destination) throws IOException {
        try (Connection connection = Connection.open(node)) {

            connection.send(new Get(id));

            Message reply = connection.receive();
            if (reply instanceof NotFound) {
                return false;
            }
            if (!(reply instanceof File file)) {
                throw new IOException("Unexpected reply: " + reply.encode());
            }

            long size = file.size();
            String expected = expectedChecksum != null ? expectedChecksum : file.checksum();
            if (expectedChecksum != null && !file.checksum().equalsIgnoreCase(expectedChecksum)) {
                throw new IOException("Replica checksum mismatch: expected " + expectedChecksum + ", got " + file.checksum());
            }

            AtomicFile.write(destination, out -> connection.receiveBody(out, size, expected));
            return true;
        }
    }
}
