package io.visionpilot.cubemx.cli;

import io.visionpilot.cubemx.CubeMx;
import io.visionpilot.cubemx.IocSpec;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

/**
 * {@code cubemx} - a stateless command-line wrapper around STM32CubeMX's headless
 * scripting console. Creates and configures STM32 projects with no GUI and no
 * changes to CubeMX itself; all state lives in the project's {@code .ioc} file.
 */
@Command(name = "cubemx",
        mixinStandardHelpOptions = true,
        version = "cubemx 0.1.0  (headless STM32CubeMX wrapper)",
        description = "Stateless command-line control of STM32CubeMX - create and configure "
                + "STM32 projects headlessly. Project state lives entirely in the .ioc file.",
        subcommands = {
                Cli.New.class, Cli.Configure.class, Cli.Pinout.class, Cli.Read.class,
                Cli.Modes.class, Cli.Functions.class, Cli.Params.class, Cli.Generate.class, Cli.Script.class,
                Cli.Extract.class, Cli.Apply.class, Cli.Merge.class },
        footer = {
                "",
                "Examples:",
                "  cubemx new STM32F429ZITx IoTNode ./out",
                "  cubemx configure ./out/IoTNode.ioc \"set mode ETH RMII\" \"set mode I2C1 I2C\"",
                "  cubemx modes STM32F429ZITx ETH",
                "  cubemx pinout ./out/IoTNode.ioc",
                "  cubemx generate ./out/IoTNode.ioc --timeout 900",
                "  cubemx extract ./out/IoTNode.ioc          # .ioc -> .cube, the file you commit",
                "  cubemx apply ./out/IoTNode.cube           # .cube -> .ioc, the file CubeMX opens",
                "",
                "The CubeMX install dir comes from --cubemx-home or the CUBEMX_HOME env var." })
public final class Cli {

    @Option(names = "--cubemx-home", paramLabel = "DIR",
            description = "STM32CubeMX install directory (contains STM32CubeMX.exe). "
                    + "Defaults to the CUBEMX_HOME environment variable.")
    String cubemxHome;

    public static void main(String[] args) {
        System.exit(new CommandLine(new Cli()).setCaseInsensitiveEnumValuesAllowed(true).execute(args));
    }

    /** Builds the engine, runs commands, prints output, returns a shell exit code. */
    int run(List<String> commands, long timeoutSeconds, boolean cap) {
        try {
            String out = new CubeMx(cubemxHome).runScript(commands, Duration.ofSeconds(timeoutSeconds), cap);
            System.out.println(out);
            return CubeMx.reportsFailure(out) ? 1 : 0;
        } catch (IllegalStateException e) {
            System.err.println("error: " + e.getMessage());
            return 2;
        } catch (Exception e) {
            System.err.println("error: " + e.getMessage());
            return 1;
        }
    }

    // ---- subcommands ----------------------------------------------------

    @Command(mixinStandardHelpOptions = true, name = "new", description = "Create a new project for an MCU and save its .ioc.")
    static final class New implements Callable<Integer> {
        @ParentCommand Cli root;
        @Parameters(index = "0", paramLabel = "MCU", description = "Exact MCU reference, e.g. STM32F429ZITx") String mcu;
        @Parameters(index = "1", paramLabel = "NAME", description = "Project name") String name;
        @Parameters(index = "2", paramLabel = "PATH", description = "Project folder") String path;
        @Option(names = {"-t", "--toolchain"}, defaultValue = "EWARM",
                description = "Toolchain: EWARM | MDK-ARM | STM32CubeIDE | Makefile (default: ${DEFAULT-VALUE}).")
        String toolchain;
        @Option(names = "--timeout", defaultValue = "180", description = "Seconds before CubeMX is killed (default: ${DEFAULT-VALUE}).")
        long timeout;

        public Integer call() {
            String ioc = Path.of(path, name + ".ioc").toString();
            int code = root.run(List.of(
                    "load " + mcu,
                    "project name " + name,
                    "project path " + path,
                    "project toolchain " + toolchain,
                    "config saveas " + ioc), timeout, false);
            if (code == 0) {
                System.out.println("Project .ioc: " + ioc);
            }
            return code;
        }
    }

    @Command(mixinStandardHelpOptions = true, name = "configure", aliases = "config",
            description = "Load a project, run configuration commands, then save the .ioc back.")
    static final class Configure implements Callable<Integer> {
        @ParentCommand Cli root;
        @Parameters(index = "0", paramLabel = "IOC", description = "Path to the project .ioc") String ioc;
        @Parameters(index = "1..*", arity = "0..*", paramLabel = "CMD",
                description = "Console commands, each quoted, e.g. \"set mode ETH RMII\".")
        List<String> commands = new ArrayList<>();
        @Option(names = {"-f", "--file"}, paramLabel = "FILE",
                description = "Read commands from a file, one per line (in addition to any given inline).")
        Path file;
        @Option(names = "--timeout", defaultValue = "180", description = "Seconds before CubeMX is killed (default: ${DEFAULT-VALUE}).")
        long timeout;

        public Integer call() throws Exception {
            if (absent(ioc)) {
                return 2;
            }
            List<String> script = new ArrayList<>();
            script.add("config load " + ioc);
            if (file != null) {
                Files.readAllLines(file).stream().map(String::trim).filter(s -> !s.isEmpty()).forEach(script::add);
            }
            script.addAll(commands);
            if (script.size() == 1) {
                System.err.println("error: no configuration commands given (inline or --file).");
                return 2;
            }
            script.add("config saveas " + ioc);
            return root.run(script, timeout, false);
        }
    }

    @Command(mixinStandardHelpOptions = true, name = "pinout", description = "Export a project's pinout as CSV (to stdout or a file).")
    static final class Pinout implements Callable<Integer> {
        @ParentCommand Cli root;
        @Parameters(index = "0", paramLabel = "IOC", description = "Path to the project .ioc") String ioc;
        @Option(names = {"-o", "--out"}, paramLabel = "CSV", description = "Write CSV here instead of printing it.")
        Path out;
        @Option(names = "--timeout", defaultValue = "120", description = "Seconds before CubeMX is killed (default: ${DEFAULT-VALUE}).")
        long timeout;

        public Integer call() throws Exception {
            if (absent(ioc)) {
                return 2;
            }
            Path target = out != null ? out : Files.createTempFile("cubemx-pinout-", ".csv");
            try {
                int code = root.run(List.of("config load " + ioc, "csv pinout " + target), timeout, false);
                if (code == 0 && out == null) {
                    System.out.println("---- pinout ----");
                    System.out.println(Files.readString(target));
                } else if (code == 0) {
                    System.out.println("Pinout written to " + out);
                }
                return code;
            } finally {
                if (out == null) {
                    Files.deleteIfExists(target);
                }
            }
        }
    }

    @Command(mixinStandardHelpOptions = true, name = "read", description = "Print a project's .ioc file (plain text key=value).")
    static final class Read implements Callable<Integer> {
        @Parameters(index = "0", paramLabel = "IOC", description = "Path to the project .ioc") Path ioc;

        public Integer call() throws Exception {
            if (!Files.exists(ioc)) {
                System.err.println("error: no such file: " + ioc);
                return 1;
            }
            System.out.println(Files.readString(ioc));
            return 0;
        }
    }

    @Command(mixinStandardHelpOptions = true, name = "modes", description = "List a peripheral's available modes for an MCU.")
    static final class Modes implements Callable<Integer> {
        @ParentCommand Cli root;
        @Parameters(index = "0", paramLabel = "MCU", description = "Exact MCU reference, e.g. STM32F429ZITx") String mcu;
        @Parameters(index = "1", paramLabel = "PERIPHERAL", description = "Peripheral name or regex, e.g. ETH, USART.*") String periph;
        @Option(names = "--timeout", defaultValue = "120", description = "Seconds before CubeMX is killed (default: ${DEFAULT-VALUE}).")
        long timeout;

        public Integer call() {
            return root.run(List.of("load " + mcu, "get modes " + periph), timeout, false);
        }
    }

    @Command(mixinStandardHelpOptions = true, name = "functions",
            description = "List every signal/function a pin can carry, for an MCU. "
                    + "Use it to discover which peripheral a pin supports.")
    static final class Functions implements Callable<Integer> {
        @ParentCommand Cli root;
        @Parameters(index = "0", paramLabel = "MCU", description = "Exact MCU reference, e.g. STM32F429ZITx") String mcu;
        @Parameters(index = "1", paramLabel = "PIN", description = "Pin name or regex, e.g. PA2 or PA.*") String pin;
        @Option(names = "--timeout", defaultValue = "120", description = "Seconds before CubeMX is killed (default: ${DEFAULT-VALUE}).")
        long timeout;

        public Integer call() {
            return root.run(List.of("load " + mcu, "get functions " + pin), timeout, false);
        }
    }

    @Command(mixinStandardHelpOptions = true, name = "params",
            description = "Suggest a peripheral's configurable parameters and their allowed values, "
                    + "read from CubeMX's own IP database. Answers \"what can I set, and to what?\" - "
                    + "the console cannot. CubeMX does NOT validate values you set, so use these.")
    static final class Params implements Callable<Integer> {
        @ParentCommand Cli root;
        @Parameters(index = "0", paramLabel = "MCU", description = "Exact MCU reference, e.g. STM32F429ZITx") String mcu;
        @Parameters(index = "1", paramLabel = "PERIPHERAL", description = "Peripheral instance, e.g. USART3, SPI2, ADC1") String periph;
        @Option(names = {"-a", "--all"}, description = "Show every parameter (default: only those with enumerated values).")
        boolean all;

        public Integer call() {
            List<io.visionpilot.cubemx.IpDatabase.Param> params;
            try {
                params = io.visionpilot.cubemx.IpDatabase.parameters(new CubeMx(root.cubemxHome).home(), mcu, periph);
            } catch (IllegalStateException e) {
                System.err.println("error: " + e.getMessage());
                return 2;
            } catch (Exception e) {
                System.err.println("error: " + e.getMessage());
                return 1;
            }
            System.out.printf("%s parameters - set with:  cubemx configure <ioc> \"set ip parameters %s <param> <value>\"%n%n",
                    periph, periph);
            int shown = 0;
            for (var p : params) {
                if (!all && p.values().isEmpty()) {
                    continue; // skip free-form/integer params unless --all
                }
                shown++;
                String def = p.defaultValue().isEmpty() ? "" : "  (default " + p.defaultValue() + ")";
                System.out.printf("  %-28s %s%s%n", p.name(),
                        p.values().isEmpty() ? "<" + typeLabel(p.type()) + ">" : "", def);
                for (var v : p.values()) {
                    String label = v.comment() == null || v.comment().isBlank() ? "" : "   - " + v.comment();
                    System.out.printf("      %-24s%s%n", v.value(), label);
                }
            }
            if (shown == 0) {
                System.out.println("  (no enumerated parameters; try --all for free-form/integer parameters)");
            } else if (!all) {
                System.out.println("\n(Integer/free-form parameters like BaudRate are hidden; use --all to see them.)");
            }
            return 0;
        }

        private static String typeLabel(String type) {
            return type == null || type.isBlank() ? "value" : type;
        }
    }

    @Command(mixinStandardHelpOptions = true, name = "generate", aliases = "gen",
            description = "Generate code from a project. First run for an MCU family downloads its "
                    + "firmware package - use a generous --timeout.")
    static final class Generate implements Callable<Integer> {
        @ParentCommand Cli root;
        @Parameters(index = "0", paramLabel = "IOC", description = "Path to the project .ioc") String ioc;
        @Option(names = "--timeout", defaultValue = "900", description = "Seconds before CubeMX is killed (default: ${DEFAULT-VALUE}).")
        long timeout;

        public Integer call() {
            if (absent(ioc)) {
                return 2;
            }
            return root.run(List.of("config load " + ioc, "project generate"), timeout, false);
        }
    }

    @Command(mixinStandardHelpOptions = true, name = "script", description = "Run raw CubeMX console commands - the do-anything escape hatch.")
    static final class Script implements Callable<Integer> {
        @ParentCommand Cli root;
        @Parameters(index = "0..*", arity = "0..*", paramLabel = "CMD", description = "Console commands, each quoted.")
        List<String> commands = new ArrayList<>();
        @Option(names = {"-f", "--file"}, paramLabel = "FILE", description = "Read commands from a file, one per line.")
        Path file;
        @Option(names = "--timeout", defaultValue = "180", description = "Seconds before CubeMX is killed (default: ${DEFAULT-VALUE}).")
        long timeout;

        public Integer call() throws Exception {
            List<String> script = new ArrayList<>();
            if (file != null) {
                Files.readAllLines(file).stream().map(String::trim).filter(s -> !s.isEmpty()).forEach(script::add);
            }
            script.addAll(commands);
            if (script.isEmpty()) {
                System.err.println("error: no commands given (inline or --file).");
                return 2;
            }
            return root.run(script, timeout, false);
        }
    }


    @Command(mixinStandardHelpOptions = true, name = "extract",
            description = "Convert a .ioc into the .cube file you commit: index registries collapsed "
                    + "to unordered sets, comma-packed lists split one per line, generator stamps dropped. "
                    + "Pure text - does not start CubeMX.")
    static final class Extract implements Callable<Integer> {
        @Parameters(index = "0", paramLabel = "IOC", description = "Path to the project .ioc") Path ioc;
        @Option(names = {"-o", "--out"}, paramLabel = "CUBE",
                description = "Where to write (default: the .ioc path with a .cube extension).")
        Path out;

        public Integer call() throws Exception {
            if (!Files.exists(ioc)) {
                System.err.println("error: no such file: " + ioc);
                return 1;
            }
            Path target = out != null ? out : swapExt(ioc, ".ioc", ".cube");
            Files.writeString(target, IocSpec.toSpec(Files.readString(ioc)));
            System.out.println("Wrote " + target);
            return 0;
        }
    }

    @Command(mixinStandardHelpOptions = true, name = "apply",
            description = "Convert a .cube file back into a .ioc CubeMX can open, then let CubeMX "
                    + "normalize it (re-derive index order, fill defaults) in one load/save.")
    static final class Apply implements Callable<Integer> {
        @ParentCommand Cli root;
        @Parameters(index = "0", paramLabel = "CUBE", description = "Path to the .cube file") Path cube;
        @Option(names = {"-o", "--out"}, paramLabel = "IOC",
                description = "Where to write (default: the .cube path with a .ioc extension).")
        Path out;
        @Option(names = "--no-normalize", description = "Skip the CubeMX pass (~7s). The .ioc stays valid "
                + "but keeps this tool's index order instead of CubeMX's.")
        boolean noNormalize;
        @Option(names = "--timeout", defaultValue = "180", description = "Seconds before CubeMX is killed (default: ${DEFAULT-VALUE}).")
        long timeout;

        public Integer call() throws Exception {
            if (!Files.exists(cube)) {
                System.err.println("error: no such file: " + cube);
                return 1;
            }
            Path target = out != null ? out : swapExt(cube, ".cube", ".ioc");
            Files.writeString(target, IocSpec.toIoc(Files.readString(cube)));
            if (noNormalize) {
                System.out.println("Wrote " + target + " (not normalized)");
                return 0;
            }
            int code = root.run(List.of("config load " + target, "config saveas " + target), timeout, false);
            if (code == 0) {
                System.out.println("Wrote " + target);
            }
            return code;
        }
    }


    @Command(mixinStandardHelpOptions = true, name = "merge",
            description = "Three-way merge two .cube files, as a git merge driver. Register it with:%n"
                    + "  git config merge.cube.name 'STM32 .cube set-aware merge'%n"
                    + "  git config merge.cube.driver 'java -jar <this>.jar merge %%O %%A %%B'%n"
                    + "  echo '*.cube merge=cube' >> .gitattributes%n"
                    + "Exits 0 when merged cleanly, 1 when a key needs a human.")
    static final class Merge implements Callable<Integer> {
        @Parameters(index = "0", paramLabel = "BASE", description = "Common ancestor (git %%O)") Path base;
        @Parameters(index = "1", paramLabel = "OURS", description = "Our version, also the output file (git %%A)") Path ours;
        @Parameters(index = "2", paramLabel = "THEIRS", description = "Their version (git %%B)") Path theirs;

        public Integer call() throws Exception {
            IocSpec.Merged merged = IocSpec.merge(
                    Files.readString(base), Files.readString(ours), Files.readString(theirs));
            Files.writeString(ours, merged.text());
            for (String key : merged.conflicts()) {
                System.err.println("conflict: " + key);
            }
            return merged.conflicts().isEmpty() ? 0 : 1;
        }
    }

    /**
     * Guards every command that asks CubeMX to load an existing project. Handed a path that
     * does not exist, CubeMX opens a modal "doesn't exist" dialog even in -q headless mode
     * and blocks until someone clicks OK, so an unattended run hangs until the timeout kills
     * it. Checking first turns that into an exit code.
     */
    static boolean absent(String path) {
        if (Files.exists(Path.of(path))) {
            return false;
        }
        System.err.println("error: no such file: " + path);
        return true;
    }

    /** Swaps a known file extension, appending it if absent. */
    static Path swapExt(Path path, String from, String to) {
        String s = path.toString();
        return Path.of(s.endsWith(from) ? s.substring(0, s.length() - from.length()) + to : s + to);
    }

    private Cli() {
    }
}
