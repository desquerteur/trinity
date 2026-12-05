#!/usr/bin/env bash
# usage: build-app.sh <gradle tasks...>   (log: build/gradle.log)
cd "$(dirname "$0")"
mkdir -p build
export ANDROID_HOME=/c/Users/norie/AppData/Local/Android/Sdk
echo "START $(date) $*" > build/gradle.log
./gradlew --no-daemon --console=plain "$@" >> build/gradle.log 2>&1
echo "EXIT=$? $(date)" >> build/gradle.log
