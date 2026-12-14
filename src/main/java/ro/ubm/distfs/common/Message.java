package ro.ubm.distfs.common;

import java.net.InetSocketAddress;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Protocol messages: one text line starting with a tag followed by space-separated fields
 * (docs/cerinte.md).
 */
public sealed interface Message {

    Set<String> HEALTH = Set.of("ACTIV", "SUSPECT", "CAZUT");

    /**
     * The full wire line, without the trailing newline.
     */
    String encode();

    /**
     * Turns a wire line into the message it names.
     *
     * @throws IllegalArgumentException if the line is not a well-formed message
     */
    static Message decode(String line) {
        String trimmed = line.strip();
        int space = trimmed.indexOf(' ');
        String tag = space < 0 ? trimmed : trimmed.substring(0, space);
        String body = space < 0 ? "" : trimmed.substring(space + 1);

        return switch (tag) {
            case "HEARTBEAT" -> Heartbeat.decode(body);
            case "BYE" -> Bye.decode(body);
            case "ELECTION" -> Election.decode(body);
            case "COORDINATOR" -> Leader.decode(body);
            case "ALLOC" -> Alloc.decode(body);
            case "NODES" -> Nodes.decode(body);
            case "PUT" -> Put.decode(body);
            case "REPLICATE" -> Replicate.decode(body);
            case "GET" -> Get.decode(body);
            case "STORED" -> {
                expectEmpty("STORED", body);
                yield new Stored();
            }
            case "FILE" -> File.decode(body);
            case "NOT_FOUND" -> {
                expectEmpty("NOT_FOUND", body);
                yield new NotFound();
            }
            case "ERROR" -> new Error(body);
            case "COMMIT" -> Commit.decode(body);
            case "OK" -> {
                expectEmpty("OK", body);
                yield new Ok();
            }
            case "DISCOVER" -> {
                expectEmpty("DISCOVER", body);
                yield new Discover();
            }
            case "MEMBERS" -> Members.decode(body);
            case "DEL" -> Del.decode(body);
            case "DROP" -> Drop.decode(body);
            case "LIST" -> ListFiles.decode(body);
            case "FILES" -> FileList.decode(body);
            case "LOCATE" -> Locate.decode(body);
            case "LOCATIONS" -> Locations.decode(body);
            default -> throw new IllegalArgumentException("Unknown message type: " + tag);
        };
    }

    /**
     * {@code HEARTBEAT <nodeId> <host> <tcpPort> <role> <freeBytes>}
     */
    record Heartbeat(NodeInfo node, Role role, long freeBytes) implements Message {

        public Heartbeat {
            Objects.requireNonNull(node, "node");
            Objects.requireNonNull(role, "role");
            if (freeBytes < 0) {
                throw new IllegalArgumentException("freeBytes must not be negative");
            }
        }

        @Override
        public String encode() {
            return "HEARTBEAT " + node.encode() + " " + role.name() + " " + freeBytes;
        }

        private static Heartbeat decode(String body) {
            String[] f = fields("HEARTBEAT", body, 5, 5);
            NodeInfo node = new NodeInfo(UUID.fromString(f[0]), f[1], Integer.parseInt(f[2]));
            return new Heartbeat(node, Role.from(f[3]), Long.parseLong(f[4]));
        }
    }

    /**
     * {@code BYE <nodeId>} - multicast once when a node stops normally.
     */
    record Bye(UUID nodeId) implements Message {

        public Bye {
            Objects.requireNonNull(nodeId, "nodeId");
        }

        @Override
        public String encode() {
            return "BYE " + nodeId;
        }

        private static Bye decode(String body) {
            return new Bye(UUID.fromString(fields("BYE", body, 1, 1)[0]));
        }
    }

    /**
     * {@code ELECTION <senderId>} - Bully election message sent to nodes with a higher ID.
     */
    record Election(UUID senderId) implements Message {

        public Election {
            Objects.requireNonNull(senderId, "senderId");
        }

        @Override
        public String encode() {
            return "ELECTION " + senderId;
        }

        private static Election decode(String body) {
            return new Election(UUID.fromString(fields("ELECTION", body, 1, 1)[0]));
        }
    }

    /**
     * {@code COORDINATOR <leaderId>} - Bully victory announcement sent by the newly elected leader.
     */
    record Leader(UUID leaderId) implements Message {

        public Leader {
            Objects.requireNonNull(leaderId, "leaderId");
        }

        @Override
        public String encode() {
            return "COORDINATOR " + leaderId;
        }

        private static Leader decode(String body) {
            return new Leader(UUID.fromString(fields("COORDINATOR", body, 1, 1)[0]));
        }
    }

    /**
     * {@code ALLOC <name> <size>} - client asks the coordinator for a file ID and 2 nodes.
     */
    record Alloc(String name, long size) implements Message {

        public Alloc {
            if (name == null || !Protocol.isValidName(name)) {
                throw new IllegalArgumentException("Invalid name: " + name);
            }
            if (size < 0) {
                throw new IllegalArgumentException("size must not be negative");
            }
        }

        @Override
        public String encode() {
            return "ALLOC " + name + " " + size;
        }

        private static Alloc decode(String body) {
            String[] f = fields("ALLOC", body, 2, 2);
            return new Alloc(f[0], Long.parseLong(f[1]));
        }
    }

    /**
     * {@code NODES <fileId> <nodeId> <host>:<port> [<nodeId> <host>:<port>...]} - answer to ALLOC.
     */
    record Nodes(UUID fileId, List<Replica> replicas) implements Message {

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
        public String encode() {
            StringBuilder sb = new StringBuilder("NODES ").append(fileId);
            for (Replica replica : replicas) {
                sb.append(' ').append(replica.id()).append(' ').append(replica.address());
            }
            return sb.toString();
        }

        private static Nodes decode(String body) {
            String[] f = groupedFields("NODES", body, 1, 2, 1);
            UUID fileId = UUID.fromString(f[0]);
            List<Replica> replicas = new ArrayList<>((f.length - 1) / 2);
            for (int i = 1; i < f.length; i += 2) {
                UUID id = UUID.fromString(f[i]);
                String hostPort = f[i + 1];
                int colon = hostPort.lastIndexOf(':');
                if (colon <= 0 || colon == hostPort.length() - 1) {
                    throw new IllegalArgumentException("Invalid node address: " + hostPort);
                }
                replicas.add(new Replica(id, hostPort.substring(0, colon), Integer.parseInt(hostPort.substring(colon + 1))));
            }
            return new Nodes(fileId, replicas);
        }
    }

    /**
     * {@code PUT <fileId> <name> <size> <sha256> [<nextHost:port>]}, followed by {@code size} bytes.
     */
    record Put(UUID fileId, String name, long size, String checksum, String nextNode) implements Message {

        public Put {
            Objects.requireNonNull(fileId, "fileId");
            if (name == null || !Protocol.isValidName(name)) {
                throw new IllegalArgumentException("Invalid name: " + name);
            }
            if (size < 0) {
                throw new IllegalArgumentException("size must not be negative");
            }
            Objects.requireNonNull(checksum, "checksum");
        }

        @Override
        public String encode() {
            String base = "PUT " + fileId + " " + name + " " + size + " " + checksum;
            return nextNode == null ? base : base + " " + nextNode;
        }

        private static Put decode(String body) {
            String[] f = fields("PUT", body, 4, 5);
            return new Put(
                    UUID.fromString(f[0]),
                    f[1],
                    Long.parseLong(f[2]),
                    f[3],
                    f.length == 5 ? f[4] : null
            );
        }
    }

    /**
     * {@code REPLICATE <fileId> <name> <size> <sha256>}, followed by {@code size} bytes.
     */
    record Replicate(UUID fileId, String name, long size, String checksum) implements Message {

        public Replicate {
            Objects.requireNonNull(fileId, "fileId");
            if (name == null || !Protocol.isValidName(name)) {
                throw new IllegalArgumentException("Invalid name: " + name);
            }
            if (size < 0) {
                throw new IllegalArgumentException("size must not be negative");
            }
            Objects.requireNonNull(checksum, "checksum");
        }

        public static Replicate of(Put put) {
            return new Replicate(put.fileId(), put.name(), put.size(), put.checksum());
        }

        @Override
        public String encode() {
            return "REPLICATE " + fileId + " " + name + " " + size + " " + checksum;
        }

        private static Replicate decode(String body) {
            String[] f = fields("REPLICATE", body, 4, 4);
            return new Replicate(UUID.fromString(f[0]), f[1], Long.parseLong(f[2]), f[3]);
        }
    }

    /**
     * {@code GET <fileId>}
     */
    record Get(UUID fileId) implements Message {

        public Get {
            Objects.requireNonNull(fileId, "fileId");
        }

        @Override
        public String encode() {
            return "GET " + fileId;
        }

        private static Get decode(String body) {
            return new Get(UUID.fromString(fields("GET", body, 1, 1)[0]));
        }
    }

    /**
     * {@code STORED} - the file was written and its checksum matched.
     */
    record Stored() implements Message {

        @Override
        public String encode() {
            return "STORED";
        }
    }

    /**
     * {@code FILE <size> <sha256>}, followed by {@code size} bytes.
     */
    record File(long size, String checksum) implements Message {

        public File {
            if (size < 0) {
                throw new IllegalArgumentException("size must not be negative");
            }
            Objects.requireNonNull(checksum, "checksum");
        }

        @Override
        public String encode() {
            return "FILE " + size + " " + checksum;
        }

        private static File decode(String body) {
            String[] f = fields("FILE", body, 2, 2);
            return new File(Long.parseLong(f[0]), f[1]);
        }
    }

    /**
     * {@code NOT_FOUND} - the node or coordinator does not know the requested file.
     */
    record NotFound() implements Message {

        @Override
        public String encode() {
            return "NOT_FOUND";
        }
    }

    /**
     * {@code ERROR <reason>} - the reason is the rest of the line, so it may contain spaces.
     */
    record Error(String reason) implements Message {

        public Error {
            Objects.requireNonNull(reason, "reason");
        }

        @Override
        public String encode() {
            return reason.isEmpty() ? "ERROR" : "ERROR " + reason.replace('\n', ' ');
        }
    }

    /**
     * {@code COMMIT <fileId> <sha256> <nodeId> [<nodeId>...]} - primary confirms all replicas stored.
     */
    record Commit(UUID fileId, String checksum, List<UUID> replicas) implements Message {

        public Commit {
            Objects.requireNonNull(fileId, "fileId");
            Objects.requireNonNull(checksum, "checksum");
            replicas = List.copyOf(replicas);
            if (replicas.isEmpty()) {
                throw new IllegalArgumentException("COMMIT needs at least one replica");
            }
        }

        @Override
        public String encode() {
            StringBuilder sb = new StringBuilder("COMMIT ").append(fileId).append(' ').append(checksum);
            for (UUID replica : replicas) {
                sb.append(' ').append(replica);
            }
            return sb.toString();
        }

        private static Commit decode(String body) {
            String[] f = groupedFields("COMMIT", body, 2, 1, 1);
            List<UUID> replicas = new ArrayList<>(f.length - 2);
            for (int i = 2; i < f.length; i++) {
                replicas.add(UUID.fromString(f[i]));
            }
            return new Commit(UUID.fromString(f[0]), f[1], replicas);
        }
    }

    /**
     * {@code OK} - the request was carried out.
     */
    record Ok() implements Message {

        @Override
        public String encode() {
            return "OK";
        }
    }

    /**
     * {@code DISCOVER} - client asks the coordinator for the cluster membership.
     */
    record Discover() implements Message {

        @Override
        public String encode() {
            return "DISCOVER";
        }
    }

    /**
     * {@code MEMBERS [<nodeId> <host> <tcpPort> <role> <health> <freeBytes> <silenceMs>]...}
     */
    record Members(List<Member> members) implements Message {

        public record Member(NodeInfo node, Role role, String health, long freeBytes, long silenceMs) {

            public Member {
                Objects.requireNonNull(node, "node");
                Objects.requireNonNull(role, "role");
                if (!HEALTH.contains(health)) {
                    throw new IllegalArgumentException("Unknown health: " + health);
                }
                if (freeBytes < 0 || silenceMs < 0) {
                    throw new IllegalArgumentException("freeBytes and silenceMs must not be negative");
                }
            }
        }

        public Members {
            members = List.copyOf(members);
        }

        @Override
        public String encode() {
            StringBuilder sb = new StringBuilder("MEMBERS");
            for (Member m : members) {
                sb.append(' ').append(m.node().encode())
                        .append(' ').append(m.role().name())
                        .append(' ').append(m.health())
                        .append(' ').append(m.freeBytes())
                        .append(' ').append(m.silenceMs());
            }
            return sb.toString();
        }

        private static Members decode(String body) {
            String[] f = groupedFields("MEMBERS", body, 0, 7, 0);
            List<Member> members = new ArrayList<>(f.length / 7);
            for (int i = 0; i < f.length; i += 7) {
                NodeInfo node = new NodeInfo(UUID.fromString(f[i]), f[i + 1], Integer.parseInt(f[i + 2]));
                members.add(new Member(node, Role.from(f[i + 3]), f[i + 4],
                        Long.parseLong(f[i + 5]), Long.parseLong(f[i + 6])));
            }
            return new Members(members);
        }
    }

    /**
     * {@code DEL <name|id>} - client asks the coordinator to delete a file.
     */
    record Del(String nameOrId) implements Message {

        public Del {
            Objects.requireNonNull(nameOrId, "nameOrId");
            if (nameOrId.isEmpty() || nameOrId.chars().anyMatch(Character::isWhitespace)) {
                throw new IllegalArgumentException("DEL needs a single name or ID, got: " + nameOrId);
            }
        }

        @Override
        public String encode() {
            return "DEL " + nameOrId;
        }

        private static Del decode(String body) {
            return new Del(fields("DEL", body, 1, 1)[0]);
        }
    }

    /**
     * {@code DROP <fileId>} - coordinator tells a storage node to delete its local copy.
     */
    record Drop(UUID fileId) implements Message {

        public Drop {
            Objects.requireNonNull(fileId, "fileId");
        }

        @Override
        public String encode() {
            return "DROP " + fileId;
        }

        private static Drop decode(String body) {
            return new Drop(UUID.fromString(fields("DROP", body, 1, 1)[0]));
        }
    }

    /**
     * {@code LIST [<limit>] [<offset>]} - client asks the coordinator for a page of files.
     */
    record ListFiles(int limit, int offset) implements Message {

        public static final int DEFAULT_LIMIT = 100;
        public static final int MAX_LIMIT = 1000;

        public ListFiles {
            if (limit < 1 || limit > MAX_LIMIT) {
                throw new IllegalArgumentException("limit must be between 1 and " + MAX_LIMIT + ", got " + limit);
            }
            if (offset < 0) {
                throw new IllegalArgumentException("offset must not be negative, got " + offset);
            }
        }

        @Override
        public String encode() {
            return "LIST " + limit + " " + offset;
        }

        private static ListFiles decode(String body) {
            String[] f = fields("LIST", body, 0, 2);
            int limit = f.length >= 1 ? Integer.parseInt(f[0]) : DEFAULT_LIMIT;
            int offset = f.length == 2 ? Integer.parseInt(f[1]) : 0;
            return new ListFiles(limit, offset);
        }
    }

    /**
     * {@code FILES <total> [<fileId> <name> <size> <createdAtMillis>]...} - answer to LIST.
     */
    record FileList(long total, List<Entry> files) implements Message {

        public record Entry(UUID id, String name, long size, Instant createdAt) {

            public Entry {
                Objects.requireNonNull(id, "id");
                if (name == null || !Protocol.isValidName(name)) {
                    throw new IllegalArgumentException("Invalid name: " + name);
                }
                if (size < 0) {
                    throw new IllegalArgumentException("size must not be negative");
                }
                Objects.requireNonNull(createdAt, "createdAt");
            }
        }

        public FileList {
            files = List.copyOf(files);
            if (total < files.size()) {
                throw new IllegalArgumentException("total " + total + " is less than the " + files.size() + " files sent");
            }
        }

        @Override
        public String encode() {
            StringBuilder sb = new StringBuilder("FILES ").append(total);
            for (Entry file : files) {
                sb.append(' ').append(file.id())
                        .append(' ').append(file.name())
                        .append(' ').append(file.size())
                        .append(' ').append(file.createdAt().toEpochMilli());
            }
            return sb.toString();
        }

        private static FileList decode(String body) {
            String[] f = groupedFields("FILES", body, 1, 4, 0);
            long total = Long.parseLong(f[0]);
            List<Entry> files = new ArrayList<>((f.length - 1) / 4);
            for (int i = 1; i < f.length; i += 4) {
                files.add(new Entry(UUID.fromString(f[i]), f[i + 1], Long.parseLong(f[i + 2]),
                        Instant.ofEpochMilli(Long.parseLong(f[i + 3]))));
            }
            return new FileList(total, files);
        }
    }

    /**
     * {@code LOCATE <name|id>} - client asks the coordinator for a file's metadata and replicas.
     */
    record Locate(String nameOrId) implements Message {

        public Locate {
            Objects.requireNonNull(nameOrId, "nameOrId");
            if (nameOrId.isEmpty() || nameOrId.chars().anyMatch(Character::isWhitespace)) {
                throw new IllegalArgumentException("LOCATE needs a single name or ID, got: " + nameOrId);
            }
        }

        @Override
        public String encode() {
            return "LOCATE " + nameOrId;
        }

        private static Locate decode(String body) {
            return new Locate(fields("LOCATE", body, 1, 1)[0]);
        }
    }

    /**
     * {@code LOCATIONS <fileId> <name> <size> <checksum> [<nodeId> <host> <tcpPort> <health>]...}
     */
    record Locations(UUID id, String name, long size, String checksum, List<Replica> replicas) implements Message {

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
        public String encode() {
            StringBuilder sb = new StringBuilder("LOCATIONS ")
                    .append(id).append(' ').append(name).append(' ').append(size).append(' ').append(checksum);
            for (Replica r : replicas) {
                sb.append(' ').append(r.node().encode()).append(' ').append(r.health());
            }
            return sb.toString();
        }

        private static Locations decode(String body) {
            String[] f = groupedFields("LOCATIONS", body, 4, 4, 0);
            List<Replica> replicas = new ArrayList<>((f.length - 4) / 4);
            for (int i = 4; i < f.length; i += 4) {
                NodeInfo node = new NodeInfo(UUID.fromString(f[i]), f[i + 1], Integer.parseInt(f[i + 2]));
                replicas.add(new Replica(node, f[i + 3]));
            }
            return new Locations(UUID.fromString(f[0]), f[1], Long.parseLong(f[2]), f[3], replicas);
        }
    }

    private static String[] fields(String tag, String body, int min, int max) {
        String[] parts = body.isEmpty() ? new String[0] : body.split(" ");
        if (parts.length < min || parts.length > max) {
            throw new IllegalArgumentException(
                    tag + " needs " + min + ".." + max + " fields, got " + parts.length);
        }
        return parts;
    }

    private static String[] groupedFields(String tag, String body, int headerCount, int groupSize, int minGroups) {
        String[] parts = body.isEmpty() ? new String[0] : body.split(" ");
        int minFields = headerCount + minGroups * groupSize;
        if (parts.length < minFields || (parts.length - headerCount) % groupSize != 0) {
            throw new IllegalArgumentException(
                    tag + " needs " + headerCount + " header fields plus groups of " + groupSize + ": " + body);
        }
        return parts;
    }

    private static void expectEmpty(String tag, String body) {
        if (!body.isEmpty()) {
            throw new IllegalArgumentException(tag + " takes no fields, got: " + body);
        }
    }
}
