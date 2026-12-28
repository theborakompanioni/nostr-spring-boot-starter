package org.tbk.nostr.store.benchmark;

import java.util.Arrays;
import java.util.List;

/**
 * Entry point of the benchmark harness: dispatches to the sub-command given as first argument.
 */
public final class BenchmarkMain {

    private static final String USAGE = """
            usage: <command> [options]
              generate --events N --seed S --out FILE [--threads T]
              load     --relay ws://host:port --in FILE [--from A] [--to B] [--connections C] [--max-seconds T] [--report FILE.json]
              query    --relay ws://host:port --manifest FILE.manifest.json [--connections C] [--duration-seconds D] [--warmup-seconds W]
                       [--mix read-only|read-heavy|backfill] [--in FILE --from A] [--seed S] --report FILE.json
              verify   --relay-a ws://host:port --relay-b ws://host:port --manifest FILE.manifest.json --report FILE.json
              dbsize   --sqlite FILE | --postgres jdbc:postgresql://host:port/db --user U --password P  --report FILE.json""";

    private BenchmarkMain() {
        throw new UnsupportedOperationException();
    }

    /**
     * Runs a sub-command and exits with a non-zero code if it fails.
     */
    public static void main(String[] args) {
        int exitCode = run(Arrays.asList(args));
        if (exitCode != 0) {
            System.exit(exitCode);
        }
    }

    static int run(List<String> arguments) {
        if (arguments.isEmpty()) {
            Console.info(USAGE);
            return 2;
        }
        try {
            Args args = new Args(arguments.subList(1, arguments.size()));
            switch (arguments.get(0)) {
                case "generate" -> GenerateCommand.run(args);
                case "load" -> LoadCommand.run(args);
                case "query" -> QueryCommand.run(args);
                case "verify" -> VerifyCommand.run(args);
                case "dbsize" -> DbSizeCommand.run(args);
                default -> {
                    Console.info(USAGE);
                    return 2;
                }
            }
            return 0;
        } catch (IllegalArgumentException e) {
            Console.info("error: %s", e.getMessage());
            Console.info(USAGE);
            return 2;
        } catch (Exception e) {
            Console.info("failed: %s", e);
            for (Throwable cause = e.getCause(); cause != null; cause = cause.getCause()) {
                Console.info("  caused by: %s", cause);
            }
            return 1;
        }
    }
}
