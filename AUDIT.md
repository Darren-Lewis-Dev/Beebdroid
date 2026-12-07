# Beebdroid modernisation audit (Phase 2)

- **Audited:** 2026-12-07
- **Repo:** `https://github.com/littlefluffytoys/Beebdroid.git`, `master` @ `1145109` ("Migrated from OpenGL ES 1.x to OpenGL ES 2.0.", 2015-09-12)
- **Branch:** `modernise-android`

## Summary

The project was last built in 2015 with AGP 1.3, Gradle 2.2.1 and SDK 23. None of that runs on a current JDK or AGP, so it cannot build as-is.

The biggest problem is the native core. **The 6502 CPU main loop (`exec6502`) exists only as hand-written 32-bit ARM and 32-bit x86 assembly.** There is no C or 64-bit version, so `arm64-v8a` and `x86_64` builds cannot be produced without new CPU code. Google Play has required 64-bit native code since 2019, and 64-bit-only phones (Pixel 7 and later, for example) cannot run the app at all.

Everything else is routine modernisation: Support Library to AndroidX, the removed Apache HTTP client, `AsyncTask`, scoped storage and edge-to-edge.

## Target versions (checked 2026-12-07)

| Item | Current stable | Source |
|---|---|---|
| Android | 17, API 37 (released 2026-06-16) | Wikipedia "Android 17" |
| Play target requirement | API 36 for new apps/updates since 2026-08-31 | Play Console help + secondary sources |
| AGP | 9.5.3 (supports up to API 37; needs Gradle ≥ 9.6.0, JDK 17+, Build Tools ≥ 36.0.0) | developer.android.com AGP 9.5 release notes |
| Gradle | 9.9.3 | docs.gradle.org/release-notes |
| NDK | r30 LTS, `30.0.16248370` (r31 is beta only) | developer.android.com/ndk/downloads |
| JDK | 17 minimum for AGP; JDK 21 (Temurin 21.0.11) is installed on Windows | local |

**Proposed for Phase 3:** `compileSdk 37`, `targetSdk 37`, `minSdk 24`, AGP 9.5.3, Gradle 9.9.3 (check AGP compatibility; otherwise fall back to the newest version AGP supports), NDK r30, JDK 21.

**Local toolchain:** no Android SDK, NDK, Android Studio or `adb` was found on this machine (Windows or WSL). These must be installed before Phase 3 can build anything.

## 1. Build system

| Item | Value |
|---|---|
| Gradle wrapper | 2.2.1 (`gradle/wrapper/gradle-wrapper.properties`) |
| AGP | `com.android.tools.build:gradle:1.3.0` |
| DSL | Groovy (`build.gradle`, `settings.gradle`) |
| Repositories | `jcenter()` (read-only and sunset), plus `http://maven.ouya.tv/` (plain HTTP, OUYA defunct) |
| Dependency syntax | `compile` (removed in Gradle 7) |
| Other | `buildToolsVersion '23.0'`; `useLibrary 'org.apache.http.legacy'`; product flavour `ouya` pulling `ouya:ouya-sdk:+`; stray `Beebdroid.iml` committed |
| Native build hook | custom `ndkBuild` Exec task with a hard-coded macOS path (`/Users/reuben/android/sdk/ndk-bundle/ndk-build`) on non-Windows; `jni.srcDirs = []` |

`proguardFiles getDefaultProguardFile('proguard-android.txt'), 'proguard-rules.txt'` refers to `proguard-rules.txt`, which does not exist in the repo. Modern AGP also rejects `proguard-android.txt`.

## 2. SDK levels

| | Value |
|---|---|
| `compileSdkVersion` | 23 |
| `targetSdkVersion` | 23 |
| `minSdkVersion` | 13 (14 for `ouya`) |
| `buildToolsVersion` | 23.0 |
| Manifest | `package="com.littlefluffytoys.beebdroid"` (must move to `namespace`), `versionCode 17`, `versionName 2.0` (move to Gradle) |

## 3. Native code (`app/src/main/jni`)

- **Build:** `ndk-build` (`Android.mk` / `Application.mk`). `APP_PLATFORM := android-8`, `APP_ABI := armeabi armeabi-v7a x86`. `armeabi` was removed in NDK r17 and `android-8` is far below the current minimum (21).
- **Prebuilt binaries are committed:** `app/src/main/libs/{armeabi,armeabi-v7a,x86}/libbbcmicro.so`. All are 32-bit, built with an old NDK (4 KB page alignment). They should be deleted and rebuilt.
- **Language:** C (about 5,200 lines, plus the 3,278-line `bbctext.h` data header), plus about 4,100 lines of assembly.
- **CPU core:**
  - `6502asm_arm.S` (ARMv6T2/ARM32, keeps 6502 state in `r4`–`r12`) and `6502asm_x86.S` (i386) each implement `exec6502`.
  - `6502.c` has only memory-mapped I/O, BCD helpers, `do_poll`, save/load and 44 `fn_*` handlers for *undocumented* opcodes, called from the assembly through the `fns[]` table.
  - **There is no portable C dispatcher for the documented opcodes.**
- **Hard-coded struct offsets:** the assembly reads `M6502` fields by fixed offset (`mem` at +0 as a 4-byte pointer, `pc` at +4, …, `cycles` at +24). On 64-bit `mem` is 8 bytes, so every offset shifts. The assembly cannot simply be reassembled for 64-bit even if it were translated.
- **Problems found by a test compile on GCC 14** (with stub Android headers; NDK r30 clang treats the same issues as errors):
  - *Implicit function declarations (errors):* `logvols`, `updatesystimers`, `updateusertimers` (`6502.c`), `dumpregs` (`8271.c`), `loaddisc`, `closedisc` (`main.c`), `givealbuffer` (`sound.c`), `writesound` (`sysvia.c`).
  - *Return-type error:* `main.c:311`, a bare `return;` in a function returning `jint`.
  - *Duplicate symbols at link time:* `main.h` *defines* (rather than declares) globals: `fdccallback`, `fdcdata`, `fdcspindown`, `fdcfinishread`, `fdcnotfound`, `fdcdatacrcerror`, `fdcheadercrcerror`, `fdcwriteprotect`, `fdcgetdata`, `drives`, `curdrive`. `sc`/`vc` are also defined twice. This used to link because of `-fcommon`; modern clang defaults to `-fno-common` and the link fails.
  - *Warnings to tidy:* `-Wpointer-sign` (7), `-Wmisleading-indentation` (7), `-Wreturn-type` (3), `-Wparentheses` (3).
- **Other C issues:**
  - `readword()` does unaligned `*(uint16_t*)&mem[x]` loads. These are fine on arm64/x86_64 in practice but are undefined behaviour in C.
  - `log_undef_opcode()` calls `exit(1)`, which kills the app.
  - Commented-out debug logging writes to `/sdcard/6502_*.log`.
- **JNI:** static `Java_com_littlefluffytoys_beebdroid_Beebdroid_*` names; `JNI_OnLoad`. Memory, ROMs and audio are passed as direct `ByteBuffer`s. Save states use `GetByteArrayElements`.
- **Libraries linked:** `-lm -llog -ljnigraphics -lz -lGLESv2`.
- **16 KB pages:** not handled. This needs NDK r28+ (16 KB aligned by default) or `-Wl,-z,max-page-size=16384`, and verification.

## 4. Dependencies

- `com.android.support:appcompat-v7`, `recyclerview-v7`, `support-annotations`, `support-v13`, `support-v4` (23.0.1) → migrate to AndroidX.
- `ouya:ouya-sdk:+` (defunct, plain-HTTP repo) → remove, along with the `ouya` flavour, `src/ouya/` and the `tv.ouya.intent.category.GAME` category.
- `org.apache.http.legacy` / `DefaultHttpClient` / `AndroidHttpClient` (`common/Network.java`, `common/ImageCache.java`, `common/Utils.java`, `LoadDisk.java`) → replace with `HttpURLConnection`. No new dependency is needed.
- **Vendored code:** `com.nononsenseapps.filepicker` (NoNonsense-FilePicker, GPLv3, 4 files) browses the raw filesystem from `/`. It cannot work under scoped storage, so the Storage Access Framework should replace it.

## 5. Deprecated or removed APIs

| API | Where | Replacement |
|---|---|---|
| `AsyncTask` | `common/Network.java`, `common/Packageable.java`, `AsyncTaskLoader` in `FilePickerFragment` | `Executor` + main-thread `Handler` |
| `new Handler()` without a `Looper` | `Beebdroid.java:79`, `ImageCache.java:436` | `new Handler(Looper.getMainLooper())` |
| `startActivityForResult` / `onActivityResult` | `Beebdroid.java:846`, `:447` | Activity Result API |
| `getLastNonConfigurationInstance` / `onRetainNonConfigurationInstance` | `Beebdroid.java:275`, `:418` | `ViewModel`, or retained state in `App` |
| `PreferenceActivity` | `UserPrefs.java` (used only as a static prefs helper) | Plain helper class; `androidx.preference` if a settings screen is added |
| `android.preference.PreferenceManager` | `Beebdroid.java`, `UserPrefs.java` | `androidx.preference.PreferenceManager` or `getSharedPreferences` |
| `AudioTrack(int streamType, …)` constructor and `STREAM_MUSIC` | `Beebdroid.java:279` | `AudioTrack.Builder` with `AudioAttributes` |
| `javax.microedition.khronos.egl.EGL10` | `Beebdroid.BeebView` | `android.opengl.EGL14`, or `GLSurfaceView` |
| `FragmentTabHost` | `LoadDisk.java` | `TabLayout` + `ViewPager2`, or a simple tab row |
| `requestWindowFeature` + `@android:style/Theme.Dialog` | `AboutActivity` | AppCompat dialog theme |
| `onKeyDown` / `onKeyUp` | `Beebdroid.java` | Still valid; see section 7 |
| `onBackPressed` | not overridden | No change needed; enable predictive back in the manifest |
| Missing `android:exported` | `Beebdroid` activity has intent filters | Manifest merge fails at targetSdk ≥ 31 until this is added |

## 6. Permissions, storage and networking

- **Permissions:**
  - `INTERNET`, `ACCESS_NETWORK_STATE`: keep.
  - `WRITE_EXTERNAL_STORAGE`: has no effect at target 30+ → remove.
  - `com.android.vending.BILLING`: billing was removed in 2015 ("Removed ads") → remove.
  - `ACCESS_COARSE_LOCATION`: no location code exists → remove.
  - `<uses-feature android.hardware.location required="true">` hides the app from devices without location hardware → remove the location features.
- **App storage is already private:** save states (`openFileOutput`), downloaded disks (`getFilesDir`) and caches (`getCacheDir`) all use app-specific storage.
- **ROMs:** bundled as assets (`assets/roms/os`, `os01`, `b/BASIC.ROM`, `b/DFS-0.9.rom`). These are Acorn copyright and are worth a licensing note in the README.
- **User-supplied disks:**
  - The "Local" tab uses the vendored file picker on raw paths, which is broken under scoped storage → replace with `ACTION_OPEN_DOCUMENT`.
  - The `ACTION_VIEW` intent filter accepts `file://` URIs only. Since Android 7, other apps send `content://`, and `FileUriExposedException` blocks `file://` → accept `content://` with `ContentResolver.openInputStream`.
- **Networking:**
  - Online catalogue: `http://www.stairwaytohell.com/beebdroid.json`. It is plain HTTP, which is blocked by default at target 28+, so switch to HTTPS.
  - The catalogue still responds over both HTTP and HTTPS. Its JSON is not strictly valid (unquoted `disk` key), but `org.json` is lenient enough to parse it.
  - ~~The app builds cover and disk URLs as `SERVER_ROOT + key + ".jpg/.zip"`, and one sample returned 404.~~ **Correction (Phase 3):** the app already uses the `cover`/`disk` URLs from the JSON. The `SERVER_ROOT + key` form is only a fallback for entries without them, and none of the 51 entries needs it. The JSON's own URLs work over HTTPS.
  - `server/beebdroid.json` in the repo is a copy of the catalogue.

## 7. Audio, graphics, input and lifecycle

- **Emulation loop:**
  - The emulator runs **on the UI thread**: a `Handler` posts `runInt50` every 20 ms, which calls `bbcRun()` (one 50 Hz frame). On a slow device this risks jank and ANRs.
  - Rendering happens inside the same call: native GLES2 draws to an EGL surface that `BeebView` creates by hand on a `SurfaceView`.
  - Moving the loop to a dedicated thread is recommended. It is not strictly required to build, so it can be a later step.
- **Audio:**
  - `AudioTrack` stream mode, 31,250 Hz mono, 16-bit, 16 KB buffer. Samples are written from the 50 Hz loop through a direct `ByteBuffer` filled by `sound.c`.
  - No OpenSL ES / AAudio.
  - On lifecycle: `onStop` calls `audio.stop()` and `bbcExit()` (`bbcExit` is a no-op). Playback restarts lazily on the next audio write. Audio focus is never requested, so check background/resume behaviour in Phase 4.
- **Graphics:**
  - GLES 2.0 (`glEsVersion 0x20000` required). The texture is RGB 565, uploaded each frame with `glTexSubImage2D`.
  - Thumbnails come from `AndroidBitmap_*` (jnigraphics).
  - The UI widgets (keyboard, D-pad, touchpads, controller view) are drawn with `Canvas`.
- **Input:**
  - Physical keys arrive through `onKeyDown`/`onKeyUp` and `dispatchKeyEvent`, mapped by `BeebKeys`.
  - On-screen keyboard and controller overlays are `Canvas` views.
  - No `InputDevice` / `onGenericMotionEvent` handling, so analogue gamepad sticks are ignored (the D-pad keycodes probably still work).
- **UI:**
  - No edge-to-edge or inset handling. At targetSdk 35+ edge-to-edge is enforced, so the toolbar and keyboard will sit under the system bars.
  - `layout-land` variant exists. Orientation is not locked, but `AboutActivity` uses `configChanges="orientation"`.
  - `supports-screens smallScreens=false`.

## 8. What fails on a clean checkout

These problems stack in this order. Each one is reached only after the previous one is fixed.

1. **Gradle 2.2.1 / AGP 1.3.0 cannot run on JDK 17/21.** The build fails before configuration.
2. `jcenter()` and `http://maven.ouya.tv/` fail to resolve dependencies (Gradle 7+ also refuses insecure HTTP repositories).
3. `compile` configurations no longer exist in Gradle 7+.
4. The `ndkBuild` task points at a hard-coded macOS path on Linux/macOS, and needs `ndk-build.cmd` on `PATH` on Windows.
5. Even with a modern NDK, `armeabi` / `android-8` are rejected. With `-fno-common` and clang 16+ the C core fails to compile and link (see section 3).
6. There is no 64-bit `exec6502`, so no `arm64-v8a` / `x86_64` library can be produced.

## 9. Decisions needed before or during Phase 3

1. **64-bit CPU core (blocking).** Options:
   - **(a) Write a portable C `exec6502`.** Implement the ~150 documented opcodes in `6502.c`, reusing the existing macros, `fn_*` undocumented handlers, `do_poll` and BCD helpers. This produces one core for every ABI.
     - *Pros:* simplest to maintain.
     - *Cons:* new CPU code, a few hundred lines, which needs careful testing (boot to BASIC, run games).
   - **(b) Port the 6502 C core from B-em** (Tom Walker's emulator, which this code is derived from), adapting it to the `M6502` struct and I/O hooks.
     - *Pros:* proven code.
     - *Cons:* GPL licence compatibility to confirm; integration work.
   - **(c) Option (a) or (b) for 64-bit, keeping the ARM32 assembly for `armeabi-v7a` only.**
     - *Cons:* two cores to keep in sync, for little benefit on modern devices.

   **Recommendation:** (a). Use the C core on every ABI and drop the assembly from the build, keeping the files in history. This rewrites part of the emulator core, so it needs your approval per the brief.
2. **ABIs:** `arm64-v8a` + `x86_64`, plus `armeabi-v7a`? Recommended: all three, since the C core makes v7a free.
3. **OUYA flavour, billing and location:** remove (recommended).
4. **Vendored file picker:** replace with SAF `ACTION_OPEN_DOCUMENT` and delete `com.nononsenseapps.filepicker` (recommended).
5. **Online catalogue:** keep it on HTTPS and fix the URL construction, or drop the "Games" tab if the archive's paths have changed too much.
6. **Toolchain install:** Android Studio (or command-line tools) + SDK 37 + NDK r30 are needed on this machine. Building from WSL against the Windows drive works but is slow. Building on Windows with Android Studio, or cloning into the WSL filesystem, would be faster.
