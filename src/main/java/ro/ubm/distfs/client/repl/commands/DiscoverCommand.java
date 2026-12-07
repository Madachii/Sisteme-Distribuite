package ro.ubm.distfs.client.repl.commands;

import ro.ubm.distfs.client.ClientSession;
import ro.ubm.distfs.client.repl.Command;
import ro.ubm.distfs.client.repl.CommandSpec;
import ro.ubm.distfs.common.Role;
import ro.ubm.distfs.common.message.Members;

import java.io.IOException;
import java.io.PrintStream;
import java.util.List;
import java.util.Objects;

/**
 * {@code discover}: the nodes of the cluster with their health, address and free space.
 */
public final class DiscoverCommand implements Command<List<String>> {

    private static final CommandSpec<List<String>> SPEC = CommandSpec.of(
            "discover",
            "List cluster nodes",
            List::copyOf
    );

    private static final String ROW = "%-36s  %-21s  %-11s  %-7s  %10s  %s%n";

    private final ClientSession session;

    public DiscoverCommand(ClientSession session) {
        this.session = Objects.requireNonNull(session, "session");
    }

    @Override
    public CommandSpec<List<String>> spec() {
        return SPEC;
    }

    @Override
    public void execute(List<String> args, PrintStream out) {
        List<Members.Member> members;
        try {
            members = session.discover();
        } catch (IOException e) {
            out.println("discover failed: " + e.getMessage());
            return;
        }

        if (members.isEmpty()) {
            out.println("No nodes known to the coordinator yet.");
            return;
        }

        out.printf(ROW, "ID", "ADDRESS", "ROLE", "HEALTH", "FREE", "LAST HEARTBEAT");
        for (Members.Member member : members) {
            out.printf(ROW,
                    member.node().id(),
                    member.node().host() + ":" + member.node().tcpPort(),
                    member.role() == Role.COORDINATOR ? "COORDINATOR" : "NODE",
                    member.health(),
                    formatBytes(member.freeBytes()),
                    String.format("%.1f s ago", member.silenceMs() / 1000.0));
        }
        long active = members.stream().filter(member -> member.health().equals("ACTIV")).count();
        out.printf("%d nodes, %d ACTIV%n", members.size(), active);
    }

    private static String formatBytes(long bytes) {
        String[] units = {"B", "KB", "MB", "GB", "TB"};
        double value = bytes;
        int unit = 0;
        while (value >= 1024 && unit < units.length - 1) {
            value /= 1024;
            unit++;
        }
        return unit == 0 ? bytes + " B" : String.format("%.1f %s", value, units[unit]);
    }
}
