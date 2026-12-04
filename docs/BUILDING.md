# Building

## Prerequisites

- JDK 17 (Gradle 8.10 does not run on JDK 25+)
- Android SDK — platform 35, build-tools 35.0.0, NDK 27.2.12479018, CMake 3.22.1
- For TDLib: `gperf`, `perl`, `make`, `wget` (PHP and Javadoc are not needed)

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/android-sdk
```

## TDLib

`scripts/build-tdlib.sh` downloads the commit pinned in `gradle.properties` (`TDLIB_COMMIT`) as a source tarball, builds OpenSSL 1.1.1w and `tdjni` for `arm64-v8a`, `armeabi-v7a`, and `x86_64`, then installs the outputs into `core/tdlib/src/main`. Intermediate files go to `/tmp/tdlib-build` and can be deleted afterwards.

The CI workflow caches `core/tdlib/src/main` keyed on `TDLIB_COMMIT`, so the build step is skipped on subsequent runs unless the commit changes.

## Credentials

`api_id` and `api_hash` can be supplied three ways (checked in order):

1. `local.properties` — `tg.apiId=…` / `tg.apiHash=…`
2. Environment variables — `TG_API_ID` / `TG_API_HASH`
3. First-launch prompt inside the app

Get a pair at https://my.telegram.org → API development tools.

## Build targets

```bash
./gradlew assembleProdDebug        # debug APK → app/build/outputs/apk/prod/debug/
./gradlew assembleProdRelease      # minified + shrunk release APK
./gradlew assembleDcTestDebug      # Telegram test-datacenter flavor
```

## Release signing

The release build type picks up signing configuration from environment variables when present, falling back to the debug key otherwise:

| Variable | Description |
|---|---|
| `SIGNING_KEYSTORE_PATH` | Absolute path to the JKS/PKCS12 keystore |
| `SIGNING_KEY_ALIAS` | Key alias |
| `SIGNING_KEY_PASSWORD` | Key password |
| `SIGNING_STORE_PASSWORD` | Keystore store password |

The CI release pipeline decodes `SIGNING_KEYSTORE_BASE64` (a base64-encoded keystore) to a temp file and sets `SIGNING_KEYSTORE_PATH` accordingly.

## Version numbering

`versionName` and `versionCode` are read from the `BUILD_VERSION` and `BUILD_NUMBER` environment variables at build time. The release workflow derives them from the git tag (`v1.2.3` → name `1.2.3`, code `10203`). Local builds default to `1.0.0` / `1`.

## Licenses

| Component | License |
|---|---|
| TDLib | BSL-1.0 |
| AndroidX Media3 / ExoPlayer | Apache-2.0 |
| OpenSSL 1.1.1 | OpenSSL/SSLeay |
| ZXing | Apache-2.0 |
| Coil | Apache-2.0 |
| Room / Jetpack | Apache-2.0 |
