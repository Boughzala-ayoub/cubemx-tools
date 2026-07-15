# CubeMX Tools

Headless control of STM32CubeMX — create and configure complete STM32 projects with
**no GUI** and **no changes to CubeMX**. It drives CubeMX's official
`STM32CubeMX.exe -q` scripting console as a black box; all project state lives in the
plain-text `.ioc` file, so every operation is stateless.

Two frontends over one engine:

| Module | What it is |
|---|---|
| `cubemx-core` | The engine: a stateless wrapper over the CubeMX console + an IP-database reader for parameter discovery |
| `cubemx-cli` | A `cubemx` command-line tool (see [cubemx-cli/README](cubemx-cli/README.md)) |
| `cubemx-mcp` | An MCP server exposing the same engine to AI agents |

## Build

Requires JDK 21 and Maven 3.9+.

```
mvn install
```

Produces:
- `cubemx-cli/target/cubemx.jar` — the CLI (plus `cubemx-cli/cubemx.bat` launcher)
- `cubemx-mcp/target/cubemx-mcp-0.1.0.jar` — the MCP server

Point either at your install with the `CUBEMX_HOME` environment variable (or the CLI's
`--cubemx-home`).

## CLI quick start

```
export CUBEMX_HOME=/path/to/STM32CubeMX
cubemx --help
cubemx new STM32F429ZITx IoTNode ./out
cubemx params STM32F429ZITx USART3          # discover parameters + allowed values
cubemx configure ./out/IoTNode.ioc "set mode ETH RMII" "set mode I2C1 I2C"
cubemx pinout ./out/IoTNode.ioc             # verify
```

## AI skill (drive the CLI from any agent)

`.claude/skills/cubemx-cli/SKILL.md` is a Claude Code skill that teaches an AI to drive
the `cubemx` CLI (via the shell) to build STM32 projects. When Claude Code runs in this
project — or copy the folder to `~/.claude/skills/` for it to work everywhere — the AI
auto-uses it on requests like "create an STM32 project with UART and Ethernet". It carries
the full workflow (create → discover → configure → verify) and gotchas, so the AI needs no
prior CubeMX knowledge.

## MCP server (for AI agents)

Register with any MCP client. Claude Code:

```
claude mcp add cubemx -s user --env CUBEMX_HOME=/path/to/STM32CubeMX -- java -jar <path>/cubemx-mcp/target/cubemx-mcp-0.1.0.jar
```

Tools: `cubemx_new_project`, `cubemx_configure`, `cubemx_read_ioc`, `cubemx_write_ioc`,
`cubemx_export_pinout`, `cubemx_generate`, `cubemx_script`.

## Notes

- ~7s startup per invocation (each boots CubeMX). Batch commands into one `configure` call.
- The STM32H7 family hangs in headless mode (a power-supply dialog CubeMX cannot show) —
  use F4/F7/G4/L4/G0. Not a tool limitation; it's CubeMX.
- CubeMX does not validate parameter values you set, so use `cubemx params` to get the
  correct value strings from its own IP database.
