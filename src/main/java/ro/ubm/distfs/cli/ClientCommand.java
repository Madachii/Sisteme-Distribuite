package ro.ubm.distfs.cli;

import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import ro.ubm.distfs.client.Client;
import ro.ubm.distfs.client.Repl;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.concurrent.Callable;

@Command(
        name = "client",
        description = "Start an interactive client"
)
public final class ClientCommand implements Callable<Integer> {

    @Option(names = {"-h", "--help"}, usageHelp = true, description = "Show this help message and exit.")
    private boolean helpRequested;

    @Option(names = "--coordinator", defaultValue = "localhost:7001",
            description = "host:port of the coordinator (default: ${DEFAULT-VALUE})")
    private String coordinator;

    @Override
    public Integer call() {
        try {
            new Repl(new Client(parseAddress(coordinator))).run();
            return 0;
        } catch (IOException e) {
            System.err.println("REPL failed: " + e.getMessage());
            return 1;
        }
    }

    // Not resolved here: the coordinator may not be up yet when the client starts.
    private static InetSocketAddress parseAddress(String hostPort) {
        int colon = hostPort.lastIndexOf(':');
        if (colon <= 0 || colon == hostPort.length() - 1) {
            throw new IllegalArgumentException("--coordinator must be host:port, got " + hostPort);
        }
        try {
            return InetSocketAddress.createUnresolved(hostPort.substring(0, colon),
                    Integer.parseInt(hostPort.substring(colon + 1)));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("--coordinator must be host:port, got " + hostPort, e);
        }
    }
}
