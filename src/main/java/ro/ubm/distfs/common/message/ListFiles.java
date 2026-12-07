package ro.ubm.distfs.common.message;

/**
 * {@code LIST [<limit>] [<offset>]} - the client asks the coordinator for one page of the files
 * that can be downloaded. Called ListFiles because {@code List} would hide java.util.List.
 *
 * @param limit  how many files at most, 1..{@value #MAX_LIMIT}
 * @param offset how many files to skip, in upload order
 */
public record ListFiles(int limit, int offset) implements Message {

    public static final int DEFAULT_LIMIT = 100;

    // Keeps the FILES answer, which is a single line, within a reasonable size.
    public static final int MAX_LIMIT = 1000;

    public ListFiles {
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new IllegalArgumentException("limit must be between 1 and " + MAX_LIMIT + ", got " + limit);
        }
        if (offset < 0) {
            throw new IllegalArgumentException("offset must not be negative, got " + offset);
        }
    }

    @Override
    public MessageType type() {
        return MessageType.LIST;
    }

    @Override
    public String encode() {
        return Message.line(type(), Integer.toString(limit), Integer.toString(offset));
    }

    static ListFiles decode(String body) {
        FieldReader reader = new FieldReader(MessageType.LIST, body, 0, 2);

        int limit = reader.hasNext() ? reader.nextInt() : DEFAULT_LIMIT;
        int offset = reader.hasNext() ? reader.nextInt() : 0;
        return new ListFiles(limit, offset);
    }
}
