package ro.ubm.distfs.coordinator;

import ro.ubm.distfs.common.Connection;
import ro.ubm.distfs.common.message.Commit;
import ro.ubm.distfs.common.message.Discover;
import ro.ubm.distfs.common.message.Error;
import ro.ubm.distfs.common.message.Members;
import ro.ubm.distfs.common.message.Message;
import ro.ubm.distfs.common.message.Ok;
import ro.ubm.distfs.node.Membership;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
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
        // ALLOC, LOCATE, LIST and DEL are added here as they are implemented.
        switch (request) {
            case Commit commit -> handleCommit(commit, connection);
            case Discover ignored -> handleDiscover(connection);
            default -> {
                return false;
            }
        }
        return true;
    }

    // COMMIT <fileId> <sha256> <nodeId>...
    private void handleCommit(Commit commit, Connection connection) throws IOException {
        FileMeta file = metadata.commit(commit.fileId(), commit.checksum(), commit.replicas()).orElse(null);
        if (file == null) {
            // Never allocated, deleted meanwhile, or PENDING for too long and collected.
            connection.send(new Error("Unknown file " + commit.fileId()));
            return;
        }

        System.out.printf("[commit] %s (%s, %d bytes) on %s%n", file.id(), file.name(), file.size(), file.replicas());
        connection.send(new Ok());
    }

    // DISCOVER -> MEMBERS, straight from the membership table
    private void handleDiscover(Connection connection) throws IOException {
        Instant now = Instant.now();
        List<Members.Member> members = membership.members().stream()
                .map(member -> new Members.Member(
                        member.heartbeat().node(),
                        member.heartbeat().role(),
                        member.health().name(),
                        member.heartbeat().freeBytes(),
                        Math.max(0, Duration.between(member.lastSeen(), now).toMillis())))
                .toList();

        connection.send(new Members(members));
    }
}
