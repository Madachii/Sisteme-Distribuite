package ro.ubm.distfs.coordinator;

import ro.ubm.distfs.common.Connection;
import ro.ubm.distfs.common.message.Message;
import ro.ubm.distfs.node.Membership;

import java.io.IOException;
import java.util.Objects;

/**
 * The coordinator part of a node started with {@code --role COORDINATOR}: it owns the file
 * metadata and answers the messages addressed to the coordinator. The node keeps serving its own
 * storage messages; it hands a request here first.
 */
public final class Coordinator {

    private final Membership membership;
    private final MetadataStore metadata = new MetadataStore();

    public Coordinator(Membership membership) {
        this.membership = Objects.requireNonNull(membership, "membership");
    }

    public MetadataStore metadata() {
        return metadata;
    }

    public Membership membership() {
        return membership;
    }

    /**
     * Serves a coordinator request.
     *
     * @return false if the message is not one the coordinator handles; nothing was sent then
     */
    public boolean handle(Message request, Connection connection) throws IOException {
        // ALLOC, COMMIT, LOCATE, LIST, DEL and DISCOVER are added here as they are implemented.
        return false;
    }
}
