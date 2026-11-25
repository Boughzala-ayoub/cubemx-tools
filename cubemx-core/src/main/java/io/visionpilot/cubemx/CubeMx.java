package io.visionpilot.cubemx;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Headless STM32CubeMX runner. CubeMX ships a full scripting console
 * ({@code java -jar STM32CubeMX.exe -q script.txt}) with commands like
 * {@code load <mcu>}, {@code project name/path/toolchain}, {@code config load/saveas},
 * {@code csv pinout}, {@code project generate} — everything the GUI does,
 * deterministic and with text output. No screen capture, no changes to CubeMX.
 *
 * <p>Stateless: every {@link #runScript} call is a fresh CubeMX process. All project
 * state lives in the {@code .ioc} file on disk — this class never holds a session.
 * Shared by the CLI ({@code cubemx-cli}) and MCP ({@code cubemx-mcp}) frontends.
 */
public final class CubeMx {

    private static final Logger log = LoggerFactory.getLogger(CubeMx.class);

    /** Cap applied only when {@code capOutput} is set (keeps MCP token cost bounded). */
    private static final int MAX_OUTPUT_CHARS = 8_000;

    /**
     * Console commands whose argument is a file path. CubeMX resolves a bare relative path
     * ({@code config load demo.ioc}) against something other than the working directory,
     * finds nothing, and still prints {@code OK} - so the load silently does nothing and the
     * following {@code saveas} writes nothing. {@code ./demo.ioc} works. Rather than rely on
     * every caller remembering the prefix, make the path absolute here, which is the one
     * place the CLI, the MCP server and raw scripts all pass through.
     */
    private static final java.util.regex.Pattern PATH_COMMAND =
            java.util.regex.Pattern.compile("^(config load|config saveas|csv pinout)[ 	]+([^ 	].*)$");

    private final Path home;

    /**
     * @param home CubeMX install dir (contains STM32CubeMX.exe). Resolution order:
     *             explicit arg → CUBEMX_HOME env var.
     * @throws IllegalStateException if the install dir cannot be located
     */
    public CubeMx(String home) {
        Path resolved = home != null && !home.isBlank() ? Path.of(home)
                : System.getenv("CUBEMX_HOME") != null ? Path.of(System.getenv("CUBEMX_HOME"))
                : null;
        if (resolved == null || !Files.exists(resolved.resolve("STM32CubeMX.exe"))) {
            throw new IllegalStateException(
                    "STM32CubeMX.exe not found. Set CUBEMX_HOME or pass --cubemx-home <install dir>.");
        }
        this.home = resolved;
    }

    public Path home() {
        return home;
    }

    /** Runs commands, returning filtered output capped for token economy (MCP frontend). */
    public String runScript(List<String> commands, Duration timeout) throws IOException, InterruptedException {
        return runScript(commands, timeout, true);
    }

    /**
     * Runs script commands in CubeMX's quiet console mode and returns the filtered
     * output (command echoes, OK/KO lines — log4j noise stripped).
     *
     * @param capOutput when true, truncate very long output (for LLM token budgets);
     *                  the CLI passes false to print everything (e.g. full pinout CSV)
     */
    public String runScript(List<String> commands, Duration timeout, boolean capOutput)
            throws IOException, InterruptedException {
        Path script = Files.createTempFile("cubemx-", ".txt");
        try {
            // Always terminate the session; a script without 'exit' hangs the console.
            String body = commands.stream().map(CubeMx::absolutePaths)
                    .collect(java.util.stream.Collectors.joining(System.lineSeparator()));
            if (commands.stream().noneMatch(c -> c.trim().equalsIgnoreCase("exit"))) {
                body += System.lineSeparator() + "exit";
            }
            Files.writeString(script, body);

            Path bundledJava = home.resolve("jre").resolve("bin").resolve("java.exe");
            String java = Files.exists(bundledJava) ? bundledJava.toString() : "java";
            ProcessBuilder pb = new ProcessBuilder(java, "-jar",
                    home.resolve("STM32CubeMX.exe").toString(), "-q", script.toString());
            pb.redirectErrorStream(true);
            // Output goes to a file, NOT a pipe we read inline: a blocking stream read
            // would never return if CubeMX hangs, silently defeating the timeout.
            Path outFile = Files.createTempFile("cubemx-out-", ".txt");
            pb.redirectOutput(outFile.toFile());
            log.info("Running CubeMX script ({} command(s))", commands.size());
            Process process = pb.start();
            try {
                if (!process.waitFor(timeout.toSeconds(), TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                    process.waitFor(10, TimeUnit.SECONDS);
                    return "TIMEOUT after " + timeout.toSeconds()
                            + "s — CubeMX was killed. Output so far:\n" + filter(Files.readString(outFile), capOutput);
                }
                return filter(Files.readString(outFile), capOutput) + "\n(exit code " + process.exitValue() + ")";
            } finally {
                Files.deleteIfExists(outFile);
            }
        } finally {
            Files.deleteIfExists(script);
        }
    }

    /** Rewrites a path-taking console command to use an absolute path. See {@link #PATH_COMMAND}. */
    static String absolutePaths(String command) {
        var m = PATH_COMMAND.matcher(command.trim());
        return m.matches() ? m.group(1) + " " + Path.of(m.group(2).trim()).toAbsolutePath().normalize() : command;
    }

    /** Self-check: {@code java -cp cubemx-core/target/classes io.visionpilot.cubemx.CubeMx} */
    public static void main(String[] args) {
        String abs = Path.of("demo.ioc").toAbsolutePath().toString();
        if (!absolutePaths("config load demo.ioc").equals("config load " + abs)) {
            throw new AssertionError("a bare relative path must be made absolute");
        }
        if (!absolutePaths("config saveas ./demo.ioc").equals("config saveas " + abs)) {
            throw new AssertionError("a ./ relative path must be made absolute");
        }
        if (!absolutePaths("set mode USART2 Asynchronous").equals("set mode USART2 Asynchronous")) {
            throw new AssertionError("commands that take no path must be left alone");
        }
        System.out.println("CubeMx self-check passed");
    }

    /** True if the output contains a CubeMX failure marker (KO line or a timeout). */
    public static boolean reportsFailure(String output) {
        return output.startsWith("TIMEOUT after")
                || output.lines().anyMatch(l -> l.trim().equals("KO"));
    }

    /** Strips launcher/log4j noise; keeps command echoes, OK/KO lines, and errors. */
    static String filter(String raw, boolean cap) {
        StringBuilder sb = new StringBuilder();
        for (String line : raw.split("\r?\n")) {
            if (line.matches("^\\d{4}-\\d{2}-\\d{2}.*")     // log4j timestamps
                    || line.startsWith("Picked up ")
                    || line.startsWith("log4j ")
                    || line.contains("Could not open/create prefs")
                    || line.contains("java.util.prefs")
                    || line.isBlank()) {
                continue;
            }
            sb.append(line).append('\n');
        }
        String out = sb.toString().trim();
        if (cap && out.length() > MAX_OUTPUT_CHARS) {
            out = out.substring(0, MAX_OUTPUT_CHARS / 2)
                    + "\n... [" + (out.length() - MAX_OUTPUT_CHARS) + " chars omitted] ...\n"
                    + out.substring(out.length() - MAX_OUTPUT_CHARS / 2);
        }
        return out;
    }
}
