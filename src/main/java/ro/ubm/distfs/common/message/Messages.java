package ro.ubm.distfs.common.message;

/**
 * Turns a wire line into the message it names.
 */
public final class Messages {

    private Messages() {
    }

    /**
     * @throws IllegalArgumentException if the line is not a well-formed message
     */
    public static Message decode(String line) {
        String trimmed = line.strip();
        int space = trimmed.indexOf(' ');
        String tag = space < 0 ? trimmed : trimmed.substring(0, space);
        String body = space < 0 ? "" : trimmed.substring(space + 1);

        return switch (MessageType.from(tag)) {
            case HEARTBEAT -> Heartbeat.decode(body);
            case BYE -> Bye.decode(body);
            case ELECTION -> Election.decode(body);
            case COORDINATOR -> Leader.decode(body);
            case ALLOC -> Alloc.decode(body);
            case NODES -> Nodes.decode(body);
            case PUT -> Put.decode(body);
            case REPLICATE -> Replicate.decode(body);
            case GET -> Get.decode(body);
            case STORED -> Stored.decode(body);
            case FILE -> File.decode(body);
            case NOT_FOUND -> NotFound.decode(body);
            case ERROR -> Error.decode(body);
            case COMMIT -> Commit.decode(body);
            case OK -> Ok.decode(body);
            case DISCOVER -> Discover.decode(body);
            case MEMBERS -> Members.decode(body);
            case DEL -> Del.decode(body);
            case DROP -> Drop.decode(body);
            case LIST -> ListFiles.decode(body);
            case FILES -> FileList.decode(body);
            case LOCATE -> Locate.decode(body);
            case LOCATIONS -> Locations.decode(body);
        };
    }
}
