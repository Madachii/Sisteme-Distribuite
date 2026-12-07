package ro.ubm.distfs.coordinator;

import com.github.f4b6a3.uuid.UuidCreator;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;

/**
 * The file metadata of the cluster, kept in the coordinator's memory (docs/cerinte.md, section 2).
 * Lost when the coordinator stops; that is out of scope.
 *
 * <p>A file is PENDING from ALLOC until COMMIT. Only COMMITTED files are visible to
 * {@link #find}, {@link #list} and {@link #remove}; a PENDING one still holds its name, so two
 * uploads cannot race for it.</p>
 *
 * <p>Files are kept by ID in a sorted map: IDs are UUID v7, so iteration is in upload order and
 * a page of {@link #list} does not need a sort. All methods are synchronized; every operation
 * is a few map lookups, so one lock is enough.</p>
 */
public final class MetadataStore {

    private final NavigableMap<UUID, FileMeta> byId = new TreeMap<>();
    private final Map<String, UUID> byName = new HashMap<>();

    /**
     * Reserves {@code name} for a new PENDING file with a fresh time-ordered ID.
     *
     * @throws IllegalStateException if a file with this name exists, PENDING or COMMITTED
     */
    public synchronized FileMeta allocate(String name, long size, List<UUID> replicas) {
        if (byName.containsKey(name)) {
            throw new IllegalStateException("A file named " + name + " already exists");
        }

        FileMeta file = new FileMeta(UuidCreator.getTimeOrderedEpoch(), name, size, null, replicas,
                FileMeta.Status.PENDING, Instant.now());
        byId.put(file.id(), file);
        byName.put(name, file.id());
        return file;
    }

    /**
     * Marks a PENDING file as COMMITTED. Committing an already committed file again returns it
     * unchanged, so a repeated COMMIT is harmless.
     *
     * @return the committed file, or empty if there is no such file (never allocated, deleted
     * or expired)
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
     * A COMMITTED file by name or by ID.
     */
    public synchronized Optional<FileMeta> find(String nameOrId) {
        return lookup(nameOrId).filter(FileMeta::isCommitted);
    }

    /**
     * One page of COMMITTED files, in upload order.
     */
    public synchronized List<FileMeta> list(int limit, int offset) {
        if (limit < 0 || offset < 0) {
            throw new IllegalArgumentException("limit and offset must not be negative");
        }

        List<FileMeta> page = new ArrayList<>(Math.min(limit, byId.size()));
        int skipped = 0;
        for (FileMeta file : byId.values()) {
            if (page.size() == limit) {
                break;
            }
            if (!file.isCommitted()) {
                continue;
            }
            if (skipped < offset) {
                skipped++;
                continue;
            }
            page.add(file);
        }
        return page;
    }

    /**
     * Forgets a COMMITTED file, freeing its name.
     *
     * @return the removed file, so the caller can tell its replicas to drop the bytes
     */
    public synchronized Optional<FileMeta> remove(String nameOrId) {
        Optional<FileMeta> file = find(nameOrId);
        file.ifPresent(this::forget);
        return file;
    }

    /**
     * Forgets every PENDING file allocated before {@code cutoff}.
     *
     * @return the removed files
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

    /**
     * One page of {@link #list} together with the number of COMMITTED files it was cut from.
     */
    public record Page(long total, List<FileMeta> files) {
    }

    /**
     * Like {@link #list}, plus the total, both read under the same lock so they agree.
     */
    public synchronized Page page(int limit, int offset) {
        long total = byId.values().stream().filter(FileMeta::isCommitted).count();
        return new Page(total, list(limit, offset));
    }

    /**
     * Number of files, PENDING included.
     */
    public synchronized int size() {
        return byId.size();
    }

    private Optional<FileMeta> lookup(String nameOrId) {
        UUID id = byName.get(nameOrId);
        if (id == null) {
            id = parseId(nameOrId);
        }
        return id == null ? Optional.empty() : Optional.ofNullable(byId.get(id));
    }

    private void forget(FileMeta file) {
        byId.remove(file.id());
        byName.remove(file.name());
    }

    private static UUID parseId(String text) {
        try {
            return UUID.fromString(text);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
