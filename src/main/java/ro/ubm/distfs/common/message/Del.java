package ro.ubm.distfs.common.message;

import java.util.Objects;

/**
 * {@code DEL <name|id>} - the client asks the coordinator to delete a file.
 */
public record Del(String nameOrId) implements Message {

    public Del {
        Objects.requireNonNull(nameOrId, "nameOrId");
        if (nameOrId.isEmpty() || nameOrId.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException("DEL needs a single name or ID, got: " + nameOrId);
        }
    }

    @Override
    public MessageType type() {
        return MessageType.DEL;
    }

    @Override
    public String encode() {
        return Message.line(type(), nameOrId);
    }

    static Del decode(String body) {
        FieldReader reader = new FieldReader(MessageType.DEL, body, 1, 1);
        return new Del(reader.nextString());
    }
}
