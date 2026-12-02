#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
LIB_DIR="$ROOT_DIR/lib"
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

mkdir -p "$LIB_DIR/jameica" "$LIB_DIR/hibiscus"

if [ ! -f "$LIB_DIR/playwright-stealth-4j.jar" ]; then
  if [ -f "$ROOT_DIR/../SyncusGnampfus/lib/playwright-stealth-4j.jar" ]; then
    cp "$ROOT_DIR/../SyncusGnampfus/lib/playwright-stealth-4j.jar" "$LIB_DIR/playwright-stealth-4j.jar"
  else
    echo "Lade playwright-stealth-4j.jar aus SyncusGnampfus..."
    curl -fSL "https://github.com/gnampf1/SyncusGnampfus/raw/main/lib/playwright-stealth-4j.jar" -o "$LIB_DIR/playwright-stealth-4j.jar"
  fi
fi

if [ ! -f "$LIB_DIR/jameica/jameica.jar" ]; then
  echo "Lade Jameica Compile-Jars von willuhn.de..."
  curl -fSL "https://www.willuhn.de/products/jameica/releases/current/jameica/jameica-linux64.zip" -o "$TMP_DIR/jameica.zip"
  unzip -q "$TMP_DIR/jameica.zip" -d "$TMP_DIR/jameica"
  cp "$TMP_DIR/jameica/jameica/jameica.jar" "$LIB_DIR/jameica/"
  cp "$TMP_DIR/jameica/jameica/lib/de_willuhn_util/de_willuhn_util.jar" "$LIB_DIR/jameica/"
  cp "$TMP_DIR/jameica/jameica/lib/de_willuhn_ds/de_willuhn_ds.jar" "$LIB_DIR/jameica/"
fi

echo "Lade Hibiscus Compile-Jars von willuhn.de..."
curl -fSL "https://www.willuhn.de/products/hibiscus/releases/current/hibiscus.zip" -o "$TMP_DIR/hibiscus.zip"
unzip -q "$TMP_DIR/hibiscus.zip" -d "$TMP_DIR/hibiscus"
cp "$TMP_DIR/hibiscus/hibiscus/hibiscus.jar" "$LIB_DIR/hibiscus/"

echo "Fertig! Compile-Dependencies liegen unter $LIB_DIR"
