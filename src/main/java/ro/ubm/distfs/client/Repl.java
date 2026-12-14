package ro.ubm.distfs.client;

import ro.ubm.distfs.common.Message;
import ro.ubm.distfs.common.Role;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Interactive line-oriented REPL for the client commands defined in {@code docs/cerinte.md}.
 */
public final class Repl {

    private static final String HELP = """
            Commands:
              put <name> <path>            Upload a file
              get <name|id> <path>         Download a file
              locate <name|id>             Find file locations
              list [limit] [offset]        List stored files
              del <name|id>                Delete a file
              discover                     List cluster nodes
              help                         Show this help
              quit                         Exit
            """;

    private static final String LIST_ROW = "%-30s  %10s  %-19s  %s%n";
    private static final String LOCATE_ROW = "  %-36s  %-21s  %s%n";
    private static final String DISCOVER_ROW = "%-36s  %-21s  %-11s  %-7s  %10s  %s%n";
    private static final String[] SIZE_UNITS = {"B", "KB", "MB", "GB", "TB"};
    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());

    private final Client client;
    private final BufferedReader in;
    private final PrintStream out;

    public Repl(Client client) {
        this(
                client,
                new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8)),
                System.out
        );
    }

    public Repl(Client client, BufferedReader in, PrintStream out) {
        this.client = Objects.requireNonNull(client, "client");
        this.in = Objects.requireNonNull(in, "in");
        this.out = Objects.requireNonNull(out, "out");
    }

    public void run() throws IOException {
        out.println("Type 'help' for commands, 'quit' to exit.");

        while (true) {
            out.print("distfs> ");
            out.flush();

            String line = in.readLine();
            if (line == null) {
                out.println();
                return;
            }

            line = line.trim();
            if (line.isEmpty()) {
                continue;
            }

            List<String> tokens = Arrays.asList(line.split("\\s+"));
            String cmd = tokens.getFirst();
            List<String> args = tokens.subList(1, tokens.size());

            switch (cmd) {
                case "quit", "exit" -> {
                    return;
                }
                case "help" -> out.print(HELP);
                case "put" -> handlePut(args);
                case "get" -> handleGet(args);
                case "locate" -> handleLocate(args);
                case "list" -> handleList(args);
                case "del" -> handleDel(args);
                case "discover" -> handleDiscover(args);
                default -> out.printf("Unknown command: %s. Type 'help' for commands.%n", cmd);
            }
        }
    }

    private void handlePut(List<String> args) {
        if (args.size() != 2) {
            out.println("Usage: put <name> <path>");
            return;
        }

        String name = args.get(0);
        try {
            UUID id = client.put(name, Path.of(args.get(1)));
            out.println("STORED " + name + " " + id);
        } catch (InvalidPathException | IOException e) {
            out.println("put failed: " + e.getMessage());
        }
    }

    private void handleGet(List<String> args) {
        if (args.size() != 2) {
            out.println("Usage: get <name|id> <path>");
            return;
        }

        String nameOrId = args.get(0);
        try {
            Path destination = Path.of(args.get(1));
            if (client.get(nameOrId, destination)) {
                out.println("Saved to " + destination);
            } else {
                out.println("NOT_FOUND " + nameOrId);
            }
        } catch (InvalidPathException | IOException e) {
            out.println("get failed: " + e.getMessage());
        }
    }

    private void handleLocate(List<String> args) {
        if (args.size() != 1) {
            out.println("Usage: locate <name|id>");
            return;
        }

        String nameOrId = args.getFirst();
        Message.Locations locations;
        try {
            locations = client.locate(nameOrId).orElse(null);
        } catch (IOException e) {
            out.println("locate failed: " + e.getMessage());
            return;
        }

        if (locations == null) {
            out.println("NOT_FOUND " + nameOrId);
            return;
        }

        out.println("ID:       " + locations.id());
        out.println("NAME:     " + locations.name());
        out.println("SIZE:     " + formatSize(locations.size()) + " (" + locations.size() + " bytes)");
        out.println("CHECKSUM: " + locations.checksum());
        out.println("REPLICAS:");
        if (locations.replicas().isEmpty()) {
            out.println("  (none known)");
            return;
        }
        for (Message.Locations.Replica replica : locations.replicas()) {
            out.printf(LOCATE_ROW,
                    replica.node().id(),
                    replica.node().host() + ":" + replica.node().tcpPort(),
                    replica.health());
        }
    }

    private void handleList(List<String> args) {
        if (args.size() > 2) {
            out.println("Usage: list [limit] [offset]");
            return;
        }

        int limit;
        int offset;
        try {
            limit = !args.isEmpty() ? Integer.parseInt(args.get(0)) : Message.ListFiles.DEFAULT_LIMIT;
            offset = args.size() > 1 ? Integer.parseInt(args.get(1)) : 0;
            new Message.ListFiles(limit, offset); // validate bounds before dialing
        } catch (IllegalArgumentException e) {
            out.println("Usage: list [limit] [offset]");
            return;
        }

        Message.FileList list;
        try {
            list = client.list(limit, offset);
        } catch (IOException e) {
            out.println("list failed: " + e.getMessage());
            return;
        }

        if (list.files().isEmpty()) {
            out.println(list.total() == 0
                    ? "No files stored yet."
                    : "No files from offset " + offset + "; there are " + list.total() + ".");
            return;
        }

        out.printf(LIST_ROW, "NAME", "SIZE", "UPLOADED", "ID");
        for (Message.FileList.Entry file : list.files()) {
            out.printf(LIST_ROW, file.name(), formatSize(file.size()), TIME.format(file.createdAt()), file.id());
        }

        int from = offset + 1;
        int to = offset + list.files().size();
        out.printf("%d-%d of %d files%n", from, to, list.total());
        if (to < list.total()) {
            out.printf("next page: list %d %d%n", limit, to);
        }
    }

    private void handleDel(List<String> args) {
        if (args.size() != 1) {
            out.println("Usage: del <name|id>");
            return;
        }

        String nameOrId = args.getFirst();
        try {
            if (client.delete(nameOrId)) {
                out.println("DELETED " + nameOrId);
            } else {
                out.println("NOT_FOUND " + nameOrId);
            }
        } catch (IOException e) {
            out.println("del failed: " + e.getMessage());
        }
    }

    private void handleDiscover(List<String> args) {
        if (!args.isEmpty()) {
            out.println("Usage: discover");
            return;
        }

        List<Message.Members.Member> members;
        try {
            members = client.discover();
        } catch (IOException e) {
            out.println("discover failed: " + e.getMessage());
            return;
        }

        if (members.isEmpty()) {
            out.println("No nodes known to the coordinator yet.");
            return;
        }

        out.printf(DISCOVER_ROW, "ID", "ADDRESS", "ROLE", "HEALTH", "FREE", "LAST HEARTBEAT");
        for (Message.Members.Member member : members) {
            out.printf(DISCOVER_ROW,
                    member.node().id(),
                    member.node().host() + ":" + member.node().tcpPort(),
                    member.role() == Role.COORDINATOR ? "COORDINATOR" : "NODE",
                    member.health(),
                    formatSize(member.freeBytes()),
                    String.format("%.1f s ago", member.silenceMs() / 1000.0));
        }
        long active = members.stream().filter(member -> member.health().equals("ACTIV")).count();
        out.printf("%d nodes, %d ACTIV%n", members.size(), active);
    }

    private static String formatSize(long bytes) {
        double value = bytes;
        int unit = 0;
        while (value >= 1024 && unit < SIZE_UNITS.length - 1) {
            value /= 1024;
            unit++;
        }
        return unit == 0 ? bytes + " B" : String.format("%.1f %s", value, SIZE_UNITS[unit]);
    }
}
