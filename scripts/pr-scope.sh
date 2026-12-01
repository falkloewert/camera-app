#!/usr/bin/env bash
# Echtheits-Check: liest geänderte Dateipfade (eine pro Zeile) von stdin und
# gibt einen Markdown-Kommentar aus, der Prüf-Dateien (Tests, CI, Build,
# Prüf-Skripte, Prüfgrenzen) getrennt vom Produktionscode zeigt.
# Blockiert nichts, macht nur sichtbar, ob ein PR seine eigenen Checks ändert.
# ponytail: reine Pfad-Einteilung, Rust-Unit-Tests in `src/*.rs` (#[cfg(test)])
# zählen als Produktionscode; nachbessern, falls dort Tests aufgeweicht werden.
set -euo pipefail

prod=() docs=() verif=()
while IFS= read -r f; do
  [ -n "$f" ] || continue
  case "$f" in
    .github/*|scripts/*|*/src/test/*|*/src/androidTest/*|rust/*/tests/*|rust/tests/*|rust/*/benches/*|\
    *build.gradle|*build.gradle.kts|settings.gradle*|gradle.properties|gradle/*|gradlew|gradlew.bat|\
    *lint.xml|*lint-baseline.xml|rust/*/Cargo.toml|rust/Cargo.toml|rust/*clippy.toml|docker/*|\
    .agents/skills/test-camera-app.md|docs/testing-boundaries.md)
      verif+=("$f") ;;
    *.md|docs/*)
      docs+=("$f") ;;
    *)
      prod+=("$f") ;;
  esac
done

list() {
  local max=40 i=0
  for f in "$@"; do
    i=$((i + 1))
    if [ "$i" -gt "$max" ]; then echo "- … und $(($# - max)) weitere"; break; fi
    echo "- \`$f\`"
  done
}

echo "<!-- pr-scope -->"
echo "## Echtheits-Check"
if [ "${#verif[@]}" -gt 0 ]; then
  echo "⚠️ Dieser PR ändert **${#verif[@]} Prüf-Datei(en)**. Beim Review prüfen, ob Tests oder Checks gelockert wurden, um grün zu werden."
else
  echo "✅ Keine Prüf-Datei geändert."
fi
echo
echo "### Produktionscode (${#prod[@]})"
[ "${#prod[@]}" -gt 0 ] && list "${prod[@]}" || echo "_keiner_"
if [ "${#docs[@]}" -gt 0 ]; then
  echo
  echo "### Doku (${#docs[@]})"
  list "${docs[@]}"
fi
echo
echo "### Prüf-Dateien (${#verif[@]})"
echo "_Tests, CI-Workflows, Build- und Prüf-Skripte, Lint, Prüfgrenzen_"
[ "${#verif[@]}" -gt 0 ] && list "${verif[@]}" || echo "_keine_"
