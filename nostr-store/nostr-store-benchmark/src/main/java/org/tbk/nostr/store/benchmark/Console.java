package org.tbk.nostr.store.benchmark;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;

/**
 * Prints progress and results of the command-line tool to standard output.
 */
final class Console {

    private static final PrintStream STDOUT = new PrintStream(new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8);

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");

    private Console() {
        throw new UnsupportedOperationException();
    }

    @SuppressFBWarnings(value = "FORMAT_STRING_MANIPULATION", justification = "format strings are constants of this tool")
    static void info(String format, Object... args) {
        String message = args.length == 0 ? format : String.format(format, args);
        synchronized (STDOUT) {
            STDOUT.println(LocalTime.now().format(TIME) + " " + message);
        }
    }
}
