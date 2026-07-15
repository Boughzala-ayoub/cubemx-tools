---
name: cubemx-cli
description: Create, configure, and generate STM32 projects headlessly by driving the `cubemx` command-line tool through the shell. Use whenever the user wants to build or edit an STM32CubeMX project - add peripherals (UART, SPI, I2C, ADC, timers, Ethernet, CAN, USB), set parameters (baud rate, clocks), configure pins/GPIO, add FreeRTOS tasks, or generate HAL code - without opening the CubeMX GUI. Triggers: "create an STM32 project", "configure CubeMX", "add UART/SPI/I2C/Ethernet/FreeRTOS", "set the baud rate", "generate STM32 code", "STM32CubeMX", "cubemx".
---

# Drive STM32CubeMX with the `cubemx` CLI

You control STM32CubeMX headlessly by running the `cubemx` command-line tool via the
shell (Bash). No GUI, no screenshots. It wraps CubeMX's official scripting console; all
project state lives in the plain-text `.ioc` file, so every command is stateless.

## Invocation

The tool is a runnable jar in this project. Build it once if missing:
`mvn -f <project>/pom.xml install` -> `cubemx-cli/target/cubemx.jar`.

Run it as (one line). Set the CubeMX install dir via `--cubemx-home` or the `CUBEMX_HOME`
env var:

```
java -jar <project>/cubemx-cli/target/cubemx.jar --cubemx-home <STM32CubeMX-install-dir> <command> [args]
```

Tip: define a shell alias/variable for the prefix so commands read as `cubemx <command>`.
If unsure of any command, run it with `--help` - every command self-documents. Start with
`... --help` for the command list.

## Workflow (always follow this)

1. **Create**: `cubemx new <MCU> <NAME> <PATH> [-t TOOLCHAIN]` - makes the project + .ioc.
2. **Discover** (when unsure of a string): `cubemx modes <MCU> <PERIPH>`,
   `cubemx params <MCU> <PERIPH>` (parameter names + allowed values), `cubemx functions <MCU> <PIN>`.
3. **Configure**: `cubemx configure <IOC> "<cmd>" "<cmd>"...` - or `-f file` for many commands.
   Batch related `set ...` commands into ONE call (each invocation boots CubeMX, ~7s).
4. **Verify** (never skip): `cubemx pinout <IOC>` - confirm every requested signal is present
   and no two peripherals share a pin. `cubemx read <IOC>` - confirm parameters/tasks. If a
   signal is missing or two pins collide, relocate with `set pin` and re-verify.
5. **Report**: a pin->signal table and an explicit PASSED / FAILED. Never claim success unverified.
6. Generate code only if asked: `cubemx generate <IOC> --timeout 900` (first run downloads the
   family firmware package - large).

Check the exit code: `0` ok, `1` CubeMX reported KO / timed out, `2` usage/setup error.

## Console commands used inside `configure`

- `set mode <Periph> <Mode>` - enable a peripheral; CubeMX auto-assigns pins. **Quote
  multi-word modes**: `set mode TIM3 "PWM Generation CH1"`, `set mode SPI1 "Full-Duplex Master"`.
  A missing quote gives `KO`. Discover exact names with `cubemx modes`.
- `set ip parameters <ip> <param> <value>` - set a parameter (e.g. `USART2 BaudRate 57600`,
  `USART2 Parity PARITY_EVEN`). CubeMX does **not** validate values - a wrong string silently
  produces broken code. Always get the correct value from `cubemx params <MCU> <ip>`.
- `set pin <pin> <signal>` - map/relocate a signal (e.g. `set pin PD5 USART2_TX`).
- `set gpio parameters <pin> <param> <value>` - `GPIO_Label`, `GPIO_PuPd GPIO_PULLUP|GPIO_PULLDOWN`,
  `GPIO_Speed`, `PinState`.
- `clock resolution` - resolve the clock tree after RCC/frequency changes.
- **FreeRTOS**: `set mode FREERTOS CMSIS_V2`; tasks via
  `set ip parameters FREERTOS Tasks01 name,priority,stackWords,entryFn,Default,NULL,Dynamic,NULL,NULL`
  (`;`-separate multiple tasks in one value).
- **USB device**: `set mode USB_OTG_FS Device_Only` THEN `set mode USB_DEVICE CDC_FS`
  (HID_FS / MSC_FS / DFU_FS follow the same pattern).

## Gotchas

- **STM32H7 hangs** in headless mode (a power-supply dialog CubeMX can't show). Use
  F4/F7/G4/L4/G0. Not a tool bug - it's CubeMX.
- **Defaults are omitted** from the saved .ioc (e.g. `BaudRate 115200` is the default, so it
  won't appear). That's expected - the generated code still uses it. Verify non-default values
  in the .ioc; confirm defaults with `cubemx params` / in-session, not by .ioc presence.
- **Pin collisions**: enabling several peripherals creates pin pressure (e.g. USART TX vs
  Ethernet, SPI vs a timer). CubeMX often auto-relocates; ALWAYS check the pinout export and
  fix leftovers with `set pin`.

## Example - a project with several peripherals

```
cubemx new STM32F429ZITx SmartNode C:\work\SmartNode -t EWARM
cubemx modes STM32F429ZITx SPI1        # -> "Full-Duplex Master"
# one configure call, commands in a file to avoid shell quoting:
#   set mode ETH RMII
#   set mode FREERTOS CMSIS_V2
#   set ip parameters FREERTOS Tasks01 netTask,24,1024,StartNetTask,Default,NULL,Dynamic,NULL,NULL
#   set mode USART2 Asynchronous
#   set mode SPI1 "Full-Duplex Master"
#   set mode I2C1 I2C
#   clock resolution
cubemx configure C:\work\SmartNode\SmartNode.ioc -f cmds.txt
cubemx pinout C:\work\SmartNode\SmartNode.ioc     # verify: every signal present, no dupes
cubemx read   C:\work\SmartNode\SmartNode.ioc     # verify tasks/params
```
