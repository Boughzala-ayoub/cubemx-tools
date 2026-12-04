# CubeMX Tools

Headless control of STM32CubeMX — create and configure complete STM32 projects with
**no GUI** and **no changes to CubeMX**. It drives CubeMX's official
`STM32CubeMX.exe -q` scripting console as a black box; all project state lives in the
plain-text `.ioc` file, so every operation is stateless.

> Independent personal project driving STM32CubeMX's public `-q` scripting interface. Not affiliated with or endorsed by STMicroelectronics.

Two frontends over one engine:

| Module | What it is |
|---|---|
| `cubemx-core` | The engine: a stateless wrapper over the CubeMX console + an IP-database reader for parameter discovery |
| `cubemx-cli` | A `cubemx` command-line tool (see [cubemx-cli/README](cubemx-cli/README.md)) |
| `cubemx-mcp` | An MCP server exposing the same engine to AI agents |

Every call here boots CubeMX from scratch. If you run many commands in a row, the sibling
project [mxBroker](https://github.com/Boughzala-ayoub/mxBroker) keeps one CubeMX session
loaded in a daemon instead, so each command is a ~1s round-trip.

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

## Git-native projects: `.cube`

`.ioc` files do not merge. The pin registry is indexed in physical pin order, so adding one
peripheral renumbers every entry after it and a two-line change arrives as a two-hundred-line
diff. The accepted workaround on ST's forum is that one person at a time is allowed to touch
the file.

`extract` converts a `.ioc` into a `.cube` file you commit; `apply` converts it back. The
`.ioc` becomes a build artifact you can gitignore.

```
cubemx extract out/demo.ioc      # -> out/demo.cube, the file you commit
cubemx apply   out/demo.cube     # -> out/demo.ioc, the file CubeMX opens
```

What `.cube` changes, and nothing else:

- `Mcu.IP0..n` / `Mcu.Pin0..n` become unordered `Mcu.IPs+=` / `Mcu.Pins+=` sets, so adding a
  peripheral adds lines instead of shifting them.
- Comma-packed `*.IPParameters` values become one item per line.
- `MxCube.Version`, `MxDb.Version` and `functionlistsort` are dropped, so two people on
  different CubeMX releases stop conflicting. `apply` writes a deliberately old version stamp
  and lets CubeMX's migration path rewrite all three.

Measured on CubeMX 6.18: adding SPI1 to a small project touches 39 lines of `.ioc` and 20 of
`.cube`. `apply(extract(x))` is a fixed point once CubeMX has normalized the project once.

### Merging

A `.cube` file is a sorted set, and git merges lines, so two branches adding different
peripherals still collide positionally. Register the set-aware driver and they stop:

```
git config merge.cube.name   "STM32 .cube set-aware merge"
git config merge.cube.driver "java -jar /path/to/cubemx.jar merge %O %A %B"
echo "*.cube merge=cube" >> .gitattributes
```

Two branches, one adding SPI1 and one adding USART3, then `git merge`:

| File | Result |
|---|---|
| `board.cube` | merged clean, both peripherals present, pinout verified |
| `board.ioc` | 4 conflicts |

`+=` sets never conflict (everything either side added, minus anything either side removed).
Only two sides setting the same key to different values is a real conflict, and those are
written with ordinary markers for a human.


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

- ~7s startup per invocation (each boots CubeMX). Batch commands into one `configure` call,
  or use [mxBroker](https://github.com/Boughzala-ayoub/mxBroker) to keep CubeMX warm.
- The STM32H7 family hangs in headless mode (a power-supply dialog CubeMX cannot show) —
  use F4/F7/G4/L4/G0. Not a tool limitation; it's CubeMX.
- CubeMX does not validate parameter values you set, so use `cubemx params` to get the
  correct value strings from its own IP database.
- CubeMX resolves a bare relative path (`config load demo.ioc`) against something other than
  the working directory, finds nothing, and still prints `OK` — the load silently does nothing
  and the following `saveas` writes nothing. Every path is made absolute before it reaches the
  console, so this cannot bite through this tool.
