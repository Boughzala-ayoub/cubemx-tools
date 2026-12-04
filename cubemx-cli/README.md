# cubemx — headless STM32CubeMX CLI

A stateless command-line wrapper around STM32CubeMX's scripting console. Create and
configure STM32 projects with no GUI and **no changes to CubeMX** — it drives the
official `STM32CubeMX.exe -q` headless mode as a black box. All project state lives in
the `.ioc` file, so every command is an independent, stateless invocation.

## Setup

Build: `mvn -pl cubemx-core,cubemx-cli install` → `cubemx-cli/target/cubemx.jar`.
Point it at your install via `--cubemx-home <dir>` or the `CUBEMX_HOME` env var.
On Windows, put `cubemx.bat` on your PATH; elsewhere alias `java -jar .../cubemx.jar`.

```
export CUBEMX_HOME=/path/to/STM32CubeMX
cubemx --help
```

## Commands

| Command | Purpose |
|---|---|
| `new <MCU> <NAME> <PATH>` | Create a project and save its `.ioc` (`-t` toolchain) |
| `configure <IOC> <CMD>...` | Load, run console commands, save back (`-f file`) |
| `modes <MCU> <PERIPH>` | List a peripheral's available modes (discovery) |
| `params <MCU> <PERIPH>` | Suggest a peripheral's parameters + allowed values (discovery) |
| `functions <MCU> <PIN>` | List every signal a pin can carry (discovery) |
| `pinout <IOC>` | Export the pinout as CSV (`-o` to a file) |
| `read <IOC>` | Print the `.ioc` |
| `generate <IOC>` | Generate code (`--timeout`, large first run) |
| `script <CMD>...` | Raw console commands — escape hatch (`-f file`) |

Every command and subcommand has `--help`. Exit code: `0` success, `1` CubeMX reported
a failure (KO) or timed out, `2` usage/setup error.

## Example — an Ethernet + FreeRTOS project

```
cubemx new STM32F429ZITx IoTNode ./out
cubemx configure ./out/IoTNode.ioc \
  "set mode ETH RMII" \
  "set mode FREERTOS CMSIS_V2" \
  "set ip parameters FREERTOS Tasks01 netTask,24,1024,StartNetTask,Default,NULL,Dynamic,NULL,NULL" \
  "set mode I2C1 I2C" \
  "clock resolution"
cubemx pinout ./out/IoTNode.ioc          # verify signals landed
```

## Don't know the commands?

- **Mode names**: `cubemx modes STM32F429ZITx TIM3` lists them; quote multi-word modes
  (`"set mode TIM3 \"PWM Generation CH1\""`).
- **Which pin does what**: `cubemx functions STM32F429ZITx PA2` lists every signal it carries.
- **Parameter values** (baud rate, parity, word length): `cubemx params STM32F429ZITx USART3`
  lists every parameter with its default and allowed values, read from CubeMX's own IP
  database — so you get the exact correct strings without knowing HAL. This matters because
  CubeMX does **not** validate values you set (a typo silently produces broken code), so the
  suggested value is your only guard. `--all` also shows integer/free-form params like BaudRate.
- Or skip all of the above and **use the AI** (the cubemx-engineer agent / MCP server): it
  reads the same knowledge and picks the strings from a plain-English request.

## Notes

- ~7s startup per call (each invocation boots CubeMX). Batch commands into one
  `configure` call when you can, or use [mxBroker](https://github.com/Boughzala-ayoub/mxBroker),
  which keeps one CubeMX session warm so each command takes ~1s.
- The STM32H7 family hangs in headless mode (a power-supply dialog CubeMX can't show);
  use F4/F7/G4/L4/G0. Not a CLI limitation — it's CubeMX.
- Don't run two invocations against the same `.ioc` at once (file race); different
  projects in parallel are fine.
