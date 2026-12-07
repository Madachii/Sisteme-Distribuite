package ro.ubm.distfs.common.message;

/**
 * {@code OK} - the request was carried out.
 */
public record Ok() implements Message {

    @Override
    public MessageType type() {
        return MessageType.OK;
    }

    @Override
    public String encode() {
        return Message.line(type());
    }

    static Ok decode(String body) {
        FieldReader.expectEmpty(MessageType.OK, body);
        return new Ok();
    }
}
