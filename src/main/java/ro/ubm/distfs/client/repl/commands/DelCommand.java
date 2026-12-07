package ro.ubm.distfs.client.repl.commands;

import ro.ubm.distfs.client.ClientSession;
import ro.ubm.distfs.client.repl.Arg;
import ro.ubm.distfs.client.repl.Command;
import ro.ubm.distfs.client.repl.CommandSpec;

import java.io.IOException;
import java.io.PrintStream;
import java.util.Objects;

/**
 * {@code del <name|id>}: removes a file from the cluster.
 */
public final class DelCommand implements Command<String> {

    private static final CommandSpec<String> SPEC = CommandSpec.of(
            "del",
            "Delete a file",
            tokens -> tokens.get(0),
            Arg.required("name|id")
    );

    private final ClientSession session;

    public DelCommand(ClientSession session) {
        this.session = Objects.requireNonNull(session, "session");
    }

    @Override
    public CommandSpec<String> spec() {
        return SPEC;
    }

    @Override
    public void execute(String nameOrId, PrintStream out) {
        try {
            if (session.delete(nameOrId)) {
                out.println("DELETED " + nameOrId);
            } else {
                out.println("NOT_FOUND " + nameOrId);
            }
        } catch (IOException e) {
            out.println("del failed: " + e.getMessage());
        }
    }
}
