package ro.ubm.distfs.client;

import ro.ubm.distfs.common.message.FileList;
import ro.ubm.distfs.common.message.Locations;
import ro.ubm.distfs.common.message.Members;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Shared state for one interactive client session.
 *
 * <p>The uploaded map is a temporary stand-in for LOCATE: it only remembers
 * names uploaded by this client process.</p>
 */
public final class ClientSession {

    private final Client client;
    private final InetSocketAddress node;
    private final InetSocketAddress coordinator;
    private final Map<String, UUID> uploaded = new HashMap<>();

    public ClientSession(Client client, InetSocketAddress node, InetSocketAddress coordinator) {
        this.client = Objects.requireNonNull(client, "client");
        this.node = Objects.requireNonNull(node, "node");
        this.coordinator = Objects.requireNonNull(coordinator, "coordinator");
    }

    public boolean delete(String nameOrId) throws IOException {
        boolean deleted = client.delete(coordinator, nameOrId);
        if (deleted) {
            uploaded.remove(nameOrId);
            uploaded.values().removeIf(id -> id.toString().equals(nameOrId));
        }
        return deleted;
    }

    public List<Members.Member> discover() throws IOException {
        return client.discover(coordinator);
    }

    public FileList list(int limit, int offset) throws IOException {
        return client.list(coordinator, limit, offset);
    }

    public Optional<Locations> locate(String nameOrId) throws IOException {
        return client.locate(coordinator, nameOrId);
    }

    public UUID put(String name, Path file) throws IOException {
        UUID id = client.put(coordinator, name, file);
        uploaded.put(name, id);
        return id;
    }

    public boolean get(String nameOrId, Path destination) throws IOException {
        return client.get(coordinator, nameOrId, destination);
    }

    public boolean get(UUID id, Path destination) throws IOException {
        return client.get(node, id, destination);
    }

    public UUID resolve(String nameOrId) {
        try {
            return UUID.fromString(nameOrId);
        } catch (IllegalArgumentException e) {
            return uploaded.get(nameOrId);
        }
    }
}
