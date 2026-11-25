#!/usr/bin/env bash
# Proves the .cube format end to end: extract, apply, and a real git merge of two branches
# that a .ioc cannot merge. Needs CUBEMX_HOME (or --cubemx-home) and a built cubemx.jar.
#
#   CUBEMX_HOME=/path/to/STM32CubeMX bash demo-cube-merge.sh
#
# Takes a few minutes: CubeMX boots about five times, ~7s each.
set -u

REPO="$(cd "$(dirname "$0")" && pwd)"
JAR="$REPO/cubemx-cli/target/cubemx.jar"
HOME_ARG="${CUBEMX_HOME:-}"
MCU="STM32F407VGTx"
# A Windows-form path (C:/...). Git Bash rewrites a lone /tmp/... argument into the Windows
# path but leaves one embedded in "project path /tmp/..." alone, so the two halves of this
# script would otherwise resolve to two different directories.
WORK="$(cd "$(mktemp -d)" && pwd -W)"
FAILED=0

cube() { java -jar "$JAR" --cubemx-home "$HOME_ARG" "$@"; }
step() { printf '\n\033[1m== %s\033[0m\n' "$1"; }
pass() { printf '   \033[32mPASS\033[0m %s\n' "$1"; }
fail() { printf '   \033[31mFAIL\033[0m %s\n' "$1"; FAILED=1; }
check() { if [ "$1" = "0" ]; then pass "$2"; else fail "$2"; fi; }

[ -f "$JAR" ] || { echo "no jar at $JAR - run: mvn install"; exit 2; }
[ -n "$HOME_ARG" ] || { echo "set CUBEMX_HOME to your STM32CubeMX install directory"; exit 2; }
[ -f "$HOME_ARG/STM32CubeMX.exe" ] || { echo "no STM32CubeMX.exe under $HOME_ARG"; exit 2; }
echo "work dir: $WORK"

step "1/6  self-checks (no CubeMX, instant)"
java -cp "$JAR" io.visionpilot.cubemx.IocSpec >/dev/null 2>&1; check $? "IocSpec: format, round trip, merge semantics"
java -cp "$JAR" io.visionpilot.cubemx.CubeMx  >/dev/null 2>&1; check $? "CubeMx: relative paths are made absolute"

step "2/6  build a project (CubeMX)"
cube script "load $MCU" "project name demo" "project path $WORK" "project toolchain STM32CubeIDE" \
  "set mode USART2 Asynchronous" "set ip parameters USART2 BaudRate 57600" \
  "set mode I2C1 I2C" "set pin PD13 GPIO_Output" \
  "set gpio parameters PD13 GPIO_Label LED_STATUS" \
  "config saveas $WORK/demo.ioc" --timeout 300 >"$WORK/log1" 2>&1
[ -f "$WORK/demo.ioc" ]; check $? "created demo.ioc"
[ -f "$WORK/demo.ioc" ] || { echo "   CubeMX log:"; sed "s/^/   | /" "$WORK/log1" | tail -15; exit 1; }

step "3/6  extract, apply, and confirm a fixed point"
cube extract "$WORK/demo.ioc" >/dev/null; check $? "extract wrote demo.cube"
grep -q "Mcu.Pins+=PD13" "$WORK/demo.cube"; check $? ".cube holds pins as an unordered set"
grep -qE "^Mcu.Pin[0-9]+=" "$WORK/demo.cube"; [ $? -ne 0 ]; check $? ".cube holds no pin indices"
grep -q "MxCube.Version" "$WORK/demo.cube"; [ $? -ne 0 ]; check $? ".cube holds no CubeMX version stamp"

cp "$WORK/demo.cube" "$WORK/fp.cube"
cube apply "$WORK/fp.cube" >/dev/null 2>&1
cube extract "$WORK/fp.ioc" -o "$WORK/fp2.cube" >/dev/null
grep -v ProjectName "$WORK/fp.cube" > "$WORK/a.txt"; grep -v ProjectName "$WORK/fp2.cube" > "$WORK/b.txt"
diff -q "$WORK/a.txt" "$WORK/b.txt" >/dev/null; check $? "apply(extract(x)) is a fixed point"

step "4/6  two branches add different peripherals (CubeMX)"
cp "$WORK/fp.ioc" "$WORK/spi.ioc"; cp "$WORK/fp.ioc" "$WORK/uart.ioc"
cube script "config load $WORK/spi.ioc"  "set mode SPI1 \"Full-Duplex Master\"" "config saveas $WORK/spi.ioc" \
            "config load $WORK/uart.ioc" "set mode USART3 Asynchronous"         "config saveas $WORK/uart.ioc" \
            --timeout 400 >"$WORK/log2" 2>&1
cube extract "$WORK/spi.ioc"  >/dev/null
cube extract "$WORK/uart.ioc" >/dev/null
grep -q "SPI1" "$WORK/spi.cube"; check $? "branch one added SPI1"
grep -q "USART3" "$WORK/uart.cube"; check $? "branch two added USART3"
grep -q "SPI1" "$WORK/spi.cube" || { echo "   CubeMX log:"; sed "s/^/   | /" "$WORK/log2" | tail -15; exit 1; }
echo "   .ioc  lines changed by adding SPI1: $(diff "$WORK/fp.ioc"  "$WORK/spi.ioc"  | grep -cE '^[<>]')"
echo "   .cube lines changed by adding SPI1: $(diff "$WORK/fp.cube" "$WORK/spi.cube" | grep -cE '^[<>]')"

step "5/6  git merge, both formats, same history"
G="$WORK/repo"; mkdir -p "$G"; cd "$G" || exit 1
git init -q .
git config user.email demo@example.com; git config user.name demo
git config merge.cube.name "STM32 .cube set-aware merge"
git config merge.cube.driver "java -jar $JAR merge %O %A %B"
echo "*.cube merge=cube" > .gitattributes
# the same project name on both branches, as any real repo would have
for f in fp spi uart; do sed -i "s/^ProjectManager.ProjectName=.*/ProjectManager.ProjectName=demo/" "$WORK/$f.cube"; done
cp "$WORK/fp.cube" board.cube; cp "$WORK/fp.ioc" board.ioc
git add -A; git commit -qm base
BASE_BRANCH="$(git rev-parse --abbrev-ref HEAD)"
git checkout -q -b feat-spi
cp "$WORK/spi.cube" board.cube; cp "$WORK/spi.ioc" board.ioc; git commit -qam "add SPI1"
git checkout -q -b feat-uart "$BASE_BRANCH"
cp "$WORK/uart.cube" board.cube; cp "$WORK/uart.ioc" board.ioc; git commit -qam "add USART3"
git checkout -q feat-spi
git merge feat-uart >"$WORK/merge.log" 2>&1
CUBE_CONFLICTS=$(grep -c '^<<<<<<<' board.cube)
IOC_CONFLICTS=$(grep -c '^<<<<<<<' board.ioc)
echo "   board.cube conflicts: $CUBE_CONFLICTS"
echo "   board.ioc  conflicts: $IOC_CONFLICTS"
[ "$CUBE_CONFLICTS" -eq 0 ]; check $? ".cube merged with no conflict"
[ "$IOC_CONFLICTS" -gt 0 ]; check $? ".ioc conflicted, which is the status quo"

step "6/6  the merged file is a real project (CubeMX)"
rm -f board.ioc
cube apply board.cube >/dev/null 2>&1
cube pinout board.ioc 2>/dev/null | grep -E '^"' > "$WORK/pins.csv"
for sig in SPI1_SCK SPI1_MOSI SPI1_MISO USART3_TX USART3_RX USART2_TX I2C1_SCL LED_STATUS; do
  grep -q "$sig" "$WORK/pins.csv"; check $? "pinout has $sig"
done

printf '\n'
if [ "$FAILED" = "0" ]; then printf '\033[32mALL CHECKS PASSED\033[0m  artifacts in %s\n' "$WORK"
else printf '\033[31mSOME CHECKS FAILED\033[0m  artifacts in %s\n' "$WORK"; fi
exit "$FAILED"
