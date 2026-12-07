package ro.ubm.distfs.coordinator;

import ro.ubm.distfs.common.Protocol;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * What the coordinator knows about one file (docs/cerinte.md, section 2).
 *
 * @param checksum SHA-256 in hex; null while the file is PENDING, the storing node reports it at COMMIT
 * @param replicas the nodes that hold (or, while PENDING, will hold) a copy
 */
public record FileMeta(
        UUID id,
        String name,
        long size,
        String checksum,
        List<UUID> replicas,
        Status status,
        Instant createdAt
) {

    public enum Status { PENDING, COMMITTED }

    public FileMeta {
        Objects.requireNonNull(id, "id");
        if (name == null || !Protocol.isValidName(name)) {
            throw new IllegalArgumentException("Invalid name: " + name);
        }
        if (size < 0) {
            throw new IllegalArgumentException("size must not be negative");
        }
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(createdAt, "createdAt");
        if (status == Status.COMMITTED) {
            Objects.requireNonNull(checksum, "checksum");
        }
        replicas = List.copyOf(replicas);
    }

    /**
     * The same file once both copies are written.
     */
    public FileMeta committed(String checksum, List<UUID> replicas) {
        return new FileMeta(id, name, size, checksum, replicas, Status.COMMITTED, createdAt);
    }

    public boolean isCommitted() {
        return status == Status.COMMITTED;
    }
}
