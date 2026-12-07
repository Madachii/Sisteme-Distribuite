package ro.ubm.distfs.common.message;

import java.util.Objects;
import java.util.UUID;

/**
 * Announcement a node multicasts once when it stops normally: {@code BYE <nodeId>}.
 * The others mark it CAZUT right away instead of waiting for its heartbeats to time out.
 */
public record Bye(UUID nodeId) implements Message {

    public Bye {
        Objects.requireNonNull(nodeId, "nodeId");
    }

    @Override
    public MessageType type() {
        return MessageType.BYE;
    }

    @Override
    public String encode() {
        return Message.line(type(), nodeId.toString());
    }

    /**
     * @throws IllegalArgumentException if the body is not a well-formed bye
     */
    static Bye decode(String body) {
        FieldReader reader = new FieldReader(MessageType.BYE, body, 1, 1);
        return new Bye(reader.nextUUID());
    }
}
