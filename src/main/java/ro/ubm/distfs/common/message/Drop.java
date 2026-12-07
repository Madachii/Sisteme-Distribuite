package ro.ubm.distfs.common.message;

import java.util.Objects;
import java.util.UUID;

/**
 * {@code DROP <fileId>} - the coordinator tells a storage node to delete its copy of a file that
 * is no longer in the metadata (deleted with DEL, or PENDING for too long). The node answers
 * {@code OK}, or {@code NOT_FOUND} if it had no copy.
 *
 * <p>Separate from DEL because the coordinator is a storage node too: DEL addressed to it always
 * means the client operation, DROP always means "delete your local bytes".</p>
 */
public record Drop(UUID fileId) implements Message {

    public Drop {
        Objects.requireNonNull(fileId, "fileId");
    }

    @Override
    public MessageType type() {
        return MessageType.DROP;
    }

    @Override
    public String encode() {
        return Message.line(type(), fileId.toString());
    }

    static Drop decode(String body) {
        FieldReader reader = new FieldReader(MessageType.DROP, body, 1, 1);
        return new Drop(reader.nextUUID());
    }
}
