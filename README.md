# Beebdroid

A BBC Micro (Model B) emulator for Android, originally by Little Fluffy Toys
Ltd (Reuben Scratton), based on Tom Walker's B-em.

This branch (`modernise-android`) ports the 2015 code base to current Android.
See [CHANGES.md](CHANGES.md) for what changed and [AUDIT.md](AUDIT.md) for the
starting point.

## Requirements

| Tool | Version |
|---|---|
| JDK | 21 (17 is the minimum for AGP 9.5) |
| Android SDK Platform | 37 (`platforms;android-37.0`) |
| Android SDK Build-Tools | 37.0.0 |
| Android NDK | r30 (`30.0.16248370`) |
| CMake | 4.1.2 (from the SDK manager) |
| Gradle | 9.9.3 (via the wrapper) |
| Android Gradle Plugin | 9.5.3 |

The app targets API 37 (Android 17) and runs on API 24 (Android 7.0) and
later. Native code is built for `arm64-v8a`, `x86_64` and `armeabi-v7a`, with
16 KB page alignment.

## Building

Android Studio: open the project folder and run the `app` configuration. Studio
offers to install any missing SDK packages.

Command line:

```bash
# Point Gradle at your SDK (or create local.properties with sdk.dir=...)
export ANDROID_HOME=$HOME/Android/Sdk

# One-off: install the SDK packages listed above
sdkmanager "platforms;android-37.0" "build-tools;37.0.0" "ndk;30.0.16248370" "cmake;4.1.2"

./gradlew assembleDebug    # APK in app/build/outputs/apk/debug/
./gradlew lintDebug        # report in app/build/reports/
```

Check the 16 KB alignment of the native libraries:

```bash
$ANDROID_HOME/build-tools/37.0.0/zipalign -c -P 16 -v 4 app/build/outputs/apk/debug/app-debug.apk
```

## Project layout

- `app/src/main/java/com/littlefluffytoys/beebdroid/`: activities, on-screen
  keyboard and controllers, disk and save-state handling
- `app/src/main/java/common/`: networking, image cache and serialisation helpers
- `app/src/main/jni/`: the emulator core in C, built with CMake
  - `6502exec.c`: portable 6502 interpreter (`exec6502`)
  - `6502.c`: memory-mapped I/O, undocumented opcodes, save/load
  - `video.c`, `sysvia.c`, `uservia.c`, `8271.c`, `disc.c`, `ssd.c`,
    `sound.c`, `adc.c`: hardware emulation
  - `main.c`: JNI entry points and GLES2 rendering
  - `6502asm_arm.S`, `6502asm_x86.S`: the original 32-bit assembly cores,
    kept for reference and no longer built
- `app/src/main/assets/roms/`: BBC OS 1.2, BASIC 2 and Acorn DFS 0.9 ROMs

## Licence

Beebdroid is licensed under the GNU General Public License v2 (see
[LICENSE](LICENSE)). The emulator core is derived from Tom Walker's B-em.
See [NOTICE](NOTICE) for authorship and third-party material.

## ROMs

The bundled ROM images are Acorn copyright and have been distributed with
BBC Micro emulators for many years. Check that their use suits you before
publishing builds.
