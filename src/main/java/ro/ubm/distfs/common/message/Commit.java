package ro.ubm.distfs.common.message;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * {@code COMMIT <fileId> <sha256> <nodeId> [<nodeId>...]} - the primary node tells the coordinator
 * that every copy of the file is written. The checksum travels here because the coordinator
 * never sees the bytes, yet LOCATE has to show it.
 */
public record Commit(UUID fileId, String checksum, List<UUID> replicas) implements Message {

    public Commit {
        Objects.requireNonNull(fileId, "fileId");
        Objects.requireNonNull(checksum, "checksum");
        replicas = List.copyOf(replicas);
        if (replicas.isEmpty()) {
            throw new IllegalArgumentException("COMMIT needs at least one replica");
        }
    }

    @Override
    public MessageType type() {
        return MessageType.COMMIT;
    }

    @Override
    public String encode() {
        List<String> fields = new ArrayList<>();
        fields.add(fileId.toString());
        fields.add(checksum);
        replicas.forEach(replica -> fields.add(replica.toString()));
        return Message.line(type(), fields.toArray(String[]::new));
    }

    static Commit decode(String body) {
        FieldReader reader = new FieldReader(MessageType.COMMIT, body, 3, Integer.MAX_VALUE);

        UUID fileId = reader.nextUUID();
        String checksum = reader.nextString();
        List<UUID> replicas = new ArrayList<>();
        while (reader.hasNext()) {
            replicas.add(reader.nextUUID());
        }
        return new Commit(fileId, checksum, replicas);
    }
}
