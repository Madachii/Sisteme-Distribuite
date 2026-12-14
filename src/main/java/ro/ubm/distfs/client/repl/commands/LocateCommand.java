package ro.ubm.distfs.client.repl.commands;

import ro.ubm.distfs.client.ClientSession;
import ro.ubm.distfs.client.repl.Arg;
import ro.ubm.distfs.client.repl.Command;
import ro.ubm.distfs.client.repl.CommandSpec;
import ro.ubm.distfs.common.message.Locations;

import java.io.IOException;
import java.io.PrintStream;
import java.util.Objects;

/**
 * {@code locate <name|id>}: prints a file's metadata and the nodes holding its copies.
 */
public final class LocateCommand implements Command<String> {

    private static final CommandSpec<String> SPEC = CommandSpec.of(
            "locate",
            "Find file locations",
            tokens -> tokens.get(0),
            Arg.required("name|id")
    );

    private static final String ROW = "  %-36s  %-21s  %s%n";

    private final ClientSession session;

    public LocateCommand(ClientSession session) {
        this.session = Objects.requireNonNull(session, "session");
    }

    @Override
    public CommandSpec<String> spec() {
        return SPEC;
    }

    @Override
    public void execute(String nameOrId, PrintStream out) {
        Locations locations;
        try {
            locations = session.locate(nameOrId).orElse(null);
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
        out.println("SIZE:     " + Sizes.format(locations.size()) + " (" + locations.size() + " bytes)");
        out.println("CHECKSUM: " + locations.checksum());
        out.println("REPLICAS:");
        if (locations.replicas().isEmpty()) {
            out.println("  (none known)");
            return;
        }
        for (Locations.Replica replica : locations.replicas()) {
            out.printf(ROW,
                    replica.node().id(),
                    replica.node().host() + ":" + replica.node().tcpPort(),
                    replica.health());
        }
    }
}
