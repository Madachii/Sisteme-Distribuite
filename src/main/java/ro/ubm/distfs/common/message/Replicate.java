package ro.ubm.distfs.common.message;

import ro.ubm.distfs.common.Protocol;

import java.util.Objects;
import java.util.UUID;

/**
 * {@code REPLICATE <fileId> <name> <size> <sha256>}, followed by {@code size} bytes - the primary
 * node forwards the file it received with PUT to the node that keeps the second copy. Same fields
 * as PUT, without the next node: the second copy is the last one.
 */
public record Replicate(UUID fileId, String name, long size, String checksum) implements Message {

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

    /**
     * The REPLICATE that forwards the file of {@code put}.
     */
    public static Replicate of(Put put) {
        return new Replicate(put.fileId(), put.name(), put.size(), put.checksum());
    }

    @Override
    public MessageType type() {
        return MessageType.REPLICATE;
    }

    @Override
    public String encode() {
        return Message.line(type(), fileId.toString(), name, Long.toString(size), checksum);
    }

    static Replicate decode(String body) {
        FieldReader reader = new FieldReader(MessageType.REPLICATE, body, 4, 4);

        return new Replicate(reader.nextUUID(), reader.nextString(), reader.nextLong(), reader.nextString());
    }
}
