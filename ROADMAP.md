# Beebdroid roadmap

Ideas for after the modernisation port (`modernise-android`). It draws on a
review of related projects, the upstream issue tracker and bbcmicro.co.uk
(December 2026), plus modern Android platform features. Section 1 records
the evidence; sections 2 and 3 are proposals.

## 1. What already exists

### Related projects

| Project | Relationship | Useful to us |
|---|---|---|
| [Isomage73/BeebEm-for-Android](https://github.com/Isomage73/BeebEm-for-Android) (GPL-2.0, May 2026) | **Not a Beebdroid fork.** It is BeebEm C++ with a Kotlin/Compose UI, and briefly named "BeebDroid". It reads our `beebdroid.json` catalogue | **Yes, as a reference design:**<br>• Emulation runs on the GLSurfaceView render thread, paced against the real clock, with a mutex-protected command queue (`app/src/main/cpp/jni/beebem_jni.cpp`, `BeebGLSurfaceView.kt`)<br>• AAudio output<br>• UEF save states<br>• Per-game on-screen joypad presets<br>• bbcmicro.co.uk search<br><br>Its core has Master, B+, 1770, UEF tape and sideways RAM, but the app hard-codes Model B |
| [mcfasa09/bbcmicro](https://github.com/mcfasa09/bbcmicro) (from fiskurgit, 2014–15, GPLv2 per README) | Hard fork of Beebdroid 1.3. Its `jni/*.c` is byte-identical to the 2012 code | **Barely.** Only its hardware-keyboard remap screen (`KeyRemapActivity.java`) is worth a look |
| [sleekweasel/Beebdroid](https://github.com/sleekweasel/Beebdroid) (fork, 107 commits ahead, 2023) | A real fork, linked from upstream issue #4 | **Yes, for features:**<br>• ASCII/direct Bluetooth keyboard mode (`ac65577`, `44d0d7a`)<br>• Mouse/touch via ADVAL (`d20f2f5`, `85ec1dc`)<br>• Save/restore (`f9c4afa`)<br>• RS423 serial console with text inject/capture (`cf410f2`, `8982676`)<br><br>Its 64-bit assembly ports are superseded by our C core. It has no licence file, so ask before copying |

**Licence:** upstream has no LICENSE file, but the native core credits
B-em (Tom Walker, GPL-2.0). We should add a GPLv2 `LICENSE` and a
`NOTICE` crediting B-em and Little Fluffy Toys. BeebEm (GPLv2+) code is
then compatible. jsbeeb (GPL-3.0) is fine for ideas but not for copying
code into a GPLv2-only app.

### Upstream issues ([littlefluffytoys/Beebdroid/issues](https://github.com/littlefluffytoys/Beebdroid/issues), 4 in total)

- **#4 (open), revival and contributions.** sleekweasel offered fixes,
  including Bluetooth. kentonprice (2020, 2023) offered to sign and publish
  to the existing Play listing, `com.littlefluffytoys.beebdroid`. **Talk to
  them before any Play release.**
- **#3 (open), open disk images from bbcmicro.co.uk in Beebdroid**, by file
  type or deep link. Raised by pau1ie, who is linked to the site's source.
- **#2 (closed):** dead support links on the Play listing.
- **#1 (closed):** a 2012 `.gitignore` PR.

### bbcmicro.co.uk (The Complete BBC Games Archive)

**What the research found:**
- **No official API.** The source is public at
  [stardot/bbcmicro.co.uk](https://github.com/stardot/bbcmicro.co.uk).
- **Catalogue:** `ss.php` returns the full catalogue as an HTML table
  (~4,576 rows). Columns include title, publisher, year, genre and A/B/Master
  compatibility.
- **Disk downloads:** URLs look like
  `gameimg/discs/<id>/<file>.ssd`, served as
  `application/vnd.acorn.disc-image.ssd`.
- **"Play" links (jsbeeb):** carry the machine model, per-game key mappings
  (`KEY.x=y`), `tape=` and `coProcessor`.
- **Permissions:** `robots.txt` disallows all crawling and there are no
  published terms. Many titles are commercial. **Ask Stardot and the site
  maintainers before integrating.**

`stairwaytohell.com/beebdroid.json` still works but has been frozen since
2014 (53 games). Keep it only as a fallback.

## 2. Proposed next steps (prioritised)

1. ~~**Licensing**: add LICENSE and NOTICE~~ (done). Still to do: reply on
   #4 about the Play listing.
2. ~~**Open disk images from other apps (closes #3)**~~ (done: VIEW, SEND
   and `beebdroid://play?disc=` links). **Next:** propose to the
   bbcmicro.co.uk maintainers a "Play in Beebdroid" link next to their
   jsbeeb link. Later, accept jsbeeb-style `model=` and `KEY.x=y`
   parameters for per-game key presets.
3. ~~**Emulation thread**~~ (done): move `bbcRun()` off the UI thread. Pace it against
   the real clock and queue input from other threads. Isomage73's design is
   a good model. Use EGL14 or GLSurfaceView at the same time.
4. **bbcmicro.co.uk catalogue (with the maintainers' agreement):**
   - Ship a snapshot of the catalogue, with screenshots.
   - Filter by machine compatibility.
   - Load per-game key mappings as on-screen joypad presets.
   - Report downloads through the site's `count.php`.
5. ~~**Input**~~ (done, including mouse via ADVAL and PC-style letters):
   - Physical gamepads, including analogue sticks mapped to the BBC's
     analogue joystick (ADVAL).
   - An ASCII keyboard mode (type what's printed on your keys) alongside the
     positional mode.
   - Mouse support via ADVAL.
   - Queued text input for pasting.
6. ~~**Save states** with thumbnails~~ (done).
7. **Emulation scope** (done: sideways RAM, UEF tape, 1770, B+, Master 128; not yet: Tube, ADFS hard discs, Econet): 1770 FDC, B+/Master 128, UEF tape,
   sideways RAM. Port these from BeebEm (GPLv2+) or B-em, or switch cores.
   The site's compatibility data shows which games need them.

## 3. Modern Android integrations to consider

Ordered roughly by value against effort.

| Feature | What it gives users | Notes |
|---|---|---|
| ~~**Bluetooth and USB gamepads**~~ (done) | Play games with a controller | `InputDevice.SOURCE_GAMEPAD`/`JOYSTICK` and `onGenericMotionEvent` for the sticks. Map the D-pad and buttons to per-game keys, and analogue sticks to BBC joystick channels (`adc.c`). Hot-plug via `InputManager.InputDeviceListener` |
| **Bluetooth and USB keyboards** | A full BBC keyboard | Already works positionally. Add an ASCII mode, a full BBC key map (f-keys, COPY, BREAK, £, CAPS LOCK), and a `onProvideKeyboardShortcuts` list for the system keyboard-shortcut helper |
| ~~**TV out / external displays**~~ (done: Presentation) | BBC on the big screen, phone as keyboard or controller | Use the `Presentation` API on a secondary display (HDMI, USB-C, or Android's connected-display/desktop mode) to render the BBC screen full-size, while the phone shows the keyboard or controller. Plain Chromecast screen mirroring already works. A real **Google Cast** experience would need a Cast receiver app streaming video, which is heavy and high-latency for a live emulator, so prefer Presentation plus system casting |
| **Android TV / Google TV** (launcher entry, banner and BACK-for-menu done; D-pad-navigable disk browser still to do) | Couch play with a gamepad | Leanback launcher category, TV banner, a D-pad-navigable disk browser, and controller-only operation |
| **Large screens, foldables, ChromeOS and desktop windowing** | Side-by-side BBC screen and keyboard | Freeform and resize already work. Add a two-pane layout for wide windows, mouse and hover support, and hide the on-screen keyboard when a physical one is attached |
| ~~**Home-screen game shortcuts**~~ (done) | One tap to a favourite game | `ShortcutManagerCompat` pinned and dynamic shortcuts, with the cover art as the icon |
| ~~**Sharing**~~ (done; save-state export not yet) | Swap disks and show off | Share a screenshot (`FileProvider` + `ACTION_SEND`), share or export disk images and save states, and receive `.ssd` files via `ACTION_SEND` |
| ~~**Backup and sync**~~ (done: Auto Backup; SAF export not yet) | Keep saves across devices | Auto Backup rules for save states and the installed-disk index (move it out of the cache dir first). Optional export to Drive or another location via SAF |
| ~~**Audio**~~ (done: focus, noisy pause, low-latency AudioTrack rather than Oboe) | Lower latency, plays nicely with other apps | AAudio/Oboe output, audio focus handling, and pause on headphone unplug (`ACTION_AUDIO_BECOMING_NOISY`) |
| ~~**Game Mode and performance**~~ (done) | Smoother on throttled phones | Declare `appCategory="game"` and the Game Mode config; use the Performance Hint API (ADPF) on the emulation thread |
| ~~**Picture-in-picture**~~ (done; no auto-enter or play/pause action yet) | Keep a demo or game visible while multitasking | `enterPictureInPictureMode` with a play/pause action |
| **Haptics** | Better-feeling on-screen keys | `performHapticFeedback` on key presses, with a setting to turn it off |
| **Material 3 / Compose UI** (Material 3 theme, dialogs, menus and a Settings screen done; Compose rebuild of Load Disk not done) | A modern, accessible UI | Rebuild the disk browser, settings and dialogs, replacing FragmentTabHost and the platform dialog theme. Keep the custom keyboard views. TalkBack labels for all controls |

## 4. From StarDot requests (December 2026)

Done: fast-forward, rewind, CRT look, picture shape and border trimming,
a command box for text adventures, saving to disc with blank discs and
export, a Settings screen, and user-supplied sideways ROMs.

Still open:
- **Custom keys per game:** the most requested feature in 2014. Assign
  on-screen and gamepad buttons to BBC keys, saved per game. Later, read
  bbcmicro.co.uk's per-game `KEY.x=y` mappings.
- **Retro handhelds and launchers:** Daijishō and ES-DE setups, and
  letting the launcher choose the machine (SuperBadger99 and Stainy in the
  "Please could someone build a new beebdroid" thread).
