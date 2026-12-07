package ro.ubm.distfs.client.repl.commands;

import ro.ubm.distfs.common.message.ListFiles;

import java.util.List;

/**
 * {@code list [limit] [offset]}, with the defaults from docs/cerinte.md: 100 files from the first.
 */
public record ListArgs(int limit, int offset) {

    public ListArgs {
        // Same bounds as the LIST message, so a bad value is reported as usage, not as an error from the coordinator.
        new ListFiles(limit, offset);
    }

    /**
     * @throws IllegalArgumentException if a value is not a number or out of range
     */
    static ListArgs parse(List<String> tokens) {
        int limit = tokens.size() > 0 ? Integer.parseInt(tokens.get(0)) : ListFiles.DEFAULT_LIMIT;
        int offset = tokens.size() > 1 ? Integer.parseInt(tokens.get(1)) : 0;
        return new ListArgs(limit, offset);
    }
}
