# Modernisation changes

The `modernise-android` branch, starting from `1145109` on
`littlefluffytoys/Beebdroid` `master` (2015-09-12).

## Versions

| | Before | After |
|---|---|---|
| Gradle | 2.2.1 | 9.9.3 |
| Android Gradle Plugin | 1.3.0 | 9.5.3 |
| compileSdk / targetSdk | 23 / 23 | 37 / 37 (Android 17) |
| minSdk | 13 | 24 |
| Native build | ndk-build, `android-8` | CMake 4.1.2, NDK r30 (`30.0.16248370`) |
| ABIs | armeabi, armeabi-v7a, x86 (all 32-bit) | arm64-v8a, x86_64, armeabi-v7a |
| Libraries | Support Library 23.0.1, Apache HTTP, OUYA SDK | AndroidX (appcompat 1.8.0, recyclerview 1.4.0, fragment 1.9.1, core 1.19.1, annotation 1.11.0) |
| JDK | (Java 7 era) | 21, Java 17 source level |

## What changed and why

### Build (`9891788`)

- New Gradle wrapper with a distribution checksum. The build uses the plugins
  DSL and `google()`/`mavenCentral()`, because jcenter and the OUYA repository
  are gone.
- `namespace`, `versionCode` and `versionName` moved from the manifest into
  Gradle, as AGP 8+ requires.
- Support Library imports and layout class names migrated to AndroidX.
- Removed:
  - the OUYA flavour
  - the unused billing and location permissions, plus the *required*
    location feature, which hid the app from devices without it
  - `WRITE_EXTERNAL_STORAGE`
  - the committed 32-bit `.so` files
- `android:exported` added to every activity.

### Native code (`b5d93f3`, `9623ca8`)

- **New portable C CPU core (`jni/6502exec.c`).** The 6502 main loop existed
  only as 32-bit ARM and x86 assembly, so no 64-bit library could be built.
  - The C version follows the assembly's behaviour: 40,000 cycles per frame,
    the same memory map and I/O hooks, the interrupt latch, PC triggers and
    `do_poll()` timing.
  - It still calls the C handlers in `6502.c` for BRK and the remaining
    undocumented opcodes.
  - Deliberate differences from the assembly:
    - NMOS page-crossing penalties
    - correct 16-bit and zero-page address wrapping
    - documented NMOS decimal-mode behaviour
    - a KIL/JAM opcode halts the CPU (until BREAK) instead of calling
      `exit()`
  - **Verification:**
    - Passes Klaus Dormann's 6502 functional test (all documented opcodes,
      decimal mode, BRK).
    - A host build of the whole emulator with the bundled ROMs boots to
      `BBC Computer 32K / Acorn DFS / BASIC / >`.
- **Fixes for modern clang:**
  - The header defined globals, which broke linking under `-fno-common`.
  - Implicit function declarations.
  - Missing return values.
  - A C99 `inline` linkage problem.
  - Calls to an undefined `dumpregs()`.
- **Real bug fixed:** the `readmem`/`writemem` macros in `6502.c` did not
  parenthesise their argument, so several undocumented opcodes computed the
  wrong address.
- **CMake replaces ndk-build.**
  - Links with `-z max-page-size=16384`.
  - All three `.so` files are verified 16 KB aligned (`zipalign -c -P 16`
    passes).
  - The assembly files stay in the tree for reference but are not built.

### Java (`730a30d`)

- Apache `HttpClient` / `AndroidHttpClient` → `HttpURLConnection`.
  `http://` URLs are upgraded to `https://`, since cleartext traffic is
  blocked by default. The online catalogue, covers and disk images all work
  over HTTPS.
- `AsyncTask` → a shared executor plus a main-thread `Handler`.
- Main activity (`Beebdroid`):
  - Now extends `AppCompatActivity`.
  - Emulator state lives in a `ViewModel` (`EmulatorState`) instead of
    retaining the whole Activity.
  - Activity Result API instead of `startActivityForResult`.
  - Back-to-reset uses `OnBackPressedCallback`, with predictive back enabled.
  - `AudioTrack.Builder` with game audio attributes.
  - `Handler(Looper.getMainLooper())`.
  - `content://` disk intents supported.
  - Edge-to-edge insets applied to the root layout.
- EGL config selection uses `eglChooseConfig` (GLES2-renderable window
  surface), preferring RGB565 and falling back to RGB888. The old loop could
  return `null` on devices without a 565 config.
- `UserPrefs` is no longer a `PreferenceActivity`. It reads the same
  preferences file without `android.preference`.

### Storage (`922e2a1`)

- The vendored NoNonsense-FilePicker browsed the raw filesystem, which scoped
  storage breaks. It is replaced by a "Local" tab that uses the system
  document picker (`ACTION_OPEN_DOCUMENT`). The chosen `.ssd`, `.dsd` or
  `.zip` is copied into app-private storage and added to the installed disks
  list.
- No storage permissions are needed.

### Lint (`f7efdb3`)

- Fixed all 6 lint errors, including two real bugs:
  - The landscape layout's Save button called a method that doesn't exist
    (crash on tap).
  - Save-state PNG compression and file writing ran on the UI thread.
- `./gradlew assembleDebug lintDebug` passes. A minimal GitHub Actions
  workflow runs both.

### Fixes from emulator testing (`13e71f2`)

- **AudioTrack creation crash:** AudioFlinger refused the track immediately
  after install ("uid not found"). Audio failure is now non-fatal: the
  emulator runs silently and retries.
- **Hardware/Bluetooth keyboard:** ENTER and SPACE were "clicking" the
  focused toolbar button. BBC keys now go to the emulator from
  `dispatchKeyEvent`, before any view sees them.
- **Missed key presses:** every BBC key is held for at least 60 ms. Instant
  down/up events, from fast taps, adb and some keyboards, were missed by the
  OS keyboard scan.
- **Load Disk crash:** selecting a section header crashed with a
  NullPointerException.
- Removed per-switch ROMSEL logging from the hot path.

### Licence and disk intents (`1ca7772` and following)

- **Licence files:** added `LICENSE` (GPL v2) and `NOTICE`. The original
  About screen already declared GPL v2 and the core is derived from B-em
  (GPL v2), but the repository had no licence file.
- **Shared importer:** new `DiskImporter`, used by the Local tab and by
  incoming intents.
  - Copies the image into `files/local/`.
  - Unzips, preferring an `.ssd`/`.dsd` entry over the zip's first file.
  - Rejects oversized files.
  - Keeps the image's own file name.
- **Opening disks from other apps** (upstream issue #3):
  - `ACTION_VIEW` for `content://` and `file://` URIs, with the Acorn disk
    MIME types plus `application/octet-stream`.
  - `ACTION_SEND` from the share sheet.
  - `beebdroid://play?disc=https://...` links.
  - The activity is now `singleTask`, so a disk opened while the emulator is
    running goes to the existing instance (`onNewIntent`).
- **`.dsd` images:** now load with the core's double-sided loader. Before,
  every disk was loaded as single-sided, so double-sided images read the
  wrong tracks.

Tested on the Android 17 emulator:

| Test | Result |
|---|---|
| VIEW of a `.ssd` on cold start | Imported, SSD loader, booted |
| VIEW of a `.dsd` while running | `onNewIntent`, imported, DSD loader, booted. A test DSD with a blank side 1 boots only if tracks are de-interleaved correctly |
| SEND with `EXTRA_STREAM` | Imported and booted |
| `beebdroid://play?disc=https://…/Citadel.zip` | Downloaded, extracted `Citadel.ssd`, booted |
| `disc=http://…` | Rejected with a message |

Not tested: a real share sheet from another app. adb can't attach the URI
grant that the share sheet adds.

### BREAK key and more PC keys

- **The on-screen BREAK key did nothing.** It sent key-matrix position
  0xAA, which the core never reads. On a real BBC, BREAK drives the 6502
  reset line rather than the keyboard. A new native `bbcPressBreak(flags)`
  fixes this:
  - **BREAK** is a soft reset (memory is kept).
  - **CTRL+BREAK** holds CTRL through the reset (hard reset).
  - **SHIFT+BREAK** holds SHIFT through the reset (boots the disk).
- **On-screen BREAK:**
  - tap = BREAK
  - long-press (600 ms) = CTRL+BREAK, which also works with a mouse
  - on-screen CTRL held = CTRL+BREAK
  - SHIFT latched = SHIFT+BREAK
- **PC/Bluetooth keyboards:** Pause/Break (with Ctrl or Shift) now works.
  Ctrl, Esc, Tab, Caps Lock, the arrow keys, End (COPY) and F1–F10 are
  mapped too; none of these worked before, so Escape was unusable.

Verified on the Android 17 emulator:
- Soft BREAK prints "BBC Computer" and `OLD` recovers the program.
- CTRL+BREAK prints "BBC Computer 32K". `OLD` still recovers the program,
  which is correct: MOS 1.20 clears RAM only on power-on or after `*FX200`
  (TobyLobster's MOS 1.20 disassembly, chapter 10).
- SHIFT+BREAK reboots the loaded disk.
- Ctrl+Pause/Break from the keyboard does a hard reset.

### Roadmap batch: threading, input, gamepads, save states, more machines

Commits `0effbb5`, `a9e999f`, `b173fcc`, `63b75e1`, `c836b6b` and
`7e7350c`.

**Emulation thread**
- The emulator runs on its own thread (`EmulatorThread`), paced against
  the real clock, at a steady 50 FPS.
- Rendering uses EGL14, owned by that thread.
- Every native call is queued onto the emulator thread, and JNI callbacks
  use that thread's JNIEnv.

**Input**
- Key events are applied on the emulator thread with frame-based rules,
  so fast typing and pasted text are no longer dropped or merged.
- **Paste text** is a new menu item.
- PC/Bluetooth keyboard symbols are mapped by character (`:` and `*` type
  correctly); letters, digits and SHIFT stay positional.
- BREAK, Ctrl+BREAK and SHIFT+BREAK work: tap BREAK, long-press it, or
  use Pause/Break on a PC keyboard.
- Esc, Tab, Ctrl, Caps Lock, the arrow keys and F1–F10 are mapped.

**Gamepads**
- The D-pad and left stick press the current game's direction keys and
  move BBC joystick 1.
- Face buttons press the game's action keys; A/L1/R1 are also joystick
  fire.
- START = SPACE, SELECT = ESCAPE.
- The BBC's ADC was stubbed out, so `ADVAL` never completed; it is now
  implemented.

**Save states**
- A **Saved** tab (save, restore, overwrite, long-press to delete) with
  thumbnails.
- Save states include B+/Master/sideways RAM state.
- Fixed a missing `ReleaseByteArrayElements` that could lose saved data.

**Other fixes**
- Audio focus.
- The deprecated `FragmentTabHost` replaced with a plain tab row.
- Hot-path logging compiled out.

**Machines** (new **Machine…** menu; the choice is remembered)

| Machine | Status |
|---|---|
| BBC Model B | as before |
| BBC Model B + 64K sideways RAM | banks 4–7 are RAM |
| BBC B+ 64K / 128K | OS 2.0, DFS 2.26 on a new WD1770 controller, shadow and private RAM; the 128K adds sideways RAM in banks 0, 1, 12 and 13 |
| BBC Master 128 | MOS 3.20, 65C02 (65SC12) CPU mode, CMOS RAM and real-time clock (saved between sessions), ANDY, HAZEL and shadow RAM, 1770 at &FE24 |

**Core changes behind the new machines**
- **Page-table memory map** (`mem.c`): replaces the flat array and the
  16 KB copy on every ROM switch.
- **UEF tape**: 6850 ACIA, serial ULA and UEF reader (`tape.c`), with
  fast tape. Opening a `.uef` types `*TAPE` and `CHAIN""`.
- **Ported from B-em** (GPL v2): `wd1770.c` from B-em 2.2, which matches
  this disc layer, plus `cmos.c` and the tape code.

**Tested**
- *Host:* the 6502 functional test passes after every CPU change. The
  Model B, B+ and Master each boot to BASIC.
- *Android 17 emulator:*
  - typing bursts with symbols, `ADVAL` and gamepad fire;
  - save/restore, including a Master shadow screen;
  - 50 FPS through rotation and background/resume;
  - sideways RAM write/readback;
  - the Welcome tape loading in about 10 seconds;
  - B+ `MODE 128` and a disk boot through the 1770;
  - Master BASIC 4 and a disk boot.

**Known limits**
- Restore a save state with the same machine selected as when it was
  saved.
- The 65SC12 has no Rockwell bit instructions, matching the real Master,
  so Klaus Dormann's 65C02 extended test (built for Rockwell/WDC) does
  not apply.
- Master ADFS hard discs, the Tube/second processors and Econet are not
  emulated.
- Pressing a bare SHIFT in pasted text is not possible; text types
  characters.

### Platform integrations batch

Commits `2b48de2` to `fd9b3a7`.

**Data safety**
- The installed-disk index moved from the cache directory to app files
  (migrated automatically), so clearing the cache no longer loses it.
- Auto Backup and device-to-device transfer rules include save states, the
  disk index, installed disks and the Master CMOS.
- Restoring a save state switches to the machine it was saved on.

**Sharing and shortcuts**
- **Share → Share screenshot** shares the BBC screen as a PNG
  (`FileProvider`).
- **Share → Share disk** sends the loaded disk image to another app.
- **Share → Add game to home screen** pins a launcher shortcut, using the
  current screen as its icon.
- The last four games played appear as long-press shortcuts on the app
  icon.

**Input**
- **Mouse as joystick:** the pointer's position over the BBC screen is
  joystick 1 (`ADVAL 1`/`2`), and the left button is fire.
- **PC-style letters:** letters type what is printed on the key, whatever
  the BBC's CAPS LOCK state. Off by default, so SHIFT+letter stays
  authentic.
- Both are under **Keyboard and mouse…** and are remembered.

**Audio and performance**
- The audio buffer is about 80 ms (it was 16 KB, about 260 ms). The track
  uses low-latency mode and non-blocking writes, so latency can't build
  up. Measured latency fell from 190–300 ms to 110–155 ms.
- Emulation pauses with a **Resume** dialog when headphones are unplugged.
  The same dialog is available from **Pause**.
- `appCategory="game"` and a Game Mode config: Performance and Battery
  modes are offered, but FPS override and downscaling are not, because the
  BBC runs at a fixed 50 Hz.
- A Performance Hint session (API 31+) reports each 20 ms frame's work, so
  the CPU governor can pick a suitable speed.

**Picture-in-picture, split screen, external displays and TV**
- **Picture-in-picture** shows only the BBC screen at 4:3, and the game
  keeps running.
- Emulation now pauses in `onStop` instead of `onPause`, so it keeps
  running while visible: in split screen, in PiP, or behind a dialog.
- **External displays:** when a presentation display is connected (HDMI,
  USB-C, Miracast, or a cast display the system exposes as one), the BBC
  screen moves to it at 4:3. The device keeps the keyboard and controls.
- **Android TV:** leanback launcher entry and banner. Touchscreen and
  gamepad are declared optional. On TV, BACK opens the menu (the D-pad is
  the BBC's cursor keys), and MENU opens it everywhere.

**UI and code quality**
- Material 3 theme in BBC red and Teletext yellow, with Material dialogs
  and menus. Load Disk and About use a light Material 3 dialog theme.
- The menu is grouped: **Share…** and **Keyboard and mouse…** submenus.
- Lint: 123 issues (6 errors) down to 47 warnings and no errors. Unused
  resources were removed. Indentation was normalised in a separate,
  whitespace-only commit.

**Tested on the Android 17 emulator**
- Share sheet and pin-shortcut dialog appear, and the recent-game shortcut
  boots its game.
- `ADVAL` follows the mouse, and fire tracks the button.
- PC-style letters type capitals with CAPS LOCK off.
- AudioTrack: no underruns after start-up.
- Performance hint session registered with a 20 ms target. Game Mode lists
  the standard, performance, battery and custom modes.
- Pause, Resume, PiP in and out, a simulated 1280×720 second display
  added and removed, and the Material 3 dialogs.

**Not tested**
- A real headphone unplug. The system won't let the shell send that
  broadcast; the Pause dialog it uses was tested.
- A real TV or a real HDMI or cast display.
- A physical phone or tablet.

### Sideways ROMs

- **⋮ → Sideways ROMs…** loads a user-supplied 8K or 16K ROM image into any
  bank not used by the machine's built-in ROMs, like fitting a chip in a
  spare socket or loading sideways RAM. 8K images are mirrored in the 16K
  bank.
- The header is checked the way the MOS does: the copyright pointer at
  byte 7 must point at `\0(C)`. The title and version are shown in the
  bank list.
- ROMs are kept per machine in app storage (`files/sideways/m<machine>/`)
  and reapplied whenever that machine's ROMs are loaded. Loading or
  removing one does a CTRL+BREAK so the MOS rebuilds its ROM table.
- No ROMs are bundled or downloaded.
- **Tested** with a hand-written test ROM (no third-party ROM):
  - Model B bank 13: `*HELP` shows it, and it survives an app restart.
  - A text file is refused; Remove works.
  - Master bank 4 (sideways RAM): `*ROMS` lists it.

### Settings, display, speed and saving to disc

- **Settings screen** with Display, Speed, and Keyboard and mouse sections.
  The PC-style letters and mouse switches moved there from the menu.
- **Display:**
  - **Trim unused borders** shows the area the program draws on (smoothed
    over half a second, with a small margin).
  - **Keep picture shape** draws it at the BBC's 4:3 proportions instead
    of stretching it.
  - **CRT look** is an optional shader with scanlines, curvature and
    vignette, falling back to the plain picture if it can't be compiled.
- **Fast-forward** (hold the toolbar button or R2) runs at 2×, 4× or 8×,
  presenting only every Nth frame, since presenting waits for the display.
  **Rewind** (hold, or L2) keeps a snapshot every emulated second (the last
  10, about 4 MB) and steps back once every 250 ms. Its history is cleared
  when the game, tape, machine or saved state changes. Sound is muted
  during both.
- **Type a command…** types a line from Android's keyboard.
- **Lower case on the Model B and B+:**
  - With CAPS LOCK on, OS 1.20 and 2.00 ignore SHIFT for letters; jsbeeb
    behaves the same. Typed and pasted text came out in capitals.
  - Beebdroid now turns CAPS LOCK off while typing lower case and restores
    it afterwards.
  - The earlier README claim that SHIFT gives lower case with CAPS LOCK on
    is true only on the Master.
- **Saving to disc:**
  - `ssd_writeback` was a TODO from 2012, so disc writes never reached the
    image and were lost once the drive moved to another track.
  - Tracks are now written back into a full-size in-memory image (200 KB,
    or 400 KB double-sided). The image is saved to its file about 2 seconds
    after a change, when the app goes to the background, and before
    another disc is inserted.
  - Double-sided track reads are bounds-checked, since a short `.dsd`
    could previously be read past its end.
- **New blank disc** (an empty 80-track DFS disc) and **Share → Save disk
  to device…**.
- **Tested on the emulator:**
  - Trimming and shape: Boffin and Chuckie Egg, in portrait and landscape.
  - Fast-forward: BBC `TIME` advanced 1,278 in about 3.7 s, against 382
    at normal speed.
  - Rewind: `TIME` went from 4204 back to 3804.
  - Typing: `abcDEF Hello` typed exactly on a Model B.
  - Saving: `SAVE "TEST"` to a blank disc, the file checked on the device,
    then `CHAIN"TEST"` after a force-stop and reload.
  - Export to Downloads.
  - No regressions: all three machines still boot, and Repton 3, Elite and
    Starquake load.

### Custom game controls and launcher support

- **Game controls** (`CustomControls`): per-game layouts.
  - Each layout has four directions and four buttons, each set to a BBC
    key, and is saved per disk key.
  - A layout becomes an ordinary `ControllerInfo`, so it drives both the
    on-screen controls and gamepads (D-pad/stick and A, B, X, Y).
  - Saving a layout with no disk loaded sets the user's default for games
    without a built-in layout.
- **Launchers:**
  - Intent extra `machine` (and `machine=`/`model=` in play links) chooses
    the machine; jsbeeb model names are accepted.
  - Extra `launcher` makes BACK return to the launcher.
  - A game a launcher has already sent is reused, which keeps disc saves.
  - SELECT+START or MODE opens the menu.
  - Ready-made ES-DE (`es_find_rules.xml`, `es_systems.xml`) and Daijishō
    (`BBCMicro.json`) configs are in `docs/launchers`.
- **Fixed:** a crash when a launcher or link chose the machine before the
  emulator thread had started.
- **Tested on the emulator:**
  - Editing the default layout changes the on-screen button immediately;
    the on-screen button and gamepad A both type the chosen key.
  - A play link with `machine=master` and `launcher=true` switched to the
    Master and booted the game, and BACK returned to the home screen.
  - A content-URI launch with `machine=b` imported and booted the game; a
    relaunch reused the copy (same modification time).
  - SELECT+START opened the menu.
  - Not tried inside ES-DE or Daijishō themselves, or on a handheld.

### Serial link (RS423 over Wi-Fi)

- **Native (`tape.c`):** the 6850 ACIA and serial ULA, previously used only
  for tapes, now drive the RS423 port when a link is connected.
  - Bytes the BBC sends go to an out buffer; bytes from the other end wait
    in an in buffer until the ACIA is free.
  - Both directions run at the baud rates set with `*FX 7`/`*FX 8`.
  - Incoming bytes are held while the OS raises RTS (its input buffer is
    full), so nothing is lost.
  - With no link connected, behaviour is unchanged.
  - JNI: `bbcSerialConnect`, `bbcSerialTake` and `bbcSerialGive`, called once
    a frame on the emulator thread.
- **Java (`SerialLink`):** plain TCP on port 6502, with no framing, exactly
  the bytes that would travel along a cable.
  - One device hosts and advertises `_beebdroid._tcp` on the local network;
    the other picks it from a list or types its address.
  - The link lasts for the app process, so it survives rotation.
  - Socket threads never touch the emulator.
- **Android 17:** declares and requests `ACCESS_LOCAL_NETWORK`, which apps
  targeting SDK 37 need for any local-network traffic.
- **Menu:** ⋮ → Serial link… (Host, Join, Stop, Disconnect).
- **Tested on the emulator:**
  - Joined a TCP server on the PC: `*FX 3,1` output arrived.
  - With `*FX 2,1`, BASIC typed from the PC ran.
  - A 200-line, 12 KB program sent in one burst arrived complete;
    `TOP-PAGE` matched the expected 11294 bytes.
  - Hosted, and a Windows client connected through `adb forward`.
  - Closing the other end returned the link to idle.
  - Advertising and the search start and stop cleanly.
  - Not tried between two real devices, so finding a host on Wi-Fi is
    untested.

### Trails: a two-player game for the serial link (`games/trails`)

- An original light-trail duel in BBC BASIC, for one keyboard or two BBCs
  joined by RS423. The two machines run in lockstep, swapping one byte a
  tick, so both screens stay identical.
- `build.mjs` tokenises the program with jsbeeb's tokeniser and writes a
  bootable `.ssd`; `test-link.mjs` joins two jsbeeb BBCs by a virtual cable
  and plays a match.
- **Tested:**
  - Eight jsbeeb link matches with random steering: both machines agreed
    on every round, and their screens matched byte for byte.
  - ESCAPE on one side shows "The other player left the game" on the
    other. One-keyboard mode works.
  - On Beebdroid (Android 17 emulator), RED played a full match over the
    serial link against a small PC program playing CYAN.
  - About 900 bytes stay free in MODE 2 during a match.

## Phase 4 verification (2026-12-07)

**Device:** Android Emulator 37.3.10 on Windows (WHPX). Image
`system-images;android-37.0;google_apis_ps16k;x86_64` (Android 17, API 37,
**16 KB page size**, `getconf PAGE_SIZE` = 16384).

| Check | Result |
|---|---|
| `./gradlew clean assembleDebug`, `assembleRelease`, `lintDebug` | Pass (lint: 0 errors) |
| `compileSdk` / `targetSdk` (aapt2 badging) | 37 / 37 |
| Native libraries 16 KB aligned (`zipalign -c -P 16`) | Pass. The app also runs on the 16 KB-page image |
| App launches without crashing | Pass, after the AudioTrack fix above |
| Boots to BASIC `>` prompt | Pass (`BBC Computer 32K / Acorn DFS / BASIC`) |
| Hardware keyboard | Pass: `PRINT 6+7` gives `13` |
| On-screen touch keyboard | Pass: `P.42` gives `42`, including instant taps |
| Sound | AudioTrack created and *started* (31,250 Hz mono, `USAGE_GAME`); `VDU7` runs. Not heard: the emulator was driven remotely |
| Online catalogue (HTTPS, covers) | Pass |
| Download and boot a game | Pass: Chuckie Egg downloaded, unzipped, auto-booted and reached gameplay |
| Local disk image via system picker | Pass: `Arcadians.zip` from Downloads was imported, unzipped and booted |
| Rotate to landscape | Pass: emulator keeps running, no reset (~48 FPS) |
| Background and resume | Pass: audio stops in background and restarts on resume; emulation continues |
| Freeform window and display resize (foldable-style) | Pass |
| Back with a game loaded | Resets to BASIC; a second Back exits |

Not covered: a physical device, a split-screen pair, audible sound quality,
a real Bluetooth gamepad or keyboard, and `content://` VIEW intents from
another app.

## Known issues and unfinished work

- **Not yet tried on physical hardware**, including a real TV, HDMI or
  cast display, and Bluetooth gamepad or keyboard. Everything above was
  tested on the Android 17 emulator.
- Restoring a save state switches machine, but a game that needs a machine
  other than the selected one still has to be chosen by hand when you
  first load it. The bbcmicro.co.uk compatibility data could do this
  automatically.
- No picture-in-picture auto-enter. PiP is a menu choice, so pressing Home
  pauses as before. Lint suggests `setAutoEnterEnabled`.
- Load Disk is still the original layout under a Material 3 theme. It is
  not a full Material redesign, and it is not navigable with a TV remote's
  D-pad.
- Master ADFS hard discs, the Tube/second processors and Econet are not
  emulated. RS423 works only over the serial link; there is no modem or
  printer emulation.
- 47 lint warnings remain, mostly RTL (`Left`/`Right` in layouts), icon
  densities and accessibility hints on the custom keyboard views.
- The repo mixes CRLF and LF line endings. Edited files keep their original
  style.
- Catalogue check (all 51 games, Model B): every game loads. The Hobbit
  enters a garbage second command after "LOOK."; jsbeeb does exactly the
  same with this disc image, so it is the image, not the emulator.
- The bundled ROMs are Acorn copyright; see the README.
