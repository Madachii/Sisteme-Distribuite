package ro.ubm.distfs.common.message;

/**
 * Message names on the wire (docs/cerinte.md).
 */
public enum MessageType {
    HEARTBEAT,
    BYE,
    ELECTION,
    COORDINATOR,
    ALLOC,
    NODES,
    PUT,
    REPLICATE,
    GET,
    STORED,
    FILE,
    NOT_FOUND,
    ERROR,
    COMMIT,
    OK,
    DISCOVER,
    MEMBERS,
    DEL,
    DROP,
    LIST,
    FILES,
    LOCATE,
    LOCATIONS;

    public static MessageType from(String token) {
        for (MessageType type : values()) {
            if (type.name().equals(token)) {
                return type;
            }
        }
        throw new IllegalArgumentException("Unknown message type: " + token);
    }
}
