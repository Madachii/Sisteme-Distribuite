package ro.ubm.distfs.common.message;

import java.util.Objects;
import java.util.UUID;

/**
 * {@code COORDINATOR <leaderId>} - Bully victory announcement sent by the newly elected
 * coordinator to all other nodes. Receivers reply {@code OK}.
 */
public record Leader(UUID leaderId) implements Message {

    public Leader {
        Objects.requireNonNull(leaderId, "leaderId");
    }

    @Override
    public MessageType type() {
        return MessageType.COORDINATOR;
    }

    @Override
    public String encode() {
        return Message.line(type(), leaderId.toString());
    }

    static Leader decode(String body) {
        FieldReader reader = new FieldReader(MessageType.COORDINATOR, body, 1, 1);
        return new Leader(reader.nextUUID());
    }
}
