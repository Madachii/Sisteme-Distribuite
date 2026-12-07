package ro.ubm.distfs.common.message;

import ro.ubm.distfs.common.Protocol;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * The answer to LIST: how many files can be downloaded in total, then one page of them as groups
 * of {@value #FIELDS} fields {@code FILES <total> [<fileId> <name> <size> <createdAtMillis>]...}.
 * Only COMMITTED files appear; checksum and replicas are left to LOCATE.
 *
 * <p>It is not called LIST, like the request, so that a message name says which way it goes.</p>
 */
public record FileList(long total, List<Entry> files) implements Message {

    static final int FIELDS = 4;

    /**
     * One downloadable file.
     */
    public record Entry(UUID id, String name, long size, Instant createdAt) {

        public Entry {
            Objects.requireNonNull(id, "id");
            if (name == null || !Protocol.isValidName(name)) {
                throw new IllegalArgumentException("Invalid name: " + name);
            }
            if (size < 0) {
                throw new IllegalArgumentException("size must not be negative");
            }
            Objects.requireNonNull(createdAt, "createdAt");
        }
    }

    public FileList {
        files = List.copyOf(files);
        if (total < files.size()) {
            throw new IllegalArgumentException("total " + total + " is less than the " + files.size() + " files sent");
        }
    }

    @Override
    public MessageType type() {
        return MessageType.FILES;
    }

    @Override
    public String encode() {
        List<String> fields = new ArrayList<>(1 + files.size() * FIELDS);
        fields.add(Long.toString(total));
        for (Entry file : files) {
            fields.add(file.id().toString());
            fields.add(file.name());
            fields.add(Long.toString(file.size()));
            fields.add(Long.toString(file.createdAt().toEpochMilli()));
        }
        return Message.line(type(), fields.toArray(String[]::new));
    }

    static FileList decode(String body) {
        FieldReader reader = new FieldReader(MessageType.FILES, body, 1, Integer.MAX_VALUE);
        if ((body.split(" ").length - 1) % FIELDS != 0) {
            throw new IllegalArgumentException("FILES needs the total, then groups of " + FIELDS + " fields: " + body);
        }

        long total = reader.nextLong();
        List<Entry> files = new ArrayList<>();
        while (reader.hasNext()) {
            files.add(new Entry(reader.nextUUID(), reader.nextString(), reader.nextLong(),
                    Instant.ofEpochMilli(reader.nextLong())));
        }
        return new FileList(total, files);
    }
}
