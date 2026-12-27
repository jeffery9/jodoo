#!/usr/bin/env bash
# Static verification for a jodoo Odoo-style addon package (bash 3.2 compatible).
# This is a deterministic helper, not a substitute for ./run-tests.sh.
set -euo pipefail

if [ "$#" -ne 1 ]; then
  echo "usage: verify_addon.sh <addon-name|addons/<name>>" >&2
  exit 2
fi

RAW="$1"
NAME="$(basename "$RAW")"
DIR="$RAW"
if [ ! -d "$DIR" ]; then
  DIR="addons/$NAME"
fi
if [ ! -d "$DIR" ]; then
  echo "FAIL: addon directory not found: $RAW" >&2
  exit 1
fi

PASS=0
FAIL=0
ok()   { PASS=$((PASS + 1)); }
bad()  { FAIL=$((FAIL + 1)); echo "FAIL: $*" >&2; }

manifest="$DIR/manifest.toml"
if [ ! -f "$manifest" ]; then
  echo "FAIL: missing $manifest" >&2
  exit 1
fi
ok

KV_FILE="$(mktemp)"
trap 'rm -f "$KV_FILE"' EXIT

emit_kv() {
  local key="$1" value="$2"
  if awk -F= -v k="$key" '$1 == k { found++ } END { exit !(found > 0) }' "$KV_FILE"; then
    bad "duplicate manifest key: $key"
  fi
  printf '%s=%s\n' "$key" "$value" >> "$KV_FILE"
}

SECTION=""
IN_ARRAY=0
ARRAY_KEY=""
ARRAY_VAL=""
while IFS= read -r line || [ -n "$line" ]; do
  line="${line%%#*}"
  line="${line#"${line%%[![:space:]]*}"}"
  line="${line%"${line##*[![:space:]]}"}"
  [ -z "$line" ] && continue
  if [ "$IN_ARRAY" -eq 1 ]; then
    ARRAY_VAL="$ARRAY_VAL $line"
    if [ "$line" = "]" ]; then
      emit_kv "$ARRAY_KEY" "$ARRAY_VAL"
      IN_ARRAY=0
      ARRAY_KEY=""
      ARRAY_VAL=""
    fi
    continue
  fi
  if [[ "$line" =~ ^\[([A-Za-z0-9_.-]+)\]$ ]]; then
    SECTION="${BASH_REMATCH[1]}"
    continue
  fi
  if [[ "$line" =~ ^\"?([A-Za-z0-9_][A-Za-z0-9_.-]*)\"?[[:space:]]*=[[:space:]]*(.*)$ ]]; then
    key="${BASH_REMATCH[1]}"
    value="${BASH_REMATCH[2]}"
    if [ -n "$SECTION" ]; then key="$SECTION.$key"; fi
    if [ "${value:0:1}" = "[" ] && [ "${value: -1}" != "]" ]; then
      IN_ARRAY=1
      ARRAY_KEY="$key"
      ARRAY_VAL="$value"
    else
      emit_kv "$key" "$value"
    fi
  else
    bad "unsupported manifest line: $line"
  fi
done < "$manifest"
if [ "$IN_ARRAY" -eq 1 ]; then
  bad "unterminated manifest array: $ARRAY_KEY"
fi

kv() {
  awk -F= -v k="$1" '$1 == k { sub(/^[^=]*=/, ""); print; exit }' "$KV_FILE"
}
has_key() {
  awk -F= -v k="$1" '$1 == k { found++ } END { exit !(found > 0) }' "$KV_FILE"
}

for key in name version; do
  if has_key "$key"; then ok; else bad "manifest missing required key: $key"; fi
done
if [ "$(kv name)" != "\"$NAME\"" ]; then
  bad "manifest name must equal directory name: $(kv name) vs $NAME"
else
  ok
fi
if has_key auto_install; then ok; else bad "manifest should set auto_install explicitly (false for opt-in)"; fi

# No Python sources anywhere in the addon.
if find "$DIR" -name '*.py' -print -quit | grep -q .; then
  bad "Python files are forbidden in jodoo addons"
else
  ok
fi

# Validate declared paths and compiled code classes.
parse_list() {
  local raw="${1:-[]}"
  raw="${raw#[}"
  raw="${raw%]}"
  echo "$raw" | tr ',' '\n' | sed -E 's/^[[:space:]]*//; s/[[:space:]]*$//; s/^"//; s/"$//' | grep -v '^$' || true
}

for group in data demo assets.css assets.js; do
  for rel in $(parse_list "$(kv "$group")"); do
    if [ -f "$DIR/$rel" ]; then ok; else bad "missing $group file: $rel"; fi
  done
done

# [assets] bundle declarations: every plain path entry must exist (globs must match).
while IFS='=' read -r asset_key asset_val; do
  case "$asset_key" in assets.*) ;; *) continue ;; esac
  for rel in $(parse_list "$asset_val"); do
    case "$rel" in
      */*|*.css|*.js|*.xml|*.scss) ;;
      *) continue ;;
    esac
    case "$rel" in
      *'*'*)
        if find "$DIR" -path "$DIR/$rel" -type f -print -quit | grep -q .; then
          ok
        else
          bad "missing assets file: $rel"
        fi
        ;;
      *)
        if [ -f "$DIR/$rel" ]; then ok; else bad "missing assets file: $rel"; fi
        ;;
    esac
  done
done < "$KV_FILE"

# Addon-owned test declarations: [tests] java / js / features.
for spec in "tests.java:tests/java/:.java" "tests.js:tests/js/:.test.js" "tests.features:tests/features/:.feature"; do
  group="${spec%%:*}"
  rest="${spec#*:}"
  prefix="${rest%%:*}"
  suffix="${rest#*:}"
  for rel in $(parse_list "$(kv "$group")"); do
    case "$rel" in
      "$prefix"*"$suffix") ;;
      *) bad "invalid $group path: $rel"; continue ;;
    esac
    case "$rel" in
      *..*|*//*|*\\*) bad "invalid $group path: $rel"; continue ;;
    esac
    if [ -f "$DIR/$rel" ]; then ok; else bad "missing $group file: $rel"; fi
  done
done

for cls in $(parse_list "$(kv code)"); do
  short="${cls##*.}"
  found="$(find "$DIR" -name "$short.java" -print -quit)"
  if [ -z "$found" ]; then
    bad "no Java source for manifest code class: $cls"
    continue
  fi
  ok
  if grep -q "public .*class $short" "$found" && grep -q "implements AddonCode" "$found"; then
    ok
  else
    bad "$found must declare a public AddonCode class $short"
  fi
  if grep -q '"'"$NAME"'"' "$found"; then
    ok
  else
    bad "$found must return \"$NAME\" from addon()"
  fi
done

# XML well-formedness.
if command -v xmllint >/dev/null 2>&1; then
  while IFS= read -r -d '' xml; do
    if xmllint --noout "$xml" >/dev/null 2>&1; then ok; else bad "malformed XML: $xml"; fi
  done < <(find "$DIR" -name '*.xml' -print0)
else
  echo "WARN: xmllint unavailable; XML well-formedness not checked" >&2
fi

# ACL CSV contract.
csv="$DIR/security/ir.model.access.csv"
if [ -f "$csv" ]; then
  if head -c 3 "$csv" | od -An -tx1 | tr -d ' \n' | grep -q '^efbbbf$'; then
    echo "WARN: $csv has UTF-8 BOM (AddonPackage strips it)" >&2
    first="$(tail -c +4 "$csv" | head -n 1)"
  else
    first="$(head -n 1 "$csv")"
  fi
  if printf '%s' "$first" | grep -q '^id,'; then ok; else bad "ACL CSV must start with id,"; fi
fi

# CSP-safe browser assets.
while IFS= read -r -d '' js; do
  if grep -Eq 'https?://|eval\(|new Function' "$js"; then
    bad "unsafe external URL or dynamic evaluation in $js"
  else
    ok
  fi
  if command -v node >/dev/null 2>&1; then
    if node --check "$js" >/dev/null 2>&1; then ok; else bad "JS syntax error: $js"; fi
  fi
done < <(find "$DIR" -name '*.js' -print0)

echo "verify_addon $NAME: $PASS PASS / $FAIL FAIL"
[ "$FAIL" -eq 0 ]
