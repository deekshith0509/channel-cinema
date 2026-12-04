#!/usr/bin/env bash
# Builds TDLib (Java/JNI) from the commit pinned in gradle.properties and installs it into :core:tdlib.
# Skips php/javadoc (docs and @IntDef annotations only); see docs/adr/0001-tdlib-build-without-php.md.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/tmp/android-sdk}}"
NDK_VERSION="${NDK_VERSION:-27.2.12479018}"
NDK="$SDK/ndk/$NDK_VERSION"
OPENSSL_VERSION="${OPENSSL_VERSION:-OpenSSL_1_1_1w}"
ABIS="${ABIS:-arm64-v8a armeabi-v7a x86_64}"
API_LEVEL=21
WORK="${WORK:-/tmp/tdlib-build}"
COMMIT="$(grep '^TDLIB_COMMIT=' "$ROOT/gradle.properties" | cut -d= -f2)"
JOBS="${JOBS:-$(nproc)}"

export PATH="$SDK/cmake/3.22.1/bin:$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin:$PATH"
export ANDROID_NDK_ROOT="$NDK" ANDROID_NDK_HOME="$NDK"

for t in gperf perl make wget tar cmake ninja; do
  command -v "$t" >/dev/null || { echo "missing tool: $t"; exit 1; }
done
[ -d "$NDK" ] || { echo "NDK not found at $NDK"; exit 1; }

mkdir -p "$WORK"
cd "$WORK"

if [ ! -f "td-$COMMIT/.ok" ]; then
  rm -rf "td-$COMMIT"; mkdir "td-$COMMIT"
  wget -q "https://github.com/tdlib/td/archive/$COMMIT.tar.gz" -O td.tgz
  tar xzf td.tgz -C "td-$COMMIT" --strip-components=1 && rm td.tgz
  touch "td-$COMMIT/.ok"
fi
TD="$WORK/td-$COMMIT"
OPENSSL_DIR="$WORK/openssl-install"

if [ ! -f "$OPENSSL_DIR/.ok" ]; then
  rm -rf "$OPENSSL_DIR" "openssl-$OPENSSL_VERSION"; mkdir -p "$OPENSSL_DIR"
  wget -q "https://github.com/openssl/openssl/archive/refs/tags/$OPENSSL_VERSION.tar.gz" -O ssl.tgz
  tar xzf ssl.tgz && rm ssl.tgz
  (
    cd "openssl-$OPENSSL_VERSION"
    for ABI in $ABIS; do
      case $ABI in
        arm64-v8a)   LDFLAGS=-Wl,-z,max-page-size=16384 ./Configure android-arm64 no-shared -U__ANDROID_API__ -D__ANDROID_API__=$API_LEVEL ;;
        armeabi-v7a) ./Configure android-arm no-shared -U__ANDROID_API__ -D__ANDROID_API__=$API_LEVEL -D__ARM_MAX_ARCH__=8 ;;
        x86_64)      LDFLAGS=-Wl,-z,max-page-size=16384 ./Configure android-x86_64 no-shared -U__ANDROID_API__ -D__ANDROID_API__=$API_LEVEL ;;
        x86)         ./Configure android-x86 no-shared -U__ANDROID_API__ -D__ANDROID_API__=$API_LEVEL ;;
      esac
      sed -i 's/-O3/-O3 -ffunction-sections -fdata-sections/g' Makefile
      make depend -s
      make -j"$JOBS" -s
      mkdir -p "$OPENSSL_DIR/$ABI/lib"
      cp libcrypto.a libssl.a "$OPENSSL_DIR/$ABI/lib/"
      cp -r include "$OPENSSL_DIR/$ABI/"
      make distclean
    done
  )
  rm -rf "openssl-$OPENSSL_VERSION"
  touch "$OPENSSL_DIR/.ok"
fi

cd "$TD/example/android"
if [ ! -f tdlib-java.ok ]; then
  mkdir -p build-native-Java && (cd build-native-Java && cmake -DTD_GENERATE_SOURCE_FILES=ON .. && cmake --build . -j"$JOBS")
  cmake --build build-native-Java --target tl_generate_java
  rm -rf tdlib && mkdir -p tdlib/java/org/drinkless/tdlib
  cp -p ../java/org/drinkless/tdlib/Client.java tdlib/java/org/drinkless/tdlib/
  mv org/drinkless/tdlib/TdApi.java tdlib/java/org/drinkless/tdlib/
  rm -rf org
  touch tdlib-java.ok
fi

for ABI in $ABIS; do
  [ -f "tdlib/libs/$ABI/libtdjni.so" ] && continue
  mkdir -p "tdlib/libs/$ABI" "build-$API_LEVEL-$ABI-Java"
  (
    cd "build-$API_LEVEL-$ABI-Java"
    cmake -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
      -DOPENSSL_ROOT_DIR="$OPENSSL_DIR/$ABI" -DCMAKE_BUILD_TYPE=Release -GNinja \
      -DANDROID_ABI="$ABI" -DANDROID_STL=c++_static -DANDROID_PLATFORM="android-$API_LEVEL" \
      -DTD_ENABLE_PCH:BOOL=ON ..
    cmake --build . --target tdjni -j"$JOBS"
    llvm-strip --strip-debug --strip-unneeded libtdjni.so -o "../tdlib/libs/$ABI/libtdjni.so"
  )
done

DEST="$ROOT/core/tdlib/src/main"
rm -rf "$DEST/jniLibs" "$DEST/java/org"
mkdir -p "$DEST/jniLibs" "$DEST/java"
cp -r tdlib/libs/* "$DEST/jniLibs/"
cp -r tdlib/java/org "$DEST/java/"
echo "TDLib $COMMIT installed into core/tdlib"
