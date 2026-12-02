#!/usr/bin/env bash
# Runs a fixed prompt through the Den app on each phone on adb and compares the decode speed with the phone's recipe.
#
#   scripts/phone-check.sh [--install] [--model qwen3-0.6b] [--post <issue>] [serial ...]
#
# --install  installs the release APKs of the Den app and the test app first (./gradlew assembleRelease).
# --post N   adds the table as a comment on issue N (gh must be logged in).
# A phone that is locked is skipped: the script never unlocks one; a run stops when another app comes to the front. Power saving and stay-awake are set for the run and
# restored after it. A path more than 30% slower than its recipe is marked "slow"; the script then exits with 1.
set -uo pipefail

ADB=${ADB:-adb}
MODEL=qwen3-0.6b
INSTALL=0
POST=
SERIALS=()
while [ $# -gt 0 ]; do
  case $1 in
    --install) INSTALL=1 ;;
    --model) MODEL=$2; shift ;;
    --post) POST=$2; shift ;;
    -h|--help) sed -n '2,9p' "$0"; exit 0 ;;
    *) SERIALS+=("$1") ;;
  esac
  shift
done
[ ${#SERIALS[@]} -gt 0 ] || mapfile -t SERIALS < <("$ADB" devices | awk 'NR > 1 && $2 == "device" { print $1 }')
[ ${#SERIALS[@]} -gt 0 ] || { echo "no phone on adb" >&2; exit 2; }

ROOT=$(cd "$(dirname "$0")/.." && pwd)
PROMPT="Explain in two sentences why foxes live in dens. /no_think"
RUNS=3
TIMEOUT=900

median() { sort -n | awk '{ a[NR] = $1 } END { if (NR) print (NR % 2 ? a[(NR + 1) / 2] : (a[NR / 2] + a[NR / 2 + 1]) / 2) }'; }

check() {
  local s=$1 a=("$ADB" -s "$1")
  local name; name=$("${a[@]}" shell getprop ro.product.model | tr -d '\r')
  if "${a[@]}" shell dumpsys window | grep -q "isKeyguardShowing=true"; then
    echo "| $name | | | | | locked, skipped |"
    return 0
  fi
  if [ $INSTALL = 1 ]; then
    "${a[@]}" install -r --user 0 "$ROOT/apps/den/build/outputs/apk/release/den-release.apk" > /dev/null &&
      "${a[@]}" install -r --user 0 "$ROOT/apps/testapp/build/outputs/apk/release/testapp-release.apk" > /dev/null ||
      { echo "| $name | | | | | install failed |"; return 0; }
  fi
  local stay low
  stay=$("${a[@]}" shell settings get global stay_on_while_plugged_in | tr -d '\r')
  low=$("${a[@]}" shell settings get global low_power | tr -d '\r')
  "${a[@]}" shell "settings put global stay_on_while_plugged_in 7; settings put global low_power 0; input keyevent KEYCODE_WAKEUP; cmd statusbar collapse"
  "${a[@]}" shell am force-stop --user 0 ai.fanak.den.testapp
  "${a[@]}" logcat -c
  "${a[@]}" shell am start --user 0 -n ai.fanak.den.testapp/.MainActivity --es model "$MODEL" --es mode connected \
    --ez autorun true --ei repeat $RUNS --es prompt "'$PROMPT'" > /dev/null
  local log t=0
  while :; do
    sleep 10; t=$((t + 10))
    log=$("${a[@]}" logcat -d -s DenTest:I DenService:I)
    [ "$(grep -c "tok/s |" <<< "$log")" -ge $RUNS ] && break
    grep -qE "DenTest *: error:|waiting for Wi-Fi" <<< "$log" && break
    # Someone opened another app: the phone is theirs, the run stops.
    "${a[@]}" shell dumpsys window | grep mCurrentFocus | grep -q ai.fanak.den.testapp || { log+=$'\nin use'; break; }
    [ $t -ge $TIMEOUT ] && { log+=$'\ntimed out'; break; }
  done
  "${a[@]}" shell am force-stop --user 0 ai.fanak.den.testapp
  "${a[@]}" shell "settings put global stay_on_while_plugged_in $stay; settings put global low_power $low"
  grep -q "^in use$" <<< "$log" || "${a[@]}" shell input keyevent KEYCODE_HOME

  local soc path decode recipe status
  soc=$(grep -m1 -oE "DenTest *: [A-Za-z0-9-]+ \(" <<< "$log" | sed -E 's/.*: (.*) \(/\1/')
  path=$(grep -m1 -oE "using [a-z0-9]+ [A-Z]+ [a-z0-9_]+" <<< "$log" | cut -d' ' -f2-)
  decode=$(grep -oE "output [0-9]+ tok, [0-9.]+ tok/s" <<< "$log" | awk '{ print $4 }' | median)
  recipe=$(grep -m1 -oE "recipe .*: decode [0-9.]+" <<< "$log" | awk '{ print $NF }')
  if [ -z "$decode" ] && grep -q "^in use$" <<< "$log"; then
    status="in use, stopped"
  elif [ -z "$decode" ] && grep -q "waiting for Wi-Fi" <<< "$log"; then
    status="model not on the phone, no Wi-Fi"
  elif [ -z "$decode" ]; then
    status="no reply: $(grep -m1 -oE "(error|failed): .*|timed out" <<< "$log" | cut -c1-120)"
  elif [ -z "$recipe" ]; then
    status="no recipe for this path"
  elif awk -v d="$decode" -v r="$recipe" 'BEGIN { exit !(d < 0.7 * r) }'; then
    status="slow"
  else
    status="ok"
  fi
  echo "| $name | ${soc:-?} | ${path:-?} | ${decode:-} | ${recipe:-} | $status |"
}

table="Phone check, $(date -u +%Y-%m-%d) UTC, $MODEL, $RUNS runs (median decode, tok/s), Den $(git -C "$ROOT" rev-parse --short HEAD)

| Phone | SoC | Path | Decode | Recipe | Status |
|---|---|---|---|---|---|"
for s in "${SERIALS[@]}"; do
  table+=$'\n'$(check "$s")
done
echo "$table"
[ -n "$POST" ] && gh issue comment "$POST" --repo fanakai/den --body "$table" > /dev/null
! grep -qE "\| (slow|no reply.*|install failed) \|$" <<< "$table"
