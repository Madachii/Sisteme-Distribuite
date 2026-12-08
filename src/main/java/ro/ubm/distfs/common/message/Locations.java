package ro.ubm.distfs.common.message;

import ro.ubm.distfs.common.NodeInfo;
import ro.ubm.distfs.common.Protocol;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Answer to LOCATE: {@code LOCATIONS <fileId> <name> <size> <checksum> [<nodeId> <host> <tcpPort> <health>]...}.
 */
public record Locations(UUID id, String name, long size, String checksum, List<Replica> replicas) implements Message {

    private static final int HEADER_FIELDS = 4;
    private static final int REPLICA_FIELDS = 4;
    private static final Set<String> HEALTH = Set.of("ACTIV", "SUSPECT", "CAZUT");

    public record Replica(NodeInfo node, String health) {

        public Replica {
            Objects.requireNonNull(node, "node");
            if (!HEALTH.contains(health)) {
                throw new IllegalArgumentException("Unknown health: " + health);
            }
        }

        public InetSocketAddress socketAddress() {
            return InetSocketAddress.createUnresolved(node.host(), node.tcpPort());
        }
    }

    public Locations {
        Objects.requireNonNull(id, "id");
        if (name == null || !Protocol.isValidName(name)) {
            throw new IllegalArgumentException("Invalid name: " + name);
        }
        if (size < 0) {
            throw new IllegalArgumentException("size must not be negative");
        }
        Objects.requireNonNull(checksum, "checksum");
        replicas = List.copyOf(replicas);
    }

    @Override
    public MessageType type() {
        return MessageType.LOCATIONS;
    }

    @Override
    public String encode() {
        List<String> fields = new ArrayList<>(HEADER_FIELDS + replicas.size() * 2);
        fields.add(id.toString());
        fields.add(name);
        fields.add(Long.toString(size));
        fields.add(checksum);
        for (Replica replica : replicas) {
            fields.add(replica.node().encode());
            fields.add(replica.health());
        }
        return Message.line(type(), fields.toArray(String[]::new));
    }

    static Locations decode(String body) {
        FieldReader reader = new FieldReader(MessageType.LOCATIONS, body, HEADER_FIELDS, Integer.MAX_VALUE);
        if ((body.split(" ").length - HEADER_FIELDS) % REPLICA_FIELDS != 0) {
            throw new IllegalArgumentException(
                    "LOCATIONS needs 4 file fields followed by groups of " + REPLICA_FIELDS + " replica fields: " + body);
        }

        UUID id = reader.nextUUID();
        String name = reader.nextString();
        long size = reader.nextLong();
        String checksum = reader.nextString();

        List<Replica> replicas = new ArrayList<>();
        while (reader.hasNext()) {
            NodeInfo node = new NodeInfo(reader.nextUUID(), reader.nextString(), reader.nextInt());
            replicas.add(new Replica(node, reader.nextString()));
        }
        return new Locations(id, name, size, checksum, replicas);
    }
}
