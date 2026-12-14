package ro.ubm.distfs.common.message;

import ro.ubm.distfs.common.NodeInfo;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Answer to ALLOC: {@code NODES <fileId> <nodeId> <host>:<port> [<nodeId> <host>:<port>...]}.
 */
public record Nodes(UUID fileId, List<Replica> replicas) implements Message {

    public record Replica(UUID id, String host, int tcpPort) {

        public Replica {
            Objects.requireNonNull(id, "id");
            if (host == null || host.isBlank()) {
                throw new IllegalArgumentException("host must not be blank");
            }
            if (tcpPort < 1 || tcpPort > 65_535) {
                throw new IllegalArgumentException("tcpPort must be between 1 and 65535");
            }
        }

        public static Replica of(NodeInfo node) {
            return new Replica(node.id(), node.host(), node.tcpPort());
        }

        public String address() {
            return host + ":" + tcpPort;
        }

        public InetSocketAddress socketAddress() {
            return InetSocketAddress.createUnresolved(host, tcpPort);
        }
    }

    public Nodes {
        Objects.requireNonNull(fileId, "fileId");
        replicas = List.copyOf(replicas);
        if (replicas.isEmpty()) {
            throw new IllegalArgumentException("NODES needs at least one replica");
        }
    }

    @Override
    public MessageType type() {
        return MessageType.NODES;
    }

    @Override
    public String encode() {
        List<String> fields = new ArrayList<>(1 + replicas.size() * 2);
        fields.add(fileId.toString());
        for (Replica replica : replicas) {
            fields.add(replica.id().toString());
            fields.add(replica.address());
        }
        return Message.line(type(), fields.toArray(String[]::new));
    }

    static Nodes decode(String body) {
        FieldReader reader = new FieldReader(MessageType.NODES, body, 3, Integer.MAX_VALUE);
        if ((body.split(" ").length - 1) % 2 != 0) {
            throw new IllegalArgumentException("NODES needs fileId followed by <nodeId> <host:port> pairs: " + body);
        }

        UUID fileId = reader.nextUUID();
        List<Replica> replicas = new ArrayList<>();
        while (reader.hasNext()) {
            UUID id = reader.nextUUID();
            String hostPort = reader.nextString();
            int colon = hostPort.lastIndexOf(':');
            if (colon <= 0 || colon == hostPort.length() - 1) {
                throw new IllegalArgumentException("Invalid node address: " + hostPort);
            }
            String host = hostPort.substring(0, colon);
            int port = Integer.parseInt(hostPort.substring(colon + 1));
            replicas.add(new Replica(id, host, port));
        }
        return new Nodes(fileId, replicas);
    }
}
