package ro.ubm.distfs.common.message;

import ro.ubm.distfs.common.NodeInfo;
import ro.ubm.distfs.common.Role;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * The answer to DISCOVER: every node the coordinator knows, as groups of {@value #FIELDS} fields
 * {@code MEMBERS [<nodeId> <host> <tcpPort> <role> <health> <freeBytes> <silenceMs>]...}.
 *
 * <p>It is not called NODES, the name of the ALLOC answer, because that one carries a file ID
 * and two nodes, a different shape.</p>
 */
public record Members(List<Member> members) implements Message {

    static final int FIELDS = 7;

    private static final Set<String> HEALTH = Set.of("ACTIV", "SUSPECT", "CAZUT");

    /**
     * One node as the coordinator sees it.
     *
     * @param health    ACTIV, SUSPECT or CAZUT
     * @param silenceMs time since its last heartbeat reached the coordinator
     */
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
    public MessageType type() {
        return MessageType.MEMBERS;
    }

    @Override
    public String encode() {
        if (members.isEmpty()) {
            return Message.line(type());
        }

        List<String> fields = new ArrayList<>(members.size() * FIELDS);
        for (Member member : members) {
            fields.add(member.node().encode());
            fields.add(member.role().name());
            fields.add(member.health());
            fields.add(Long.toString(member.freeBytes()));
            fields.add(Long.toString(member.silenceMs()));
        }
        return Message.line(type(), fields.toArray(String[]::new));
    }

    static Members decode(String body) {
        if (!body.isEmpty() && body.split(" ").length % FIELDS != 0) {
            throw new IllegalArgumentException("MEMBERS needs groups of " + FIELDS + " fields: " + body);
        }
        FieldReader reader = new FieldReader(MessageType.MEMBERS, body, 0, Integer.MAX_VALUE);

        List<Member> members = new ArrayList<>();
        while (reader.hasNext()) {
            NodeInfo node = new NodeInfo(reader.nextUUID(), reader.nextString(), reader.nextInt());
            members.add(new Member(node, Role.from(reader.nextString()), reader.nextString(),
                    reader.nextLong(), reader.nextLong()));
        }
        return new Members(members);
    }
}
