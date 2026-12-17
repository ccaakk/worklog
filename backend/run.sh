#!/usr/bin/env bash
# Starts the local Java backend on 127.0.0.1:${WORKLOG_PORT:-8787}.
set -euo pipefail
cd "$(dirname "$0")"

java_major() {
  "$1/bin/java" -version 2>&1 | sed -n 's/.*version "\([0-9][0-9]*\).*/\1/p' | head -n 1
}

if [ -z "${JAVA_HOME:-}" ] || [ "$(java_major "$JAVA_HOME" || true)" != "21" ]; then
  for candidate in "$HOME/.jdks/ms-21.0.12.1" "/c/Program Files/Java/jdk-21" "/usr/lib/jvm/java-21-openjdk-amd64"; do
    if [ -x "$candidate/bin/java" ] && [ "$(java_major "$candidate")" = "21" ]; then
      export JAVA_HOME="$candidate"
      break
    fi
  done
fi

if [ -z "${JAVA_HOME:-}" ] || [ "$(java_major "$JAVA_HOME" || true)" != "21" ]; then
  echo "需要 Java 21：请把 JAVA_HOME 设为 JDK 21 的目录（例如 $HOME/.jdks/ms-21.0.12.1）。" >&2
  exit 1
fi
echo "使用 JAVA_HOME=$JAVA_HOME"
exec ./mvnw -q spring-boot:run
