# 0001 - TDLib is built without PHP and Javadoc

Status: accepted

TDLib's `example/android/build-tdlib.sh` requires `php` and `javadoc`. They are used only to generate documentation comments and `@IntDef` annotations in `TdApi.java`. The build host has no root access, so `scripts/build-tdlib.sh` runs the same CMake steps for the same pinned commit and skips those two steps. The generated JNI library and the `TdApi` classes are functionally identical.

# 0002 - Test-DC flavor is named `dcTest`

Status: accepted

The plan names the Telegram test-datacenter flavor `testDc`. Android Gradle Plugin rejects product flavor names that start with `test` ("ProductFlavor names cannot start with 'test'"), so the flavor is `dcTest`. Behavior is as specified: `applicationIdSuffix ".testdc"`, app name suffix "(Test DC)", `use_test_dc = true`. Build commands use `assembleDcTestDebug` instead of `assembleTestDcDebug`.
