package ro.ubm.distfs.client.repl.commands;

import ro.ubm.distfs.client.ClientSession;
import ro.ubm.distfs.client.repl.Arg;
import ro.ubm.distfs.client.repl.Command;
import ro.ubm.distfs.client.repl.CommandSpec;
import ro.ubm.distfs.common.message.FileList;

import java.io.IOException;
import java.io.PrintStream;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Objects;

/**
 * {@code list [limit] [offset]}: the files that can be downloaded, one page at a time.
 * Files still being uploaded (PENDING) are not shown.
 */
public final class ListCommand implements Command<ListArgs> {

    private static final CommandSpec<ListArgs> SPEC = CommandSpec.of(
            "list",
            "List stored files",
            ListArgs::parse,
            Arg.optional("limit"),
            Arg.optional("offset")
    );

    private static final String ROW = "%-30s  %10s  %-19s  %s%n";

    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());

    private final ClientSession session;

    public ListCommand(ClientSession session) {
        this.session = Objects.requireNonNull(session, "session");
    }

    @Override
    public CommandSpec<ListArgs> spec() {
        return SPEC;
    }

    @Override
    public void execute(ListArgs args, PrintStream out) {
        FileList list;
        try {
            list = session.list(args.limit(), args.offset());
        } catch (IOException e) {
            out.println("list failed: " + e.getMessage());
            return;
        }

        if (list.files().isEmpty()) {
            out.println(list.total() == 0
                    ? "No files stored yet."
                    : "No files from offset " + args.offset() + "; there are " + list.total() + ".");
            return;
        }

        out.printf(ROW, "NAME", "SIZE", "UPLOADED", "ID");
        for (FileList.Entry file : list.files()) {
            out.printf(ROW, file.name(), Sizes.format(file.size()), TIME.format(file.createdAt()), file.id());
        }

        int from = args.offset() + 1;
        int to = args.offset() + list.files().size();
        out.printf("%d-%d of %d files%n", from, to, list.total());
        if (to < list.total()) {
            out.printf("next page: list %d %d%n", args.limit(), to);
        }
    }
}
