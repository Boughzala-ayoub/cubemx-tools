package io.visionpilot.cubemx;

import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * MCP tools for full, deterministic STM32CubeMX control — text in, text out,
 * no screenshots. The intended agent loop:
 *
 * <ol>
 *   <li>{@code cubemx_new_project} — create a project for an exact MCU</li>
 *   <li>{@code cubemx_read_ioc} → edit → {@code cubemx_write_ioc} — configure
 *       peripherals/clocks/pins by editing the plain-text .ioc</li>
 *   <li>{@code cubemx_export_pinout} — cheap validation that CubeMX accepted it</li>
 *   <li>{@code cubemx_generate} — generate the code</li>
 *   <li>{@code cubemx_script} — escape hatch for everything else</li>
 * </ol>
 */
final class CubeMxTools {

    private final CubeMx cubemx;

    CubeMxTools(CubeMx cubemx) {
        this.cubemx = cubemx;
    }

    /**
     * The generic configuration vocabulary CubeMX's console understands — works for
     * ANY peripheral on ANY MCU, with CubeMX auto-assigning pins like the GUI does.
     */
    private static final String COMMAND_VOCABULARY =
            "Configuration commands (generic, any peripheral, any MCU): "
            + "'get modes <periph regex>' lists a peripheral's modes; "
            + "'set mode <Periph> <Mode>' enables it with pins auto-assigned — QUOTE multi-word modes, "
            + "e.g. set mode USART2 Asynchronous | set mode TIM3 \"PWM Generation CH1\" | set mode CAN1 Activated; "
            + "'set pin <pin> <signal>' maps a pin directly (e.g. set pin PD12 GPIO_Output); "
            + "'get mode active .*' shows everything currently enabled; "
            + "'set ip parameters <ip> <param> <value>' sets ANY peripheral parameter "
            + "(e.g. set ip parameters USART2 BaudRate 9600; also RCC clock values), "
            + "'get ip parameters <ip> <param|.*>' reads them back (regex matches only explicitly-set params); "
            + "'set gpio parameters <pin> <param> <value>' configures pins "
            + "(GPIO_Label, GPIO_PuPd GPIO_PULLUP|GPIO_PULLDOWN, GPIO_Speed, PinState), "
            + "'get gpio parameters <pin> .*' dumps a pin's full GPIO config; "
            + "'clock resolution' auto-resolves the clock tree after RCC changes; "
            + "'get mode_param_list <periph> <mode>' / 'get mode_param_possvalue <periph> <mode> <param>' "
            + "list parameters and allowed values; 'get functions <pin regex>' lists what a pin can do; "
            + "'get signal <pin>', 'get pinout', 'setDriver' also available. "
            + "MIDDLEWARE ('get modes' does not list middleware, but 'set mode' works with internal names): "
            + "FreeRTOS: 'set mode FREERTOS CMSIS_V2' (or CMSIS_V1); define tasks via "
            + "set ip parameters FREERTOS Tasks01 name,priority,stack,entryFn,Default,NULL,Dynamic,NULL,NULL"
            + "(';'-separate multiple tasks). "
            + "USB device: 'set mode USB_OTG_FS Device_Only' THEN 'set mode USB_DEVICE CDC_FS' "
            + "(same pattern for HID_FS/MSC_FS/DFU_FS/AUDIO_FS). "
            + "Install missing firmware packages headlessly: 'swmgr install STM32Cube_FW_F4_V1.28.3 ask'. "
            + "Any command run with wrong/missing args prints its usage — self-discoverable. ";

    List<SyncToolSpecification> all() {
        return List.of(
                tool("cubemx_script",
                        "Run raw STM32CubeMX console commands (one per line) headlessly and return the output. "
                        + "Session commands: load <mcu>, loadboard <board>, project name|path|toolchain|generate, "
                        + "config load|save|saveas <file.ioc>, csv pinout <file>, xbuild <path>, help. "
                        + COMMAND_VOCABULARY
                        + "'exit' is appended automatically. NOTE: each call is a fresh CubeMX session — to work on "
                        + "an existing project start with 'config load <ioc>' and end with 'config save', or use "
                        + "cubemx_configure which does that for you.",
                        """
                        {"type":"object","properties":{
                          "commands":{"type":"string","description":"Script commands, newline-separated"},
                          "timeout_seconds":{"type":"number","default":120}},
                         "required":["commands"]}""",
                        args -> text(run(lines(str(args, "commands")), timeout(args, 120)))),
                tool("cubemx_configure",
                        "Configure an existing project: loads its .ioc, runs your commands, saves the .ioc back. "
                        + "This is the universal way to enable/configure ANY peripheral. "
                        + COMMAND_VOCABULARY
                        + "Typical: 'set mode SPI1 Full-Duplex Master' + 'set mode TIM3 <mode from get modes TIM3>'. "
                        + "Verify afterwards with cubemx_export_pinout.",
                        """
                        {"type":"object","properties":{
                          "ioc_path":{"type":"string"},
                          "commands":{"type":"string","description":"Configuration commands, newline-separated"},
                          "timeout_seconds":{"type":"number","default":180}},
                         "required":["ioc_path","commands"]}""",
                        args -> {
                            String ioc = str(args, "ioc_path");
                            java.util.List<String> script = new java.util.ArrayList<>();
                            script.add("config load " + ioc);
                            script.addAll(lines(str(args, "commands")));
                            script.add("config saveas " + ioc);
                            return text(run(script, timeout(args, 180)));
                        }),
                tool("cubemx_new_project",
                        "Create a new STM32CubeMX project for an exact MCU part (e.g. STM32F407VGTx) and save its "
                        + ".ioc. Returns the .ioc path. Configure peripherals afterwards by editing the .ioc "
                        + "(cubemx_read_ioc / cubemx_write_ioc).",
                        """
                        {"type":"object","properties":{
                          "mcu":{"type":"string","description":"Exact MCU reference, e.g. STM32F407VGTx"},
                          "project_name":{"type":"string"},
                          "project_path":{"type":"string","description":"Folder for the project"},
                          "toolchain":{"type":"string","default":"EWARM","description":"EWARM | MDK-ARM | STM32CubeIDE | Makefile"}},
                         "required":["mcu","project_name","project_path"]}""",
                        args -> {
                            String name = str(args, "project_name");
                            String path = str(args, "project_path");
                            String toolchain = args.get("toolchain") == null ? "EWARM" : str(args, "toolchain");
                            String ioc = Path.of(path, name + ".ioc").toString();
                            String out = run(List.of(
                                    "load " + str(args, "mcu"),
                                    "project name " + name,
                                    "project path " + path,
                                    "project toolchain " + toolchain,
                                    "config saveas " + ioc), timeout(args, 180));
                            return text("ioc: " + ioc + "\n" + out);
                        }),
                tool("cubemx_read_ioc",
                        "Read a CubeMX .ioc project file (plain text key=value). Edit and save with "
                        + "cubemx_write_ioc to configure peripherals, pins, and clocks.",
                        """
                        {"type":"object","properties":{
                          "path":{"type":"string"}},"required":["path"]}""",
                        args -> text(Files.readString(Path.of(str(args, "path"))))),
                tool("cubemx_write_ioc",
                        "Overwrite a .ioc file with new content (full text). Recipes — always keep Mcu.IPn / "
                        + "Mcu.Pinn lists sorted with correct Mcu.IPNb / Mcu.PinsNb counts. "
                        + "UART (USART2 async PA2/PA3): PA2.Mode=Asynchronous, PA2.Signal=USART2_TX, PA3 likewise RX, "
                        + "USART2.IPParameters=VirtualMode, USART2.VirtualMode=VM_ASYNC. "
                        + "I2C (I2C1 PB6/PB7): PB6.Mode=I2C, PB6.Signal=I2C1_SCL, PB7 likewise SDA. "
                        + "SPI master (SPI1 PA5/PB4/PA7): pin Mode=TX_Rx, Signals=SPI1_SCK/MISO/MOSI, SPI1.Mode=SPI_MODE_MASTER. "
                        + "GPIO output: PD12.Signal=GPIO_Output. "
                        + "TIMER channels need THREE things: pin PA6.Signal=S_TIM3_CH1 (S_ prefix), a shared-signal map "
                        + "SH.S_TIM3_CH1.0=TIM3_CH1,PWM Generation1 CH1 + SH.S_TIM3_CH1.ConfNb=1, and the IP params with "
                        + "BACKSLASH-ESCAPED spaces in the key: TIM3.Channel-PWM\\ Generation1\\ CH1=TIM_CHANNEL_1 + "
                        + "TIM3.IPParameters=Channel-PWM Generation1 CH1. "
                        + "Validate with cubemx_export_pinout afterwards and iterate until every expected signal appears.",
                        """
                        {"type":"object","properties":{
                          "path":{"type":"string"},
                          "content":{"type":"string"}},"required":["path","content"]}""",
                        args -> {
                            Files.writeString(Path.of(str(args, "path")), str(args, "content"));
                            return text("written " + str(args, "content").length() + " chars to " + str(args, "path"));
                        }),
                tool("cubemx_export_pinout",
                        "Load a .ioc in CubeMX and export the resulting pinout as CSV — the cheap way to verify "
                        + "CubeMX accepted a configuration (e.g. PA2 shows USART2_TX).",
                        """
                        {"type":"object","properties":{
                          "ioc_path":{"type":"string"}},"required":["ioc_path"]}""",
                        args -> {
                            Path csv = Files.createTempFile("cubemx-pinout-", ".csv");
                            String out = run(List.of(
                                    "config load " + str(args, "ioc_path"),
                                    "csv pinout " + csv), timeout(args, 120));
                            String result = Files.exists(csv) ? Files.readString(csv) : ("no csv produced\n" + out);
                            Files.deleteIfExists(csv);
                            return text(result);
                        }),
                tool("cubemx_generate",
                        "Load a .ioc and generate the project code. NOTE: first-time generation for a family "
                        + "downloads the STM32Cube firmware package (can take minutes); use a generous timeout.",
                        """
                        {"type":"object","properties":{
                          "ioc_path":{"type":"string"},
                          "timeout_seconds":{"type":"number","default":900}},
                         "required":["ioc_path"]}""",
                        args -> text(run(List.of(
                                "config load " + str(args, "ioc_path"),
                                "project generate"), timeout(args, 900)))));
    }

    // ---- plumbing -------------------------------------------------------

    private String run(List<String> commands, Duration timeout) {
        try {
            return cubemx.runScript(commands, timeout);
        } catch (Exception e) {
            throw new RuntimeException("CubeMX run failed: " + e.getMessage(), e);
        }
    }

    private static List<String> lines(String commands) {
        return commands.lines().map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    private static Duration timeout(Map<String, Object> args, int defaultSeconds) {
        Object t = args.get("timeout_seconds");
        return Duration.ofSeconds(t instanceof Number n ? n.longValue() : defaultSeconds);
    }

    private static String str(Map<String, Object> args, String key) {
        Object v = args.get(key);
        return v == null ? null : String.valueOf(v);
    }

    private static CallToolResult text(String message) {
        return new CallToolResult(List.of(new McpSchema.TextContent(message)), false, null, null);
    }

    private static CallToolResult error(String message) {
        return new CallToolResult(List.of(new McpSchema.TextContent(message)), true, null, null);
    }

    private interface ToolBody {
        CallToolResult apply(Map<String, Object> args) throws Exception;
    }

    private static SyncToolSpecification tool(String name, String description, String schema, ToolBody handler) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name(name)
                .description(description)
                .inputSchema(McpJsonDefaults.getMapper(), schema)
                .build();
        return new SyncToolSpecification(tool, (exchange, request) -> {
            try {
                Map<String, Object> arguments = request.arguments() == null ? Map.of() : request.arguments();
                return handler.apply(arguments);
            } catch (Exception e) {
                return error(e.getMessage() == null ? e.toString() : e.getMessage());
            }
        });
    }
}
