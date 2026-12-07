package ro.ubm.distfs.common.message;

/**
 * {@code DISCOVER} - the client asks the coordinator for the nodes of the cluster.
 */
public record Discover() implements Message {

    @Override
    public MessageType type() {
        return MessageType.DISCOVER;
    }

    @Override
    public String encode() {
        return Message.line(type());
    }

    static Discover decode(String body) {
        FieldReader.expectEmpty(MessageType.DISCOVER, body);
        return new Discover();
    }
}
