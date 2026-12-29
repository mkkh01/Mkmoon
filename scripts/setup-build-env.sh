#!/usr/bin/env bash
# Provisions JDK 21 + Android SDK 36 + Gradle for building this project on a clean Linux box.
# Usage:  bash scripts/setup-build-env.sh [target-dir]
set -euo pipefail

TARGET="${1:-/var/tmp/tools}"
mkdir -p "$TARGET"
cd "$TARGET"

echo "==> downloading JDK 21, Android cmdline-tools, Gradle 8.14.9"
curl -sL -o jdk21.tar.gz "https://api.adoptium.net/v3/binary/latest/21/ga/linux/x64/jdk/hotspot/normal/eclipse"
curl -sL -o cmdtools.zip "https://dl.google.com/android/repository/commandlinetools-linux-17093898_latest.zip"
curl -sL -o gradle.zip "https://services.gradle.org/distributions/gradle-8.14.9-bin.zip"

mkdir -p jdk21 && tar xzf jdk21.tar.gz -C jdk21 --strip-components=1
mkdir -p android-sdk/cmdline-tools
unzip -q -o cmdtools.zip -d android-sdk/cmdline-tools
mv android-sdk/cmdline-tools/cmdline-tools android-sdk/cmdline-tools/latest
unzip -q -o gradle.zip -d "$TARGET"

echo "==> installing Android SDK packages"
export JAVA_HOME="$TARGET/jdk21"
export PATH="$JAVA_HOME/bin:$PATH"
"$TARGET/android-sdk/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$TARGET/android-sdk" \
  "platform-tools" "platforms;android-36" "build-tools;36.0.0"

cat <<EOT

==> done. Build with:
  export JAVA_HOME=$TARGET/jdk21
  export ANDROID_SDK_ROOT=$TARGET/android-sdk
  echo "sdk.dir=$TARGET/android-sdk" > local.properties
  ./gradlew testDebugUnitTest assembleDebug
EOT
