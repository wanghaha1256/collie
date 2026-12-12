#!/bin/sh
set -eu
umask 077
cd "$(dirname "$0")/.."
tools="$HOME/.local/toolchains"
export JAVA_HOME="${PLUS_JDK:-$tools/jdk}"
export ANDROID_HOME="${PLUS_ANDROID_SDK:-$tools/android-sdk}"
export PATH="$tools/go/bin:$JAVA_HOME/bin:/usr/local/bin:/opt/homebrew/bin:/usr/bin:/bin:/usr/sbin:/sbin"
unset COLLIE_URL COLLIE_TOKEN COLLIE_HOME COLLIE_LIVE_FALLBACK_PROBE HERDR_SOCKET_PATH HERDR_PANE_ID HERDR_ENV HERDR_BIN_PATH HERDR_TAB_ID HERDR_WORKSPACE_ID
for tool in git python3 node java go; do
    command -v "$tool" >/dev/null || { echo "Missing tool: $tool" >&2; exit 1; }
done
test -x "$JAVA_HOME/bin/java" && test -f "$ANDROID_HOME/platforms/android-35/android.jar" || {
    echo 'Set PLUS_JDK and PLUS_ANDROID_SDK to the local JDK and API 35 SDK.' >&2
    exit 1
}
exec python3 -B scripts/plus-sync.py "$@"
