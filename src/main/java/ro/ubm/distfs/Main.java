package ro.ubm.distfs;

import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;
import ro.ubm.distfs.cli.ClientCommand;
import ro.ubm.distfs.cli.NodeCommand;

import java.util.concurrent.Callable;

@Command(
        name = "DistFS",
        description = "Distributed file system",
        subcommands = { NodeCommand.class, ClientCommand.class }
)
public final class Main implements Callable<Integer> {

    private static final int FAILURE = 1;
    private static final int CONFIG_ERROR = 2;

    @Spec
    private CommandSpec spec;

    @Option(names = {"-h", "--help"}, usageHelp = true, description = "Show this help message and exit.")
    private boolean helpRequested;

    @Override
    public Integer call() {
        spec.commandLine().usage(System.err);
        return FAILURE;
    }

    public static void main(String[] args) {
        int exitCode = new CommandLine(new Main())
                .setCaseInsensitiveEnumValuesAllowed(true)
                .setExecutionExceptionHandler(Main::handleError)
                .execute(args);
        System.exit(exitCode);
    }

    private static int handleError(Exception ex, CommandLine commandLine, CommandLine.ParseResult parseResult) {
        Throwable cause = ex instanceof CommandLine.ExecutionException && ex.getCause() != null
                ? ex.getCause()
                : ex;

        if (cause instanceof InterruptedException) {
            Thread.currentThread().interrupt();
        }

        if (cause instanceof IllegalArgumentException) {
            commandLine.getErr().println("Configuration error: " + cause.getMessage());
            commandLine.usage(commandLine.getErr());
            return CONFIG_ERROR;
        }

        commandLine.getErr().println("Error: " + cause.getMessage());
        return FAILURE;
    }
}
