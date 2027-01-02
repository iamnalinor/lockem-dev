package lockem.test;

import android.content.Context;
import android.content.Intent;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.stream.Collectors;

/** The plain app asks for root, as any app does. */
final class RoleCommands {
    private RoleCommands() {}

    static String run(Context context, String command, Intent intent) {
        return "su".equals(command) ? su() : "unknown command " + command;
    }

    /** Runs `id` through su from this process. The answer is the exit code and what su printed. */
    private static String su() {
        try {
            Process process = new ProcessBuilder("su", "-c", "id").redirectErrorStream(true).start();
            try (BufferedReader output =
                    new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String text = output.lines().collect(Collectors.joining(" "));
                return "exit=" + process.waitFor() + " " + text;
            }
        } catch (IOException error) {
            return "did not start: " + error.getMessage();
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            return "interrupted";
        }
    }
}
