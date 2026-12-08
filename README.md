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

## Machines

Choose under **⋮ → Machine…** (remembered between sessions):

| Machine | ROMs | Notes |
|---|---|---|
| BBC Model B | OS 1.2, BASIC 2, DFS 0.9 | 8271 disc controller |
| BBC Model B + 64K sideways RAM | as above | banks 4–7 are RAM |
| BBC B+ 64K | OS 2.0, BASIC 2, DFS 2.26 | WD1770, shadow and private RAM (`MODE 128`+) |
| BBC B+ 128K | as above | plus sideways RAM in banks 0, 1, 12, 13 |
| BBC Master 128 | MOS 3.20 (BASIC 4, DFS, ADFS, View, ViewSheet, Edit, Terminal) | 65C02 CPU, CMOS/clock (settings kept), shadow/ANDY/HAZEL |

Tapes: open a `.uef` (or a `.zip` containing one) as you would a disk.
Beebdroid inserts it and types `*TAPE` and `CHAIN""`. Fast tape is on.

## Gamepads

Bluetooth and USB gamepads work without setup:

- **D-pad / left stick:** the game's direction keys, and BBC joystick 1.
- **A / B / X / Y:** the game's action keys, in its on-screen
  controller's order.
- **A, L1, R1:** also joystick fire.
- **START:** SPACE.
- **SELECT:** ESCAPE.
- **R2 / L2 (hold):** fast-forward / rewind.
- **SELECT+START:** open the menu.
- **Game controls…** changes which BBC keys the D-pad and A/B/X/Y press.

## Keyboard and mouse

Under **⋮ → Keyboard and mouse…**:

- **Type a command…** opens a box using your phone's own keyboard (with
  predictions and voice typing). The line is typed into the BBC followed by
  RETURN, which is handy for text adventures.
- **Paste text** types the clipboard into the BBC.
- **Switch keyboard** swaps between the BBC keyboard and the game controls.

Typed and pasted text keeps its capitals and small letters. On the Model B
and B+, which ignore SHIFT for letters while CAPS LOCK is on, Beebdroid turns
CAPS LOCK off while typing lower case and back on afterwards.

In **⋮ → Settings**:

- **PC-style letters:** letters type what's printed on your keyboard
  (`a` is lower case, `A` is upper case), whatever the BBC's CAPS LOCK is
  set to. When this is off, letters behave as on a real BBC.
- **Mouse as joystick:** the mouse pointer's position over the BBC screen
  is joystick 1 (`ADVAL 1`, `ADVAL 2`) and the left button is fire. The
  toolbar and keyboard still work with the mouse.

## Fast-forward and rewind

The toolbar also has shortcuts to **switch between the keyboard and game
controls**, and to **type a command** (**Tt**).

- **Hold ⏩** (in the toolbar, or R2 on a gamepad) to run at 2×, 4× or 8×
  speed, set in Settings. Sound is off while you hold it. Handy for slow
  loading screens.
- **Hold ⏪** (or L2) to go back in time, one second per step, up to 10
  seconds. Let go to carry on from there. It can be turned off in Settings,
  which also frees about 4 MB of memory.

## Game controls

**⋮ → Keyboard and mouse… → Game controls…** sets the controls for the game
in the drive:

- **Left, Right, Up, Down:** the on-screen D-pad, and a gamepad's D-pad
  or left stick.
- **Buttons 1–4:** on-screen buttons, and gamepad **A, B, X, Y**.

Tap a control to choose its BBC key (or "not used"), then **Save**.
**Reset to default** goes back to the game's built-in layout. Each game
keeps its own controls. With no disk loaded, you set your own default,
which applies to every game that has no built-in or saved layout.

## Game launchers (Daijishō, ES-DE) and handhelds

Beebdroid can be started by front-end launchers on Android phones and
handhelds such as Retroid and Anbernic. Install Beebdroid first, then:

- **ES-DE:** copy both files from
  [`docs/launchers/es-de`](docs/launchers/es-de) into the
  `ES-DE/custom_systems` folder and restart ES-DE. Put your `.ssd`, `.dsd`,
  `.uef` or `.zip` files in ES-DE's `bbcmicro` ROMs folder. Beebdroid
  (Model B) becomes the default; the B+ and Master versions are available
  as an alternative emulator per game.
- **Daijishō:** import
  [`docs/launchers/daijisho/BBCMicro.json`](docs/launchers/daijisho/BBCMicro.json)
  as a platform. It is Daijishō's own BBC Micro platform with Beebdroid
  players (Model B, B+ 128K and Master 128) added.

When a launcher starts a game:
- **BACK** returns to the launcher instead of resetting the BBC.
- **SELECT+START** (or a MODE/guide button) opens Beebdroid's menu.
  SELECT on its own is ESCAPE, so the BBC may see one ESCAPE first.
- Things the game saves to disc are kept. Beebdroid reuses its copy of a
  game rather than re-importing it each time.

Launchers and links can choose the machine with an intent extra
`machine` (`b`, `bswram`, `bplus`, `bplus128` or `master`). Add
`launcher` (`true`) to make BACK return to the launcher. Play links accept
`machine=` or jsbeeb's `model=`, for example
`beebdroid://play?disc=…&model=Master`.

## Display

In **⋮ → Settings → Display**:

- **Trim unused borders** (on by default) shows only the part of the screen
  the program draws on, so games with a short display fill the space.
- **Picture shape:**
  - **Taller in portrait** (the default) keeps the BBC's true shape in
    landscape. In portrait it lets the picture be up to 1.6× taller, about
    as the original Beebdroid looked, so wide games aren't tiny.
  - **True shape** always uses the BBC's proportions.
  - **Stretch to fill** uses all the space.
- **CRT look** (off by default) adds scanlines, a slight curve and darker
  edges, like an old TV.

## Saving to disc

Programs can save to the disc in the drive, as on a real BBC (`SAVE`,
`*SAVE`, games saving high scores and so on). Changes are written back to
the disc image a couple of seconds later, when the app goes to the
background, and before another disc is loaded.

- **⋮ → New blank disc** creates an empty 80-track disc ("Blank disc 1",
  2, ...), adds it to your Local disks and puts it in the drive.
- **⋮ → Share… → Save disk to device…** saves a copy of the disc anywhere
  you choose, for example Downloads or a cloud drive. **Share disk** sends
  it to another app.

## Serial link

**⋮ → Serial link…** joins the BBC's RS423 serial port to another
Beebdroid on the same Wi-Fi, like a serial cable between two BBC Micros.

1. On one device choose **Host**. It shows its address and waits.
2. On the other choose **Join**, then pick the host from the list, or tap
   **Enter address** and type the address the host shows.

Programs then use RS423 as on a real BBC: for example `*FX 3,1` copies
output to the other machine, and `*FX 2,1` takes input from it. The speed
follows `*FX 7` and `*FX 8`.

The link sends plain bytes over TCP port 6502, so a PC can join too, for
example with `nc <address> 6502`. On Android 17 and later, Beebdroid asks
for permission to use the local network the first time.

To try it, [Trails](games/trails) is a two-player game for the link:
open `games/trails/trails.ssd` on both devices.

## Sharing, shortcuts and backup

- **⋮ → Share…** shares a screenshot or the loaded disk image, or adds the
  game to your home screen.
- Long-press the Beebdroid icon to jump straight to one of your last four
  games.
- Installed disks, save states and Master CMOS settings are included in
  Android backup and device transfer.

## Big screens and TV

- **Picture-in-picture** (⋮ menu): the BBC keeps running in a small
  window. It also keeps running in split screen.
- **External display:** connect an HDMI or USB-C display, or Miracast, and
  the BBC screen moves to it automatically while your device shows the
  keyboard or controls. Plain screen mirroring also works.
- **Android TV:** Beebdroid appears in the TV launcher. Use a gamepad; on
  the remote, BACK opens the menu.
- Unplugging headphones pauses the game. **⋮ → Pause** does the same.

## Adding sideways ROMs

You can add your own sideways ROMs, such as Wordwise, View or utility ROMs,
as if plugging a chip into a spare socket:

1. Choose **⋮ → Sideways ROMs…**. It lists the banks not used by the
   machine's built-in ROMs. On the Model B + 64K, B+ 128K and Master,
   sideways RAM banks are marked as such.
2. Tap a bank and pick an 8K or 16K ROM image (`.rom`, `.bin`...).
   Beebdroid checks it is a real sideways ROM, loads it and restarts the BBC
   (CTRL+BREAK), so `*HELP` lists it.
3. Tap a loaded bank to replace or remove its ROM.

Each machine keeps its own set, and they are reloaded every time you start
the app or switch machine. Beebdroid doesn't include or download any extra
ROMs; [The BBC Micro ROM Library](https://tobylobster.github.io/rom_library/)
is a good place to find them. Only use ROMs you have the right to use.

## Opening disk images

Beebdroid accepts `.ssd` (single-sided) and `.dsd` (double-sided) DFS disk
images, either plain or inside a `.zip`. Images are copied into app-private
storage and appear under **Installed** in the Load Disk screen. They can
arrive in several ways:

- **Load Disk → Local:** pick a file with the system file picker.
- **Open from another app:** a browser download, file manager or cloud drive
  (`ACTION_VIEW`). Registered MIME types are
  `application/vnd.acorn.disc-image.ssd` and `.dsd` (as served by
  bbcmicro.co.uk), `application/x-acorn-ssd`, and
  `application/octet-stream`, which is how most file managers report
  `.ssd` files.
- **Share to Beebdroid** (`ACTION_SEND`).
- **Play links**, which websites can use to offer "Play in Beebdroid":

  ```
  beebdroid://play?disc=<URL-encoded https:// link to a .ssd, .dsd or .zip>
  ```

  For example,
  `beebdroid://play?disc=https%3A%2F%2Fexample.org%2Fgames%2FElite.ssd`.
  The disk is downloaded (HTTPS only, up to 4 MB), installed and booted.

## Keys

| BBC key | On-screen keyboard | PC / Bluetooth keyboard |
|---|---|---|
| BREAK (soft reset, keeps memory) | Tap **BREAK** | Pause/Break |
| CTRL+BREAK (hard reset) | **Hold BREAK** (0.6 s), or hold CTRL and tap BREAK | Ctrl+Pause/Break |
| SHIFT+BREAK (boot the disk) | Tap SHIFT, then BREAK | Shift+Pause/Break |
| ESCAPE, TAB, CTRL, CAPS LOCK | On screen | Esc, Tab, Ctrl, Caps Lock |
| Cursor keys, COPY | On screen | Arrow keys, End |
| f0–f9 | Red keys | F10 = f0, F1–F9 = f1–f9 |

Android **Back** while a game is loaded also resets to BASIC; a second Back
exits the app.

## Project layout

- `app/src/main/java/com/littlefluffytoys/beebdroid/`: activities, on-screen
  keyboard and controllers, disk and save-state handling
- `app/src/main/java/common/`: networking, image cache and serialisation helpers
- `app/src/main/jni/`: the emulator core in C, built with CMake
  - `6502exec.c`: portable 6502 interpreter (`exec6502`)
  - `6502.c`: memory-mapped I/O, undocumented opcodes, save/load
  - `video.c`, `sysvia.c`, `uservia.c`, `8271.c`, `disc.c`, `ssd.c`,
    `sound.c`, `adc.c`: hardware emulation
  - `tape.c`: serial chip (6850 ACIA, serial ULA): UEF tapes and the
    RS423 serial link
  - `main.c`: JNI entry points and GLES2 rendering
  - `6502asm_arm.S`, `6502asm_x86.S`: the original 32-bit assembly cores,
    kept for reference and no longer built
- `app/src/main/assets/roms/`: BBC OS 1.2, BASIC 2 and Acorn DFS 0.9 ROMs

## Licence

Beebdroid is licensed under the GNU General Public License v2 (see
[LICENSE](LICENSE)). The emulator core is derived from Tom Walker's B-em.
See [NOTICE](NOTICE) for authorship and third-party material.

## ROMs

BBC Micro ROMs are copyright Acorn Computers and included for preservation,
as in the original Beebdroid. They are not covered by the GPL. The Model B
ROMs (OS 1.2, BASIC 2, DFS 0.9) were already in the original app; the B+
and Master ROMs come from B-em's `roms` directory. See `NOTICE`.
