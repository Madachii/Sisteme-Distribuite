package ro.ubm.distfs.coordinator;

import com.github.f4b6a3.uuid.UuidCreator;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;

/**
 * In-memory file metadata owned by the coordinator (docs/cerinte.md, section 2).
 *
 * <p>A file starts PENDING ({@code checksum == null}) at ALLOC and becomes COMMITTED at COMMIT.
 * Only COMMITTED files are visible to {@link #find}, {@link #list} and {@link #remove}; PENDING
 * files still reserve their name so concurrent uploads cannot race for it. Files are stored in a
 * {@link TreeMap} keyed by UUID v7, so iteration is already in upload order.</p>
 */
public final class MetadataStore {

    /**
     * Metadata for one file; {@code checksum == null} while PENDING, non-null once COMMITTED.
     */
    public record FileMeta(
            UUID id,
            String name,
            long size,
            String checksum,
            List<UUID> replicas,
            Instant createdAt
    ) {
        public FileMeta {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(createdAt, "createdAt");
            replicas = List.copyOf(replicas);
        }

        public FileMeta committed(String checksum, List<UUID> replicas) {
            return new FileMeta(id, name, size, Objects.requireNonNull(checksum, "checksum"), replicas, createdAt);
        }

        public boolean isCommitted() {
            return checksum != null;
        }
    }

    /**
     * One page of COMMITTED files together with the total number of COMMITTED files.
     */
    public record Page(long total, List<FileMeta> files) {
    }

    private final NavigableMap<UUID, FileMeta> byId = new TreeMap<>();
    private final Map<String, UUID> byName = new HashMap<>();

    /**
     * Reserves {@code name} for a new PENDING file with a fresh time-ordered ID.
     *
     * @throws IllegalStateException if a file with this name already exists (PENDING or COMMITTED)
     */
    public synchronized FileMeta allocate(String name, long size, List<UUID> replicas) {
        if (byName.containsKey(name)) {
            throw new IllegalStateException("A file named " + name + " already exists");
        }

        FileMeta file = new FileMeta(UuidCreator.getTimeOrderedEpoch(), name, size, null, replicas, Instant.now());
        byId.put(file.id(), file);
        byName.put(name, file.id());
        return file;
    }

    /**
     * Marks a PENDING file as COMMITTED. Repeated COMMIT on an already committed file is idempotent.
     */
    public synchronized Optional<FileMeta> commit(UUID id, String checksum, List<UUID> replicas) {
        FileMeta file = byId.get(id);
        if (file == null) {
            return Optional.empty();
        }
        if (file.isCommitted()) {
            return Optional.of(file);
        }

        FileMeta committed = file.committed(checksum, replicas);
        byId.put(id, committed);
        return Optional.of(committed);
    }

    /**
     * Looks up a COMMITTED file by name or UUID.
     */
    public synchronized Optional<FileMeta> find(String nameOrId) {
        UUID id = byName.get(nameOrId);
        if (id == null) {
            try {
                id = UUID.fromString(nameOrId);
            } catch (IllegalArgumentException e) {
                return Optional.empty();
            }
        }
        FileMeta file = byId.get(id);
        return file != null && file.isCommitted() ? Optional.of(file) : Optional.empty();
    }

    /**
     * One page of COMMITTED files in upload order plus the total COMMITTED count, in a single pass.
     */
    public synchronized Page list(int limit, int offset) {
        if (limit < 0 || offset < 0) {
            throw new IllegalArgumentException("limit and offset must not be negative");
        }

        List<FileMeta> page = new ArrayList<>(Math.min(limit, byId.size()));
        long total = 0;
        for (FileMeta file : byId.values()) {
            if (!file.isCommitted()) {
                continue;
            }
            if (total >= offset && page.size() < limit) {
                page.add(file);
            }
            total++;
        }
        return new Page(total, page);
    }

    /**
     * Removes a COMMITTED file, freeing its name, and returns it so the caller can drop its copies.
     */
    public synchronized Optional<FileMeta> remove(String nameOrId) {
        Optional<FileMeta> found = find(nameOrId);
        found.ifPresent(file -> {
            byId.remove(file.id());
            byName.remove(file.name());
        });
        return found;
    }

    /**
     * Removes every PENDING file allocated before {@code cutoff}.
     */
    public synchronized List<FileMeta> removePendingBefore(Instant cutoff) {
        List<FileMeta> expired = new ArrayList<>();
        Iterator<FileMeta> files = byId.values().iterator();
        while (files.hasNext()) {
            FileMeta file = files.next();
            if (!file.isCommitted() && file.createdAt().isBefore(cutoff)) {
                files.remove();
                byName.remove(file.name());
                expired.add(file);
            }
        }
        return expired;
    }
}
