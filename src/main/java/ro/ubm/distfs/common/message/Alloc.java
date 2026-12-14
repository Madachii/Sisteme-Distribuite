package ro.ubm.distfs.common.message;

import ro.ubm.distfs.common.Protocol;

/**
 * {@code ALLOC <name> <size>} - the client asks the coordinator for a file ID and 2 storage nodes
 * to upload a new file to.
 */
public record Alloc(String name, long size) implements Message {

    public Alloc {
        if (name == null || !Protocol.isValidName(name)) {
            throw new IllegalArgumentException("Invalid name: " + name);
        }
        if (size < 0) {
            throw new IllegalArgumentException("size must not be negative");
        }
    }

    @Override
    public MessageType type() {
        return MessageType.ALLOC;
    }

    @Override
    public String encode() {
        return Message.line(type(), name, Long.toString(size));
    }

    static Alloc decode(String body) {
        FieldReader reader = new FieldReader(MessageType.ALLOC, body, 2, 2);
        return new Alloc(reader.nextString(), reader.nextLong());
    }
}
