package ro.ubm.distfs.common.message;

import java.util.Objects;
import java.util.UUID;

/**
 * {@code ELECTION <senderId>} - Bully election message sent to nodes with a higher ID.
 * A live receiver answers {@code OK} and starts its own election.
 */
public record Election(UUID senderId) implements Message {

    public Election {
        Objects.requireNonNull(senderId, "senderId");
    }

    @Override
    public MessageType type() {
        return MessageType.ELECTION;
    }

    @Override
    public String encode() {
        return Message.line(type(), senderId.toString());
    }

    static Election decode(String body) {
        FieldReader reader = new FieldReader(MessageType.ELECTION, body, 1, 1);
        return new Election(reader.nextUUID());
    }
}
