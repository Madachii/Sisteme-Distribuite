package ro.ubm.distfs.common.message;

import java.util.Objects;

/**
 * {@code LOCATE <name|id>} - the client asks the coordinator for a file's metadata and the nodes
 * holding its replicas.
 */
public record Locate(String nameOrId) implements Message {

    public Locate {
        Objects.requireNonNull(nameOrId, "nameOrId");
        if (nameOrId.isEmpty() || nameOrId.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException("LOCATE needs a single name or ID, got: " + nameOrId);
        }
    }

    @Override
    public MessageType type() {
        return MessageType.LOCATE;
    }

    @Override
    public String encode() {
        return Message.line(type(), nameOrId);
    }

    static Locate decode(String body) {
        FieldReader reader = new FieldReader(MessageType.LOCATE, body, 1, 1);
        return new Locate(reader.nextString());
    }
}
