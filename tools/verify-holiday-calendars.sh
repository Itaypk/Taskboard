#!/usr/bin/env bash
#
# Checks the public holiday calendar catalog (src/main/resources/calendar/holiday-regions.properties,
# GitHub issue #413) against Google: every entry must answer 200 with at least one event, and no two
# entries may resolve to the same calendar. Google's calendar names aren't region codes and some
# collide ("sa" is South Africa, not Saudi Arabia), so the script prints each calendar's own name
# next to its region code for a human to read through.
#
# Not part of the build: the tests stay offline. Run it by hand after editing the catalog, or when
# planning stops showing holidays for a region.
#
# Usage: tools/verify-holiday-calendars.sh
set -euo pipefail

CATALOG="$(cd "$(dirname "$0")/.." && pwd)/src/main/resources/calendar/holiday-regions.properties"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

check() {
  local code=$1 name=$2 file="$WORK/$1.ics" status events calname
  status=$(curl -s --max-time 30 -o "$file" -w '%{http_code}' \
    "https://calendar.google.com/calendar/ical/en.${name}.official%23holiday%40group.v.calendar.google.com/public/basic.ics" || echo 000)
  events=$(grep -c '^BEGIN:VEVENT' "$file" 2>/dev/null || true)
  calname=$(grep -m1 '^X-WR-CALNAME:' "$file" 2>/dev/null | tr -d '\r' | sed 's/^X-WR-CALNAME:Holidays in //' || true)
  printf '%s\t%s\t%s\t%s\t%s\n' "$code" "$name" "$status" "${events:-0}" "$calname"
}
export -f check
export WORK

grep -v '^#' "$CATALOG" | grep '=' | tr '=' ' ' \
  | xargs -P 8 -n 2 bash -c 'check "$0" "$1"' | sort > "$WORK/results.tsv"

cat "$WORK/results.tsv"

failed=$(awk -F'\t' '$3 != 200 || $4 == 0' "$WORK/results.tsv")
duplicates=$(cut -f5 "$WORK/results.tsv" | sort | uniq -d)
if [[ -n "$failed" ]]; then
  echo; echo "Unreachable or empty:"; echo "$failed"
fi
if [[ -n "$duplicates" ]]; then
  echo; echo "Several regions resolve to the same calendar:"; echo "$duplicates"
fi
[[ -z "$failed" && -z "$duplicates" ]] && echo && echo "All $(wc -l < "$WORK/results.tsv") calendars answered, no duplicates."
[[ -z "$failed" && -z "$duplicates" ]]
