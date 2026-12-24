#!/bin/sh
# Gradle wrapper launcher. If gradle-wrapper.jar is missing, generate it once
# with a locally installed Gradle:  gradle wrapper
APP_HOME=$(cd "$(dirname "$0")" && pwd)
if [ -f "$APP_HOME/gradle/wrapper/gradle-wrapper.jar" ]; then
  exec java -jar "$APP_HOME/gradle/wrapper/gradle-wrapper.jar" "$@"
elif command -v gradle >/dev/null 2>&1; then
  exec gradle "$@"
else
  echo "gradle-wrapper.jar missing. Install Gradle once and run: gradle wrapper" >&2
  exit 1
fi
