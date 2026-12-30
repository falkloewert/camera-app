#!/usr/bin/env bash
# Baut einen gepushten Branch auf dem Zorin-PC (nie Gradle auf docker01).
# Aufruf von docker01: scripts/pc-check.sh <branch> [gradle-tasks...]
# Läufe mehrerer Agenten werden per flock nacheinander ausgeführt (RAM).
set -euo pipefail

BRANCH="${1:?Branch angeben}"; shift
SAFE="${BRANCH//\//-}"

if command -v pc-build-run >/dev/null 2>&1; then
  RUN=(pc-build-run --)
else
  RUN=(ssh pc)
fi

"${RUN[@]}" bash -s -- "$BRANCH" "$SAFE" "$@" <<'EOF'
set -euo pipefail
BRANCH="$1"; SAFE="$2"; shift 2
export ANDROID_HOME="$HOME/Android/Sdk"
export JAVA_TOOL_OPTIONS="-Duser.language=en -Duser.country=US"  # wie CI/Docker, sonst scheitern Locale-Tests
export PATH="$HOME/.cargo/bin:$PATH"  # nicht-interaktive Shell, check-rust.sh braucht cargo
WT="$HOME/camera-app-wt/$SAFE"
# Eigene Ref statt FETCH_HEAD: die teilen sich alle Läufe, parallel käme der Stand eines anderen Branches heraus.
git -C "$HOME/camera-app" fetch -q https://github.com/falkloewert/camera-app.git "+$BRANCH:refs/pc/$SAFE"
SHA=$(git -C "$HOME/camera-app" rev-parse "refs/pc/$SAFE")
if [[ -d "$WT" ]]; then
  git -C "$WT" checkout -q --detach "$SHA"
else
  mkdir -p "$HOME/camera-app-wt"
  git -C "$HOME/camera-app" worktree add -q --detach "$WT" "$SHA"
  cp "$HOME/camera-app/local.properties" "$WT/" 2>/dev/null || true
fi
cd "$WT"
echo "== $BRANCH @ $(git rev-parse --short HEAD), warte auf Build-Lock ..."
exec flock /tmp/camera-app-gradle.lock nice -n 10 ./scripts/check.sh --local "$@"
EOF
