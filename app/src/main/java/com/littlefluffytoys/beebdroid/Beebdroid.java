package com.littlefluffytoys.beebdroid;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import javax.microedition.khronos.egl.EGL10;
import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.egl.EGLContext;
import javax.microedition.khronos.egl.EGLDisplay;
import javax.microedition.khronos.egl.EGLSurface;
import javax.microedition.khronos.opengles.GL10;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResult;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.lifecycle.ViewModelProvider;

import com.littlefluffytoys.beebdroid.ControllerInfo.TriggerAction;

import common.Utils;

import android.app.Activity;
import android.app.AlertDialog;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.content.DialogInterface.OnDismissListener;
import android.content.Intent;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.util.Log;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.View.OnClickListener;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;
import android.graphics.Bitmap;
import android.graphics.Rect;


public class Beebdroid extends AppCompatActivity
{
	private static final String TAG="Beebdroid";
	public static boolean use25fps = false;
	private enum KeyboardState {KEYBOARD, CONTROLLER, NONE};

	Model model;
	DiskInfo diskInfo;
	int last_trigger;
	AudioTrack audio;
	ByteBuffer audiobuff;
	Handler handler = new Handler(Looper.getMainLooper());
	EmulatorState state;
	private ActivityResultLauncher<Intent> loadDiskLauncher;
	private ActivityResultLauncher<String[]> romPicker;
	private ActivityResultLauncher<String> diskExporter;
	/** Machine and bank the ROM being picked is for. */
	private int pendingRomMachine = -1, pendingRomBank = -1;
	private OnBackPressedCallback backCallback;
	BeebView beebView;
	Keyboard keyboard;
	ControllerView controller;
	/** Drives the native emulator on its own thread (see EmulatorThread). */
	EmulatorThread emu;
	/** Bluetooth / USB gamepad input. */
	final Gamepad gamepad = new Gamepad(this);
	private volatile boolean audioMuted;
	private android.media.AudioFocusRequest audioFocusRequest;
	int fps, skipped;
	TextView tvFps;
	private KeyboardState keyboardShowing = KeyboardState.KEYBOARD;
	ControllerInfo currentController;
	boolean isXperiaPlay;

	// Load our native library
	static {
		System.loadLibrary("bbcmicro");
	}

	// JNI interface
	public native void bbcInit(ByteBuffer mem, ByteBuffer roms, ByteBuffer audiob, int flags);
	public native void bbcBreak(int flags);
	public native void bbcPressBreak(int flags);
	public native void bbcExit();
	public native int bbcRun();
	public native int bbcInitGl(int width, int height);
	public native void bbcLoadDisc(ByteBuffer disc, int autoboot, int doubleSided);
	public native void bbcSetTriggers(short[] pc_triggers);
	public native void bbcKeyEvent(int scancode, int flags, int down);
	public native int bbcSerialize(byte[] buffer);
	public native void bbcDeserialize(byte[] buffer);
	public native int bbcGetThumbnail(Bitmap bmp);
	public native void bbcSetJoystick(int stick, int x, int y, int fire);
	public native void bbcSetMachine(int machine, int swramMask);
	public native boolean bbcLoadTape(String path);
	public native void bbcSetFastTape(int fast);
	public native void bbcSetCmos(byte[] data);
	public native void bbcGetCmos(byte[] data);
	public native int bbcPeek(int addr);
	/** 1 if the disc has been written to since the last call. */
	public native int bbcTakeDiscChanged();
	/** Display options: 1 = trim borders, 2 = keep shape, 4 = CRT look, 8 = taller in portrait. */
	public native void bbcSetDisplay(int flags);
	/** RS423 serial link (see SerialLink): emulator thread only. */
	public native void bbcSerialConnect(int connected);
	public native int bbcSerialTake(byte[] out);
	public native int bbcSerialGive(byte[] in, int length);

	long time_fps;

	/** Called on the emulator thread after each 1/50s frame. */
	void onFrame(final int trigger) {
		emuFrame++;
		if (emuFrame % 100 == 0) {
			saveDiscIfChanged();         // about every 2 seconds
		}
		if (emuFrame % REWIND_EVERY_FRAMES == 0 && emu != null
				&& emu.isRewindEnabled() && !emu.isRewinding()) {
			recordRewind();
		}
		if (pcLetters && (emuFrame % 5) == 0) {
			capsLockOff = (bbcPeek(0x25A) & 0x10) != 0;
		}
		if (!keyFifo.isEmpty()) {
			processKeyFifo();
		}
		serialLink.pump(this);
		if (trigger != last_trigger) {
			last_trigger = trigger;
			handler.post(() -> {
				ControllerInfo info = controller.controllerInfo;
				if (info != null && info.triggers != null && trigger > 0 && info.triggers.size() >= trigger) {
					Log.d("Trigger!", "PC hit trigger " + trigger);
					onTriggerFired(info.triggers.get(trigger - 1));
				}
			});
		}
	}

	/** Run a native call on the emulator thread (or directly before it exists). */
	void onEmu(Runnable r) {
		if (emu != null && emu.isAlive()) {
			emu.post(r);
		} else {
			r.run();
		}
	}

	/** Run a native call on the emulator thread and wait for its result. */
	<T> T onEmuWait(java.util.concurrent.Callable<T> c) {
		if (emu != null && emu.isAlive()) {
			return emu.call(c);
		}
		try {
			return c.call();
		} catch (Exception e) {
			throw new RuntimeException(e);
		}
	}

	/** BBC analogue joystick: x, y in -127..127 (left/up negative). */
	void setJoystick(final int stick, final int x, final int y, final boolean fire) {
		onEmu(() -> bbcSetJoystick(stick, x, y, fire ? 1 : 0));
	}

	ControllerInfo currentControllerInfo() {
		return currentController;
	}

	@Override
	public boolean onGenericMotionEvent(MotionEvent event) {
		if (Gamepad.isJoystickMotion(event) && gamepad.onMotion(event)) {
			return true;
		}
		return super.onGenericMotionEvent(event);
	}

	// ---- Mouse as joystick ---------------------------------------------
	// With "Mouse as joystick" on, the mouse pointer's position over the BBC
	// screen is BBC joystick 1 (ADVAL 1 / 2) and the left button is fire,
	// like BeebEm's analogue "mousestick".
	private boolean mouseJoystick;
	private boolean mouseFire;
	private int mouseX, mouseY;

	@Override
	public boolean dispatchGenericMotionEvent(MotionEvent event) {
		return onMouse(event) || super.dispatchGenericMotionEvent(event);
	}

	@Override
	public boolean dispatchTouchEvent(MotionEvent event) {
		return onMouse(event) || super.dispatchTouchEvent(event);
	}

	private boolean onMouse(MotionEvent e) {
		if (!mouseJoystick || beebView == null || !e.isFromSource(InputDevice.SOURCE_MOUSE)) {
			return false;
		}
		// Touch-path DOWN/MOVE mean the button is held (some mice report no button state)
		int action = e.getActionMasked();
		boolean fire = (e.getButtonState() & MotionEvent.BUTTON_PRIMARY) != 0
				|| action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE;
		int[] loc = new int[2];
		beebView.getLocationInWindow(loc);
		float x = e.getX() - loc[0], y = e.getY() - loc[1];
		int w = beebView.getWidth(), h = beebView.getHeight();
		boolean inside = w > 0 && h > 0 && x >= 0 && y >= 0 && x < w && y < h;
		if (!inside && !mouseFire) {
			return false;           // let the mouse use the toolbar and keyboard
		}
		if (inside) {
			mouseX = Math.max(-127, Math.min(127, Math.round((2f * x / w - 1) * 127)));
			mouseY = Math.max(-127, Math.min(127, Math.round((2f * y / h - 1) * 127)));
		}
		mouseFire = fire;
		setJoystick(0, mouseX, mouseY, fire);
		return true;
	}

	/** Fast-forward multiplier from Settings. */
	private int fastForwardSpeed = 4;

	// ---- Fast-forward and rewind ---------------------------------------
	// Rewind keeps a snapshot of the machine every emulated second (the last
	// 10, about 4 MB). Holding rewind restores them one by one, newest first;
	// releasing carries on from there. The history is cleared whenever the
	// game, tape, machine or saved state changes. Emulator thread only.

	private static final int REWIND_SLOTS = 10;
	private static final int REWIND_EVERY_FRAMES = 50;
	private final byte[][] rewindBuf = new byte[REWIND_SLOTS][];
	private int rewindHead, rewindCount;

	private void recordRewind() {
		int i = rewindHead;
		if (rewindBuf[i] == null) {
			rewindBuf[i] = new byte[SavedGameInfo.MACHINE_STATE_MAX];
		}
		if (bbcSerialize(rewindBuf[i]) > 0) {
			rewindHead = (i + 1) % REWIND_SLOTS;
			rewindCount = Math.min(REWIND_SLOTS, rewindCount + 1);
		}
	}

	/** One step back: restore the newest snapshot and draw a frame of it. */
	void rewindStep() {
		if (rewindCount == 0) {
			return;                      // nothing older to go back to
		}
		rewindHead = (rewindHead - 1 + REWIND_SLOTS) % REWIND_SLOTS;
		rewindCount--;
		bbcDeserialize(rewindBuf[rewindHead]);
		onFrame(bbcRun());
	}

	void clearRewind() {
		rewindHead = rewindCount = 0;
		// May run before the emulator thread exists (e.g. a launcher starting us)
		if (emu != null && !emu.isRewindEnabled()) {
			java.util.Arrays.fill(rewindBuf, null);
		}
	}

	void setFastForward(boolean on) {
		emu.setSpeed(on ? fastForwardSpeed : 1);
	}

	void setRewinding(boolean on) {
		emu.setRewinding(on);
	}

	/** Gamepad SELECT+START (or the MODE/guide button) opens the menu. */
	void openMenuFromGamepad() {
		View menu = findViewById(R.id.btnMenu);
		if (menu != null) {
			onMenuClicked(menu);
		}
	}

	/** Hold-to-use buttons for fast-forward and rewind. */
	@android.annotation.SuppressLint("ClickableViewAccessibility")
	private void setUpSpeedButtons() {
		View ff = findViewById(R.id.btnFastForward);
		View rw = findViewById(R.id.btnRewind);
		if (ff != null) {
			ff.setOnTouchListener((v, e) -> holdButton(v, e, this::setFastForward));
		}
		if (rw != null) {
			rw.setOnTouchListener((v, e) -> holdButton(v, e, this::setRewinding));
		}
	}

	private static boolean holdButton(View v, MotionEvent e, java.util.function.Consumer<Boolean> action) {
		switch (e.getActionMasked()) {
			case MotionEvent.ACTION_DOWN:
				v.setPressed(true);
				action.accept(true);
				return true;
			case MotionEvent.ACTION_UP:
			case MotionEvent.ACTION_CANCEL:
				v.setPressed(false);
				action.accept(false);
				if (e.getActionMasked() == MotionEvent.ACTION_UP) {
					v.performClick();
				}
				return true;
			default:
				return true;
		}
	}

	/** Reads the Settings screen's choices (called on start and on return from Settings). */
	private void applySettings() {
		boolean mouse = UserPrefs.getMouseJoystick(this);
		if (!mouse && mouseFire) {
			mouseFire = false;
			setJoystick(0, 0, 0, false);
		}
		mouseJoystick = mouse;
		pcLetters = UserPrefs.getPcLetters(this);
		String shape = UserPrefs.getPictureShape(this);
		final int display = (UserPrefs.getTrimBorders(this) ? 1 : 0)
				| ("stretch".equals(shape) ? 0 : 2)
				| ("portrait".equals(shape) ? 8 : 0)
				| (UserPrefs.getCrtEffect(this) ? 4 : 0);
		onEmu(() -> bbcSetDisplay(display));
		fastForwardSpeed = UserPrefs.getFastForwardSpeed(this);
		emu.setRewindEnabled(UserPrefs.getRewind(this));
		View rw = findViewById(R.id.btnRewind);
		if (rw != null) {
			rw.setVisibility(emu.isRewindEnabled() ? View.VISIBLE : View.GONE);
		}
	}

	/** "Type a command": types a line with the phone's own keyboard (handy for adventures). */
	private void typeCommand() {
		final android.widget.EditText input = new android.widget.EditText(this);
		input.setSingleLine(true);
		input.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEND);
		input.setHint(R.string.type_command_hint);
		android.widget.FrameLayout box = new android.widget.FrameLayout(this);
		int pad = (int) dp(20);
		box.setPadding(pad, (int) dp(8), pad, 0);
		box.addView(input);
		final androidx.appcompat.app.AlertDialog dialog = new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
				.setTitle(R.string.menu_type_command)
				.setView(box)
				.setPositiveButton(R.string.type_command_send, (d, w) -> sendCommand(input.getText().toString()))
				.setNegativeButton(android.R.string.cancel, null)
				.create();
		input.setOnEditorActionListener((v, actionId, event) -> {
			sendCommand(input.getText().toString());
			dialog.dismiss();
			return true;
		});
		dialog.setOnShowListener(d -> {
			input.requestFocus();
			dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
		});
		dialog.show();
	}

	private void sendCommand(String text) {
		// Typed as the user wrote it, then RETURN
		typeText(text.replace('\n', ' ') + "\n");
	}

	/** Thread-safe wrappers used by SavedGameInfo. */
	int serializeMachine(byte[] buffer) {
		Integer n = onEmuWait(() -> bbcSerialize(buffer));
		return (n != null) ? n : 0;
	}

	int getThumbnail(Bitmap bmp) {
		Integer n = onEmuWait(() -> bbcGetThumbnail(bmp));
		return (n != null) ? n : 0;
	}

	/**
	 * The BREAK key (soft reset). With ctrl: Ctrl+BREAK (hard reset).
	 * With shift: SHIFT+BREAK (boot the disc).
	 */
	public void pressBreak(boolean ctrl, boolean shift) {
		final int flags = (ctrl ? 1 : 0) | (shift ? 2 : 0);
		onEmu(() -> bbcPressBreak(flags));
		if (ctrl) {
			Toast.makeText(this, "CTRL+BREAK", Toast.LENGTH_SHORT).show();
		}
	}

	/**
	 * Route keys that map to BBC keys straight to the emulator, before any
	 * focused view sees them. Otherwise, with a hardware or Bluetooth
	 * keyboard, ENTER/SPACE "click" the focused toolbar button.
	 */
	@Override
	public boolean dispatchKeyEvent(KeyEvent event) {
		int keycode = event.getKeyCode();
		int action = event.getAction();
		if (keycode == KeyEvent.KEYCODE_MENU) {
			if (action == KeyEvent.ACTION_UP) {
				onMenuClicked(findViewById(R.id.btnMenu));
			}
			return true;
		}
		if (keycode == KeyEvent.KEYCODE_BREAK) {
			// Pause/Break on a PC or Bluetooth keyboard
			if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
				pressBreak(event.isCtrlPressed(), event.isShiftPressed());
			}
			return true;
		}
		if (Gamepad.isGamepadKey(event) && gamepad.onKey(event)) {
			return true;
		}
		if (isXperiaPlay && action != KeyEvent.ACTION_MULTIPLE
				&& onXperiaKey(keycode, event, action == KeyEvent.ACTION_DOWN ? 1 : 0)) {
			return true;
		}
		if (action == KeyEvent.ACTION_DOWN) {
			if (event.getRepeatCount() > 0) {
				// The BBC OS does its own auto-repeat
				return physicalKeys.indexOfKey(keycode) >= 0 || super.dispatchKeyEvent(event);
			}
			int code = bbcCodeFor(event);
			if (code != NO_BBC_KEY) {
				physicalKeys.put(keycode, code);
				bbcKey(code, (shiftDown || event.isShiftPressed()) ? 1 : 0, 1);
				// Consume it: otherwise ENTER/SPACE also "click" whichever
				// view has focus (e.g. the Load Disk button)
				return true;
			}
		} else if (action == KeyEvent.ACTION_UP) {
			int idx = physicalKeys.indexOfKey(keycode);
			if (idx >= 0) {
				int code = physicalKeys.valueAt(idx);
				physicalKeys.removeAt(idx);
				if (code == BeebKeys.BBCKEY_SHIFT) {
					shiftDown = false;
				}
				bbcKey(code, (shiftDown || event.isShiftPressed()) ? 1 : 0, 0);
				return true;
			}
		}
		return super.dispatchKeyEvent(event);
	}

	/** Map letters by the character typed instead of BBC key position. */
	private volatile boolean pcLetters;
	/** BBC CAPS LOCK off (read from the OS by the emulator thread). */
	private volatile boolean capsLockOff;

	/** Physical keys currently down: Android keycode -> BBC code sent. */
	private final android.util.SparseIntArray physicalKeys = new android.util.SparseIntArray();

	/**
	 * Maps a physical key press to a BBC key code. Printable symbols are
	 * mapped by character (so ':' on a PC keyboard gives the BBC ':' key,
	 * even though it is SHIFT+; on a PC); letters, digits and SHIFT are
	 * positional so games can use them as controls.
	 */
	private int bbcCodeFor(KeyEvent event) {
		int keycode = event.getKeyCode();
		if (keycode == KeyEvent.KEYCODE_SHIFT_LEFT || keycode == KeyEvent.KEYCODE_SHIFT_RIGHT) {
			shiftDown = true;
			return BeebKeys.BBCKEY_SHIFT;
		}
		int uc = event.getUnicodeChar();
		if (pcLetters && uc < 128 && Character.isLetter(uc)) {
			// PC-style letters: 'a' types a, 'A' types A, whatever the BBC's
			// CAPS LOCK is set to
			int code = BbcCharMap.codeFor((char) uc);
			if (code != NO_BBC_KEY) {
				if (!capsLockOff && Character.isLowerCase(uc)) {
					// Only the Master gives lower case for SHIFT+letter with
					// CAPS LOCK on, so turn CAPS LOCK off, as a person would
					tapCapsLock();
					capsLockOff = true;
				}
				return capsLockOff ? (code ^ 0x300) : code;
			}
		}
		if (uc > ' ' && !Character.isLetterOrDigit(uc)) {
			int code = BbcCharMap.codeFor((char) uc);
			if (code != NO_BBC_KEY) {
				return code;
			}
		}
		return lookup(keycode);
	}

	/** Minimum time the "tap the screen" CTRL+SPACE is held. */
	private static final long MIN_KEY_HOLD_MS = 60;

	/**
	 * Press or release a BBC key. Used by the physical keyboard, the
	 * on-screen keyboard and controllers, gamepads and typed text.
	 */
	public void bbcKey(int code, int shift, int down) {
		if (code == BeebKeys.BBCKEY_BREAK) {
			return; // not in the key matrix; see pressBreak()
		}
		// Codes may carry 0x100 (needs SHIFT) or 0x200 (needs no SHIFT), e.g.
		// '*' is SHIFT+':' on a BBC. The SHIFT state passed to the native code
		// is the state to leave the BBC's SHIFT key in after this event.
		int sc = code & 0xff;
		int shiftAfter = shift;
		if (code == BeebKeys.BBCKEY_SHIFT) {
			shiftAfter = down;                       // the SHIFT key itself (matrix 0x00)
		} else if ((code & 0x100) != 0 && down != 0) {
			shiftAfter = 1;
		} else if ((code & 0x200) != 0 && down != 0) {
			shiftAfter = 0;
		}
		sendKey(sc, shiftAfter, down);
	}

	/** Sends a key event to the emulator thread. */
	private void sendKey(final int scancode, final int flags, final int down) {
		onEmu(() -> queueKey(scancode, flags, down));
	}

	// ---- Emulator-thread key queue -------------------------------------
	// Key events are applied in order, with two rules so the BBC OS keyboard
	// scan (every 10ms, with 2-key rollover) always sees them:
	//  - a key is held for at least MIN_KEY_FRAMES emulated frames;
	//  - a key press never happens in the same frame as a key release
	//    (otherwise e.g. I then N, which share a matrix column, merge).
	// A press that doesn't follow a release in the same frame applies at
	// once, so games still get simultaneous keys with no added latency.
	private static final int MIN_KEY_FRAMES = 3;
	private int emuFrame;
	private int lastKeyUpFrame = Integer.MIN_VALUE / 2;
	private final android.util.SparseIntArray keyDownFrame = new android.util.SparseIntArray();
	private final android.util.SparseIntArray keyUpFrame = new android.util.SparseIntArray();
	private final java.util.ArrayDeque<int[]> keyFifo = new java.util.ArrayDeque<>();

	private void queueKey(int scancode, int flags, int down) {
		keyFifo.add(new int[] {scancode, flags, down});
		processKeyFifo();
	}

	private void processKeyFifo() {
		int[] e;
		while ((e = keyFifo.peek()) != null) {
			if (e[2] != 0) {
				if (lastKeyUpFrame == emuFrame) {
					return;                      // wait for the next frame
				}
				// Pressing the same key again (double letters, e.g. "DOOR"):
				// leave it up for a few frames first, or programs that scan
				// the keyboard themselves (The Hobbit) see one long press
				int releasedAt = keyUpFrame.get(e[0], Integer.MIN_VALUE / 2);
				if (emuFrame - releasedAt < MIN_KEY_FRAMES) {
					return;
				}
				keyDownFrame.put(e[0], emuFrame);
				bbcKeyEvent(e[0], e[1], 1);
			} else {
				int pressedAt = keyDownFrame.get(e[0], Integer.MIN_VALUE / 2);
				if (emuFrame - pressedAt < MIN_KEY_FRAMES) {
					return;                      // hold it a little longer
				}
				bbcKeyEvent(e[0], e[1], 0);
				lastKeyUpFrame = emuFrame;
				keyUpFrame.put(e[0], emuFrame);
			}
			keyFifo.poll();
		}
	}

	/**
	 * Types text into the BBC (disk boot commands, "Paste text").
	 * Newlines become RETURN.
	 */
	void typeText(String text) {
		// OS keyboard status (&25A): bit 4 clear = CAPS LOCK on. Letters are
		// mapped for CAPS LOCK on; if it is off, swap their SHIFT state.
		Integer status = onEmuWait(() -> bbcPeek(0x25A));
		boolean capsOff = status != null && (status & 0x10) != 0;
		// With CAPS LOCK on, only the Master's OS gives lower case for
		// SHIFT+letter; OS 1.20 (Model B) and 2.00 (B+) ignore SHIFT. So for
		// lower case, turn CAPS LOCK off while typing and back on afterwards.
		boolean toggled = false;
		if (!capsOff && hasLowerCase(text)) {
			tapCapsLock();
			capsOff = toggled = true;
		}
		for (char ch : text.replace("\r\n", "\n").toCharArray()) {
			int code = BbcCharMap.codeFor(ch);
			if (code == NO_BBC_KEY) {
				continue;
			}
			if (capsOff && Character.isLetter(ch)) {
				code ^= 0x300;      // 0x100 (SHIFT) <-> 0x200 (no SHIFT)
			}
			bbcKey(code, 0, 1);
			bbcKey(code, 0, 0);
		}
		if (toggled) {
			tapCapsLock();
		}
	}

	private static boolean hasLowerCase(String s) {
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (c >= 'a' && c <= 'z') {
				return true;
			}
		}
		return false;
	}

	private void tapCapsLock() {
		bbcKey(BeebKeys.BBCKEY_CAPS, 0, 1);
		bbcKey(BeebKeys.BBCKEY_CAPS, 0, 0);
	}

	/** "Paste text" menu item: types the clipboard contents. */
	private void pasteClipboard() {
		android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
		if (cm == null || !cm.hasPrimaryClip() || cm.getPrimaryClip().getItemCount() == 0) {
			Toast.makeText(this, "Clipboard is empty", Toast.LENGTH_SHORT).show();
			return;
		}
		CharSequence text = cm.getPrimaryClip().getItemAt(0).coerceToText(this);
		if (TextUtils.isEmpty(text)) {
			Toast.makeText(this, "Clipboard is empty", Toast.LENGTH_SHORT).show();
			return;
		}
		typeText(text.toString());
	}

	//
	// onXperiaKey
	//
	private boolean onXperiaKey(int keycode, KeyEvent event, int isDown) {
		if (keycode==KeyEvent.KEYCODE_BACK && !event.isAltPressed()) return false;
		ControllerInfo.KeyInfo info = controller.controllerInfo.keyinfosMappedByAndroidKeycode.get(keycode);
		if (info != null) {
			bbcKey(info.scancode, shiftDown?1:0, isDown);
			return true;
		}
		return false;
	}

	private void  onTriggerFired(TriggerAction triggerAction) {
		//if (triggerAction instanceof TriggerActionSetController) {
		//	TriggerActionSetController actionSetController = (TriggerActionSetController)triggerAction;
		//	setController(actionSetController.controllerInfo);
		//}
	}


	@Override
	public void onCreate(Bundle savedInstanceState)
	{
		super.onCreate(savedInstanceState);

		use25fps = Build.DEVICE.equals("bravo");

		//Log.d("Build", "Its a " + Build.DEVICE);

		setContentView(R.layout.activity_beebdroid);

		DPI_MULT = getResources().getDisplayMetrics().density;
		DP_SCREEN_WIDTH = getResources().getDisplayMetrics().widthPixels;

		// Detect the Xperia Play, for which we do special magic
		if (Build.DEVICE.equalsIgnoreCase("R800i") || Build.DEVICE.equalsIgnoreCase("zeus")) {
			isXperiaPlay = true;
		}

		// Find UI bits and wire things up
		beebView = (BeebView)findViewById(R.id.beeb);
		keyboard = (Keyboard)findViewById(R.id.keyboard);
		keyboard.beebdroid = this;
		controller = (ControllerView)findViewById(R.id.controller);
		controller.beebdroid = this;

		// Emulator state survives configuration changes in a ViewModel
		state = new ViewModelProvider(this).get(EmulatorState.class);
		romPicker = registerForActivityResult(
				new ActivityResultContracts.OpenDocument(), this::onRomPicked);
		diskExporter = registerForActivityResult(
				new ActivityResultContracts.CreateDocument("application/octet-stream"), this::onDiskExportChosen);
		loadDiskLauncher = registerForActivityResult(
				new ActivityResultContracts.StartActivityForResult(),
				(ActivityResult result) -> onLoadDiskResult(result.getResultCode(), result.getData()));
		backCallback = new OnBackPressedCallback(false) {
			@Override
			public void handleOnBackPressed() {
				// If a game is loaded, 'back' resets the emulator rather than exiting
				onEmu(() -> bbcBreak(0));
				setDiskInfo(null);
				SavedGameInfo.current = null;
				showKeyboard(KeyboardState.KEYBOARD);
			}
		};
		getOnBackPressedDispatcher().addCallback(this, backCallback);
		// Started by a game launcher: BACK goes back to it (added later, so it
		// takes priority over resetting the BBC)
		launcherBackCallback = new OnBackPressedCallback(exitOnBack) {
			@Override
			public void handleOnBackPressed() {
				finish();
			}
		};
		getOnBackPressedDispatcher().addCallback(this, launcherBackCallback);
		if (isTelevision()) {
			// TV remotes: the D-pad is the BBC cursor keys, so BACK opens the menu
			getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
				@Override
				public void handleOnBackPressed() {
					onMenuClicked(findViewById(R.id.btnMenu));
				}
			});
		}
		applyWindowInsets();

		if (!state.initialised) {
			InstalledDisks.load(this);
			audiobuff = ByteBuffer.allocateDirect(2000*2);
			audio = createAudioTrack();
			model = new Model();
			Model.ModelInfo machine = Model.forIndex(UserPrefs.getMachine(this));
			model.loadRoms(this, machine);
			SidewaysRoms.applyAll(this, model, UserPrefs.getMachine(this));
			bbcInit(model.mem, model.roms, audiobuff, 1);
			if (machine.machine == Model.MACHINE_MASTER) {
				bbcSetCmos(Model.loadCmos(this));
			}
			bbcSetMachine(machine.machine, machine.swramMask);
			currentController = CustomControls.controllerFor(this, CustomControls.NO_DISK, Controllers.DEFAULT_CONTROLLER);
			//if (UserPrefs.shouldShowSplashScreen(this)) {
			//	startActivity(new Intent(Beebdroid.this, AboutActivity.class));
			//}
			state.initialised = true;
			processDiskViaIntent();
		}    	
		else {
			model = state.model;
			audio = state.audio;
			audiobuff = state.audiobuff;
			diskInfo = state.diskInfo;
			last_trigger = state.lastTrigger;
			keyboardShowing = (KeyboardState)state.keyboardShowing;
			currentController = state.currentController;
			bbcInit(model.mem, model.roms, audiobuff, 0);
		}
		backCallback.setEnabled(diskInfo != null);

		// Start the emulator thread (paused until onResume)
		emu = new EmulatorThread(this);
		screenHolder = beebView.getHolder();
		screenHolder.addCallback(emu);
		externalDisplay = new ExternalDisplay(this);
		serialLink = SerialLink.get(this);
		serialLink.setListener(this::onSerialLinkChanged);
		emu.start();
		setUpSpeedButtons();

		setController(currentController);
		showKeyboard(keyboardShowing);

		// Wire up the white buttons
		final ImageView btnInput = (ImageView)findViewById(R.id.btnInput);
		if (btnInput != null) {
			btnInput.setOnClickListener(new OnClickListener() {
				@Override
				public void onClick(View v) {
					toggleKeyboard();
				}    	
			});
		}
		View btnType = findViewById(R.id.btnTypeCommand);
		if (btnType != null) {
			btnType.setOnClickListener(v -> typeCommand());
		}
		tvFps = (TextView)findViewById(R.id.fps);

		beebView.setOnClickListener(new OnClickListener() {
			@Override
			public void onClick(View v) {
				// Tap the screen = CTRL+SPACE (starts many games)
				sendKey(BeebKeys.BBCKEY_CTRL, 0, 1);
				sendKey(BeebKeys.BBCKEY_SPACE, 0, 1);
				handler.postDelayed(() -> {
					sendKey(BeebKeys.BBCKEY_CTRL, 0, 0);
					sendKey(BeebKeys.BBCKEY_SPACE, 0, 0);
				}, MIN_KEY_HOLD_MS);
				hintActioned("hint_space_to_start");
			}        	
		});

		UserPrefs.setGrandfatheredIn(this, true);
		if (isInPictureInPictureMode()) {
			showOnlyScreen(true);   // recreated for the picture-in-picture window
		}
	}

	private void toggleKeyboard() {
		switch (keyboardShowing) {
			case KEYBOARD:
				showKeyboard(KeyboardState.CONTROLLER);
				break;
			case CONTROLLER:
				showKeyboard(KeyboardState.NONE);
				break;
			case NONE:
			default:
				showKeyboard(KeyboardState.KEYBOARD);
				break;
		}
		hintActioned("hint_switch_keyboards");
	}    	

	/** Scheme for "play this disk" links, e.g. from a games website. */
	static final String PLAY_SCHEME = "beebdroid";

	@Override
	protected void onNewIntent(Intent intent) {
		super.onNewIntent(intent);
		setIntent(intent);
		processDiskViaIntent(intent);
	}

	private void processDiskViaIntent() {
		processDiskViaIntent(getIntent());
	}

	/**
	 * Handles disks sent from other apps:
	 * - ACTION_VIEW with a content:// or file:// disk image (e.g. "Open"
	 *   after a browser download, or a file manager),
	 * - ACTION_SEND with EXTRA_STREAM (the share sheet),
	 * - beebdroid://play?disc=https://... links,
	 * - the legacy com.littlefluffytoys.beebdroid.OPEN_DISK byte-array intent.
	 */
	private void processDiskViaIntent(Intent intent) {
		if (intent == null || intent.getAction() == null) {
			return;
		}
		String action = intent.getAction();

		if (action.equals("com.littlefluffytoys.beebdroid.OPEN_DISK")) {
			byte[] diskBytes = intent.getByteArrayExtra("disk_image");
			if (diskBytes != null && diskBytes.length <= DiskImporter.MAX_DISK_BYTES) {
				final ByteBuffer img = ByteBuffer.allocateDirect(Math.max(diskBytes.length, FULL_SSD_BYTES));
				img.put(diskBytes);
				img.position(0);
				onEmu(() -> {
					bbcBreak(0);
					insertDisc(img, null, 0, 1, 0);   // no file: changes aren't kept
				});
			}
			return;
		}

		// Launchers (Daijishō, ES-DE...) and links can choose the machine, and
		// ask for BACK to return to them instead of resetting the BBC
		applyLaunchOptions(intent.getStringExtra(EXTRA_MACHINE), isLauncherLaunch(intent));

		if (Sharing.ACTION_PLAY_INSTALLED.equals(action)) {
			// Home-screen / launcher shortcut for an installed disk
			DiskInfo disk = InstalledDisks.getByKey(intent.getStringExtra(Sharing.EXTRA_DISK_KEY));
			if (disk != null) {
				loadDisk(disk, true);
			} else {
				Toast.makeText(this, "That game is no longer installed", Toast.LENGTH_SHORT).show();
			}
			return;
		}

		Uri uri = null;
		if (Intent.ACTION_VIEW.equals(action)) {
			uri = intent.getData();
		} else if (Intent.ACTION_SEND.equals(action)) {
			uri = androidx.core.content.IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri.class);
		}
		if (uri == null) {
			return;
		}
		if (PLAY_SCHEME.equals(uri.getScheme())) {
			playFromLink(uri);
			return;
		}
		if ("content".equals(uri.getScheme()) || "file".equals(uri.getScheme())) {
			importAndBoot(uri, exitOnBack);
		}
	}

	// ---- Launchers ----------------------------------------------------------------

	/** Intent extra: machine to use, e.g. "b", "bplus128", "master" (see Model.indexForName). */
	static final String EXTRA_MACHINE = "machine";
	/** Intent extra: started by a launcher, so BACK returns to it. */
	static final String EXTRA_LAUNCHER = "launcher";

	/** BACK exits (back to the launcher) instead of resetting the BBC. */
	private boolean exitOnBack;
	private OnBackPressedCallback launcherBackCallback;

	private static boolean isLauncherLaunch(Intent intent) {
		Object v = (intent.getExtras() != null) ? intent.getExtras().get(EXTRA_LAUNCHER) : null;
		if (v instanceof Boolean) {
			return (Boolean) v;
		}
		return v != null && ("true".equalsIgnoreCase(v.toString()) || "1".equals(v.toString()));
	}

	private void applyLaunchOptions(String machine, boolean launcher) {
		int index = Model.indexForName(machine);
		if (index >= 0 && index != UserPrefs.getMachine(this)) {
			selectMachine(index);        // queued before the disc is loaded
		}
		exitOnBack = launcher;
		if (launcherBackCallback != null) {
			launcherBackCallback.setEnabled(launcher);
		}
	}

	/**
	 * Launchers start a game from their own copy each time. Reuse the copy we
	 * made last time (keeping anything the game saved to it), and only import
	 * a file we haven't seen before.
	 */
	private DiskInfo previousLauncherImport(String name) {
		String key = getSharedPreferences("launcher_imports", MODE_PRIVATE).getString(name, null);
		DiskInfo disk = (key != null) ? InstalledDisks.getByKey(key) : null;
		return (disk != null && disk.getFile() != null && disk.getFile().isFile()) ? disk : null;
	}

	/** Copies a disk image from another app into storage, then boots it. */
	private void importAndBoot(final Uri uri, final boolean fromLauncher) {
		final android.content.Context appContext = getApplicationContext();
		common.Network.EXECUTOR.execute(() -> {
			String name = DiskImporter.displayName(appContext, uri);
			if (fromLauncher) {
				final DiskInfo previous = previousLauncherImport(name);
				if (previous != null) {
					common.Network.MAIN.post(() -> loadDisk(previous, true));
					return;
				}
			}
			DiskInfo disk = null;
			String error = null;
			try {
				disk = DiskImporter.importUri(appContext, uri, name);
				if (fromLauncher) {
					appContext.getSharedPreferences("launcher_imports", MODE_PRIVATE)
							.edit().putString(name, disk.key).apply();
				}
			} catch (IOException | SecurityException e) {
				error = "Could not open " + name + ": " + e.getMessage();
			}
			postImportResult(disk, error);
		});
	}

	/**
	 * beebdroid://play?disc=https://example.org/game.ssd
	 * Downloads the disk (HTTPS only), installs it and boots it.
	 */
	private void playFromLink(Uri link) {
		// jsbeeb-style "model=" or our "machine=" choose the machine
		String machine = link.getQueryParameter("machine");
		applyLaunchOptions(machine != null ? machine : link.getQueryParameter("model"), exitOnBack);
		final String disc = link.getQueryParameter("disc");
		final Uri discUri = (disc != null) ? Uri.parse(disc) : null;
		if (discUri == null || !"https".equalsIgnoreCase(discUri.getScheme()) || discUri.getHost() == null) {
			Toast.makeText(this, "Unsupported link: disc must be an https:// URL", Toast.LENGTH_LONG).show();
			return;
		}
		String last = discUri.getLastPathSegment();
		final String name = !TextUtils.isEmpty(last) ? last : "disk.ssd";
		final File tmp = new File(getCacheDir(), "link-download.tmp");
		final android.content.Context appContext = getApplicationContext();
		Toast.makeText(this, "Downloading " + name + " from " + discUri.getHost(), Toast.LENGTH_SHORT).show();
		new common.Network.DownloadBinaryTask(tmp.getAbsolutePath(), false) {
			@Override
			protected String getUrl() {
				return discUri.toString();
			}
			@Override
			protected void onError(String errorText) {
				Toast.makeText(appContext, errorText, Toast.LENGTH_LONG).show();
			}
			@Override
			protected void onDownloadComplete() {
				common.Network.EXECUTOR.execute(() -> {
					DiskInfo disk = null;
					String error = null;
					try {
						if (tmp.length() > 4 * DiskImporter.MAX_DISK_BYTES) {
							throw new IOException("download is too large");
						}
						disk = DiskImporter.importFile(appContext, tmp, name);
					} catch (IOException e) {
						error = "Could not load " + name + ": " + e.getMessage();
					}
					postImportResult(disk, error);
				});
			}
		}.execute();
	}

	private void postImportResult(final DiskInfo disk, final String error) {
		common.Network.MAIN.post(() -> {
			if (isFinishing() || isDestroyed()) {
				return;
			}
			if (disk == null) {
				Toast.makeText(this, error, Toast.LENGTH_LONG).show();
				return;
			}
			loadDisk(DiskImporter.register(disk), true);
		});
	}

	private static byte[] readInputStream(InputStream inputStream) throws IOException {
		// Read to EOF. The old available()-based loop could stop early on
		// content:// and network streams.
		byte[] buffer = new byte[16384];
		ByteArrayOutputStream outputStream = new ByteArrayOutputStream(16384);
		int n;
		while ((n = inputStream.read(buffer)) != -1) {
			outputStream.write(buffer, 0, n);
		}
		return outputStream.toByteArray();
	}

	/**
	 * Creates the output for the emulated SN76489 sound chip (31.25 kHz mono).
	 * Returns null rather than crashing if the system refuses, in which case
	 * the emulator runs silently.
	 */
	/** BBC sound is generated at 31250Hz, 16-bit mono: 625 samples per frame. */
	private static final int AUDIO_RATE = 31250;
	/** About 4 frames (80ms) of buffering: enough to ride out a late frame. */
	private static final int AUDIO_BUFFER_BYTES = 4 * 625 * 2;

	private static AudioTrack createAudioTrack() {
		try {
			int min = AudioTrack.getMinBufferSize(AUDIO_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
			AudioTrack.Builder b = new AudioTrack.Builder()
					.setAudioAttributes(new AudioAttributes.Builder()
							.setUsage(AudioAttributes.USAGE_GAME)
							.setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
							.build())
					.setAudioFormat(new AudioFormat.Builder()
							.setSampleRate(AUDIO_RATE)
							.setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
							.setEncoding(AudioFormat.ENCODING_PCM_16BIT)
							.build())
					.setBufferSizeInBytes(Math.max(min, AUDIO_BUFFER_BYTES))
					.setTransferMode(AudioTrack.MODE_STREAM);
			if (Build.VERSION.SDK_INT >= 26) {
				b.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY);
			}
			return b.build();
		} catch (RuntimeException e) {
			Log.e(TAG, "Cannot create AudioTrack; running without sound", e);
			return null;
		}
	}

	/** Copy the fields that must outlive this Activity instance into the ViewModel. */
	private void saveState() {
		state.model = model;
		state.audio = audio;
		state.audiobuff = audiobuff;
		state.diskInfo = diskInfo;
		state.lastTrigger = last_trigger;
		state.keyboardShowing = keyboardShowing;
		state.currentController = currentController;
	}

	private void setDiskInfo(DiskInfo diskInfo) {
		this.diskInfo = diskInfo;
		if (backCallback != null) {
			backCallback.setEnabled(diskInfo != null);
		}
	}

	/** Edge-to-edge: keep content clear of the system bars and display cutouts. */
	private void applyWindowInsets() {
		View root = findViewById(R.id.root);
		if (root == null) {
			return;
		}
		ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
			Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars()
					| WindowInsetsCompat.Type.displayCutout());
			v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
			return WindowInsetsCompat.CONSUMED;
		});
	}

	@Override
	public void onResume() {
		super.onResume();
	}

	@Override
	public void onPause() {
		super.onPause();
		saveState();
		gamepad.releaseAll();
		if (model != null && model.info != null && model.info.machine == Model.MACHINE_MASTER) {
			// Keep *CONFIGURE settings
			final android.content.Context ctx = getApplicationContext();
			onEmu(() -> {
				byte[] cmos = new byte[64];
				bbcGetCmos(cmos);
				common.Network.EXECUTOR.execute(() -> Model.saveCmos(ctx, cmos));
			});
		}
		cancelPendingHints();
	}

	/**
	 * Started = visible, even if not focused (split screen, or
	 * picture-in-picture), so the BBC keeps running then.
	 */
	private boolean visible;

	/** Runs the emulator only while it can be seen and the user hasn't paused it. */
	private void updatePaused() {
		emu.setPaused(!visible || userPaused);
	}

	@Override 
	public void onStart() {
		super.onStart();
		visible = true;
		applySettings();
		updatePaused();
		externalDisplay.start();
		requestAudioFocus();
		androidx.core.content.ContextCompat.registerReceiver(this, noisyReceiver,
				new android.content.IntentFilter(android.media.AudioManager.ACTION_AUDIO_BECOMING_NOISY),
				androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED);
	}

	/** Headphones unplugged (or Bluetooth audio lost): pause the game. */
	private final android.content.BroadcastReceiver noisyReceiver = new android.content.BroadcastReceiver() {
		@Override
		public void onReceive(Context context, Intent intent) {
			if (android.media.AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(intent.getAction())) {
				pauseForUser(getString(R.string.paused_headphones));
			}
		}
	};

	/** Paused by the user or by the system on their behalf (e.g. headphones). */
	private boolean userPaused;
	private androidx.appcompat.app.AlertDialog pauseDialog;

	void pauseForUser(String why) {
		if (userPaused) {
			return;
		}
		userPaused = true;
		gamepad.releaseAll();
		emu.setPaused(true);
		pauseDialog = new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
				.setTitle(R.string.paused)
				.setMessage(why)
				.setPositiveButton(R.string.resume, null)
				.setOnDismissListener(d -> {
					userPaused = false;
					pauseDialog = null;
					updatePaused();
				})
				.show();
	}

	@Override
	public void onStop() {
		super.onStop();
		visible = false;
		onEmu(this::saveDiscIfChanged);
		emu.setSpeed(1);
		emu.setRewinding(false);
		updatePaused();
		externalDisplay.stop();
		unregisterReceiver(noisyReceiver);
		abandonAudioFocus();
		onEmu(() -> {
			if (audio != null) {
				audio.stop();
			}
			playing = false;
		});
//    	System.exit(0); // until native lib is stable
	}
	@Override
	protected void onDestroy() {
		screenHolder.removeCallback(emu);
		emu.shutdown();
		serialLink.setListener(null);
		if (isFinishing()) {
			serialLink.close();
		}
		super.onDestroy();
	}

	// ---- External display / TV -------------------------------------------

	private ExternalDisplay externalDisplay;
	/** Where the emulator draws: the built-in BeebView or an external display. */
	private SurfaceHolder screenHolder;

	/**
	 * Moves the BBC picture to another surface (a presentation on an external
	 * display), or back to the built-in screen when holder is null.
	 */
	void moveScreenTo(SurfaceHolder holder, String displayName) {
		if (holder == null) {
			holder = beebView.getHolder();
		}
		if (holder == screenHolder) {
			return;
		}
		screenHolder.removeCallback(emu);
		emu.surfaceDestroyed(screenHolder);        // let go of the old surface
		screenHolder = holder;
		holder.addCallback(emu);
		boolean builtIn = holder == beebView.getHolder();
		// Hide the built-in screen while it isn't used, rather than leave a
		// frozen picture; showing it again re-creates its surface.
		beebView.setVisibility(builtIn ? View.VISIBLE : View.INVISIBLE);
		android.view.Surface s = holder.getSurface();
		if (s != null && s.isValid()) {
			android.graphics.Rect r = holder.getSurfaceFrame();
			emu.surfaceChanged(holder, android.graphics.PixelFormat.RGBA_8888, r.width(), r.height());
		}
		if (!builtIn) {
			Toast.makeText(this, getString(R.string.showing_on_display, displayName), Toast.LENGTH_LONG).show();
		}
	}

	private boolean isTelevision() {
		android.app.UiModeManager ui = (android.app.UiModeManager) getSystemService(UI_MODE_SERVICE);
		return ui != null && ui.getCurrentModeType() == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION;
	}

	// ---- Picture-in-picture -----------------------------------------------

	private boolean supportsPip() {
		return Build.VERSION.SDK_INT >= 26
				&& getPackageManager().hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE);
	}

	/** Shrinks the BBC screen into a floating window; it keeps running. */
	private void enterPip() {
		if (Build.VERSION.SDK_INT < 26 || !supportsPip()) {
			return;
		}
		android.graphics.Rect hint = new android.graphics.Rect();
		beebView.getGlobalVisibleRect(hint);       // animate from where the screen is now
		try {
			enterPictureInPictureMode(new android.app.PictureInPictureParams.Builder()
					.setAspectRatio(new android.util.Rational(4, 3))
					.setSourceRectHint(hint)
					.build());
		} catch (IllegalStateException | IllegalArgumentException e) {
			Log.w(TAG, "Picture-in-picture not available", e);
		}
	}

	@Override
	public void onPictureInPictureModeChanged(boolean inPip, android.content.res.Configuration newConfig) {
		super.onPictureInPictureModeChanged(inPip, newConfig);
		showOnlyScreen(inPip);
	}

	private final List<View> hiddenForPip = new ArrayList<>();
	private int[] marginsBeforePip;

	/** In picture-in-picture, hide everything but the BBC screen. */
	private void showOnlyScreen(boolean only) {
		android.view.ViewGroup.MarginLayoutParams lp =
				(beebView.getLayoutParams() instanceof android.view.ViewGroup.MarginLayoutParams)
				? (android.view.ViewGroup.MarginLayoutParams) beebView.getLayoutParams() : null;
		if (only && lp != null && marginsBeforePip == null) {
			// The landscape layout leaves room for side buttons; use it all
			marginsBeforePip = new int[] {lp.leftMargin, lp.topMargin, lp.rightMargin, lp.bottomMargin};
			lp.setMargins(0, 0, 0, 0);
			beebView.setLayoutParams(lp);
		} else if (!only && lp != null && marginsBeforePip != null) {
			lp.setMargins(marginsBeforePip[0], marginsBeforePip[1], marginsBeforePip[2], marginsBeforePip[3]);
			beebView.setLayoutParams(lp);
			marginsBeforePip = null;
		}
		if (only) {
			View child = beebView;
			android.view.ViewParent parent = child.getParent();
			while (parent instanceof android.view.ViewGroup) {
				android.view.ViewGroup group = (android.view.ViewGroup) parent;
				for (int i = 0; i < group.getChildCount(); i++) {
					View v = group.getChildAt(i);
					if (v != child && v.getVisibility() == View.VISIBLE) {
						v.setVisibility(View.GONE);
						hiddenForPip.add(v);
					}
				}
				if (group.getId() == R.id.root) {
					break;
				}
				child = group;
				parent = group.getParent();
			}
		} else {
			for (View v : hiddenForPip) {
				v.setVisibility(View.VISIBLE);
			}
			hiddenForPip.clear();
		}
	}

	/** Pause sound when another app takes audio focus (calls, music, etc). */
	private final android.media.AudioManager.OnAudioFocusChangeListener focusListener = change -> {
		boolean mute = change == android.media.AudioManager.AUDIOFOCUS_LOSS
				|| change == android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
				|| change == android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK;
		audioMuted = mute;
		if (mute) {
			onEmu(() -> {
				if (audio != null) {
					audio.pause();
					audio.flush();
				}
				playing = false;
			});
		}
	};

	private void requestAudioFocus() {
		android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
		if (am == null) {
			return;
		}
		int result;
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
			if (audioFocusRequest == null) {
				audioFocusRequest = new android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN)
						.setAudioAttributes(new AudioAttributes.Builder()
								.setUsage(AudioAttributes.USAGE_GAME)
								.setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
								.build())
						.setOnAudioFocusChangeListener(focusListener, handler)
						.build();
			}
			result = am.requestAudioFocus(audioFocusRequest);
		} else {
			result = am.requestAudioFocus(focusListener, android.media.AudioManager.STREAM_MUSIC,
					android.media.AudioManager.AUDIOFOCUS_GAIN);
		}
		audioMuted = result != android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
	}

	private void abandonAudioFocus() {
		android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
		if (am == null) {
			return;
		}
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
			if (audioFocusRequest != null) {
				am.abandonAudioFocusRequest(audioFocusRequest);
			}
		} else {
			am.abandonAudioFocus(focusListener);
		}
	}

	ByteBuffer diskImage;

	// ---- Saving discs --------------------------------------------------------
	// The BBC writes into the in-memory disc image; it is saved back to its
	// file shortly after a change, when the app goes to the background and
	// before another disc is inserted. diskImage and diskFile are only
	// changed on the emulator thread (in insertDisc), so they always match.

	/** 80 tracks x 10 sectors x 256 bytes, per side. */
	static final int FULL_SSD_BYTES = 80 * 10 * 256;
	static final int FULL_DSD_BYTES = 2 * FULL_SSD_BYTES;
	private File diskFile;
	private long diskFileLength;

	/** Emulator thread: save the old disc if changed, then insert a new one. */
	private void insertDisc(ByteBuffer img, File file, long originalLength, int autoboot, int doubleSided) {
		saveDiscIfChanged();
		clearRewind();
		diskImage = img;   // keep a reference: the native code uses this buffer
		diskFile = file;
		diskFileLength = originalLength;
		bbcLoadDisc(img, autoboot, doubleSided);
		bbcTakeDiscChanged();
	}

	/** Emulator thread: if the BBC wrote to the disc, save it (on a worker thread). */
	void saveDiscIfChanged() {
		if (bbcTakeDiscChanged() == 0 || diskImage == null || diskFile == null) {
			return;
		}
		final byte[] data = discBytes(diskImage, diskFileLength);
		final File file = diskFile;
		common.Network.EXECUTOR.execute(() -> writeDisc(file, data));
	}

	/** The image, trimmed of unused zero sectors at the end but never shorter than it was. */
	private static byte[] discBytes(ByteBuffer img, long minLength) {
		ByteBuffer b = img.duplicate();
		b.position(0);
		byte[] all = new byte[b.capacity()];
		b.get(all);
		int end = all.length;
		while (end > minLength && end >= 256 && isZero(all, end - 256, end)) {
			end -= 256;
		}
		return java.util.Arrays.copyOf(all, (int) Math.max(end, Math.min(minLength, all.length)));
	}

	private static boolean isZero(byte[] a, int from, int to) {
		for (int i = from; i < to; i++) {
			if (a[i] != 0) {
				return false;
			}
		}
		return true;
	}

	@androidx.annotation.WorkerThread
	private static void writeDisc(File file, byte[] data) {
		File tmp = new File(file.getPath() + ".saving");
		try (java.io.FileOutputStream out = new java.io.FileOutputStream(tmp)) {
			out.write(data);
		} catch (IOException e) {
			Log.e(TAG, "Cannot save disc " + file, e);
			tmp.delete();
			return;
		}
		if (!tmp.renameTo(file)) {
			Log.e(TAG, "Cannot replace disc " + file);
			tmp.delete();
		}
	}

	private void onLoadDiskResult(int resultCode, Intent data) {
		int index = -1;
		if (data != null) {
			index = data.getIntExtra("index", -1);
		}
		switch (resultCode) {
		case LoadDisk.ID_RESULT_LOADDISK:
			loadDisk(LoadDisk.selectedDisk, true);
			if (!showHint("hint_switch_keyboards", R.string.hint_switch_keyboards, 5)) {
				showHint("hint_space_to_start", R.string.hint_space_to_start, 10);
			}
			break;

		case LoadDisk.ID_RESULT_SAVE:
			SavedGameInfo info;
			if (index == -1) {
				info = new SavedGameInfo();
			}
			else {
				info = SavedGameInfo.savedGames.remove(index);
			}
			SavedGameInfo.savedGames.add(0, info);
			info.save(this);
			break;

		case LoadDisk.ID_RESULT_RESTORE:
			if (index < 0 || index >= SavedGameInfo.savedGames.size()) {
				break;
			}
			info = SavedGameInfo.savedGames.get(index);
			// Switch to the machine the state was saved on
			if (info.machineIndex != UserPrefs.getMachine(this)) {
				selectMachine(info.machineIndex);
			}
			if (info.diskInfo != null) {
				loadDisk(info.diskInfo, false);
			}
			byte[] buffer = new byte[SavedGameInfo.MACHINE_STATE_MAX + 65536];
			try {
				FileInputStream fileIn = openFileInput(info.filename);
				DataInputStream din = new DataInputStream(fileIn);
				din.skip(info.offsetToMachineData);
				int cbMachine = din.readInt();
				din.readFully(buffer, 0, Math.min(cbMachine, buffer.length));
				onEmu(() -> {
					clearRewind();
					bbcDeserialize(buffer);
				});
				din.close();				
				Toast.makeText(this, "Restored", Toast.LENGTH_SHORT).show();
			}
			catch (IOException ex) {
				Log.d(TAG, "Error restoring state: " + ex);
			}
			SavedGameInfo.current = info;
			break;

		}

	}
	private void loadDisk(DiskInfo diskInfo, boolean bootIt) {
		setDiskInfo(diskInfo);
		Sharing.reportPlayed(getApplicationContext(), diskInfo);
		if (DiskImporter.isTape(diskInfo.key)) {
			loadTape(diskInfo, bootIt);
			return;
		}

		final int doubleSided = DiskImporter.isDoubleSided(diskInfo.key) ? 1 : 0;
		final File file = diskInfo.getFile();
		// Full-size buffer, so programs can save to the disc even when the
		// image file is shorter than a whole disc
		final ByteBuffer img = loadFile(file, doubleSided != 0 ? FULL_DSD_BYTES : FULL_SSD_BYTES);
		if (img == null) {
			Toast.makeText(this, "Could not read disk image", Toast.LENGTH_SHORT).show();
			return;
		}
		final long originalLength = file.length();

		// Load the disc and do the disc-start stuff
		if (!TextUtils.isEmpty(diskInfo.bootCmd)) {
			final boolean reset = bootIt;
			onEmu(() -> {
				if (reset) {
					bbcBreak(0);
				}
				insertDisc(img, file, originalLength, 0, doubleSided);
			});
			// Give the OS time to reset before typing the boot command
			final String cmd = diskInfo.bootCmd;
			handler.postDelayed(() -> typeText(cmd), 600);
		}
		else {
			final int autoboot = bootIt ? 1 : 0;
			onEmu(() -> insertDisc(img, file, originalLength, autoboot, doubleSided));
		}

		// Set the right controller for the disk
		setController(CustomControls.controllerFor(this, diskInfo.key, defaultControllerFor(diskInfo.key)));

		// Show the controller overlay rather than the keyboard
		showKeyboard(KeyboardState.KEYBOARD);

	}

	/** Inserts a UEF tape; when booting, resets and types *TAPE then CHAIN"". */
	private void loadTape(DiskInfo tape, boolean bootIt) {
		final String path = tape.getFile().getAbsolutePath();
		final boolean reset = bootIt;
		onEmu(() -> {
			if (reset) {
				bbcBreak(0);
			}
			clearRewind();
			if (!bbcLoadTape(path)) {
				handler.post(() -> Toast.makeText(this, "Could not read tape image", Toast.LENGTH_SHORT).show());
			}
		});
		if (bootIt) {
			handler.postDelayed(() -> typeText("*TAPE\nCHAIN\"\"\n"), 1500);
		}
		setController(Controllers.DEFAULT_CONTROLLER);
		showKeyboard(KeyboardState.KEYBOARD);
	}

	private void setController(ControllerInfo controllerInfo) {
		currentController = controllerInfo;
		controller.setController(controllerInfo);
		setTriggers(controllerInfo);
	}

	public void showKeyboard(KeyboardState keyboardState) {
		Utils.setVisible(this, R.id.keyboard, keyboardState == KeyboardState.KEYBOARD);
		Utils.setVisible(this, R.id.controller, keyboardState == KeyboardState.CONTROLLER);
		final ImageView btnInput = (ImageView)findViewById(R.id.btnInput);
		if (btnInput != null) {
			btnInput.setImageResource(keyboardState == KeyboardState.KEYBOARD?(isXperiaPlay? R.drawable.keyboard_cancel : R.drawable.controller) : R.drawable.keyboard);
		}
		keyboardShowing = keyboardState;		
	}
	boolean shiftDown;



	private int lookup(int keycode) {
		switch (keycode) {
		//case KeyEvent.KEYCODE_SHIFT_LEFT: return 0x00;
		//case KeyEvent.KEYCODE_SHIFT_RIGHT: return 0x00;
		case KeyEvent.KEYCODE_0: return shiftDown?0x126:0x27;
		case KeyEvent.KEYCODE_1: return 0x30;
		case KeyEvent.KEYCODE_2: return 0x31;
		case KeyEvent.KEYCODE_3: return 0x11;
		case KeyEvent.KEYCODE_4: return 0x12;
		case KeyEvent.KEYCODE_5: return 0x13;
		case KeyEvent.KEYCODE_6: return 0x34;
		case KeyEvent.KEYCODE_7: return shiftDown?0x134:0x24;
		case KeyEvent.KEYCODE_8: return 0x15;
		case KeyEvent.KEYCODE_9: return shiftDown?0x115:0x26;
		case KeyEvent.KEYCODE_A: return 0x41;
		case KeyEvent.KEYCODE_B: return 0x64;
		case KeyEvent.KEYCODE_C: return 0x52;
		case KeyEvent.KEYCODE_D: return 0x32;
		case KeyEvent.KEYCODE_E: return 0x22;
		case KeyEvent.KEYCODE_F: return 0x43;
		case KeyEvent.KEYCODE_G: return 0x53;
		case KeyEvent.KEYCODE_H: return 0x54;
		case KeyEvent.KEYCODE_I: return 0x25;
		case KeyEvent.KEYCODE_J: return 0x45;
		case KeyEvent.KEYCODE_K: return 0x46;
		case KeyEvent.KEYCODE_L: return 0x56;
		case KeyEvent.KEYCODE_M: return 0x65;
		case KeyEvent.KEYCODE_N: return 0x55;
		case KeyEvent.KEYCODE_O: return 0x36;
		case KeyEvent.KEYCODE_P: return 0x37;
		case KeyEvent.KEYCODE_Q: return 0x10;
		case KeyEvent.KEYCODE_R: return 0x33;
		case KeyEvent.KEYCODE_S: return 0x51;
		case KeyEvent.KEYCODE_T: return 0x23;
		case KeyEvent.KEYCODE_U: return 0x35;
		case KeyEvent.KEYCODE_V: return 0x63;
		case KeyEvent.KEYCODE_W: return 0x21;
		case KeyEvent.KEYCODE_X: return 0x42;
		case KeyEvent.KEYCODE_Y: return 0x44;
		case KeyEvent.KEYCODE_Z: return 0x61;
		case KeyEvent.KEYCODE_SPACE: return 0x62;
		case KeyEvent.KEYCODE_ENTER: return 0x49;
		case KeyEvent.KEYCODE_DEL: return 0x59;
		case KeyEvent.KEYCODE_APOSTROPHE: return shiftDown?0x31:0x124;
		case KeyEvent.KEYCODE_POUND: return 0x111; // '#' is Shift+3
		case KeyEvent.KEYCODE_MINUS: return shiftDown?0x238: 0x17;
		case KeyEvent.KEYCODE_EQUALS: return 0x117;
		case KeyEvent.KEYCODE_AT: return 0x47;
		case KeyEvent.KEYCODE_STAR: return 0x148;
		case KeyEvent.KEYCODE_PERIOD: return shiftDown?0x248:0x67;
		case KeyEvent.KEYCODE_SEMICOLON: return 0x57;
		case KeyEvent.KEYCODE_SLASH: return 0x68;
		case KeyEvent.KEYCODE_PLUS: return 0x157;
		case KeyEvent.KEYCODE_COMMA: return 0x66;
		case KeyEvent.KEYCODE_CTRL_LEFT:
		case KeyEvent.KEYCODE_CTRL_RIGHT: return BeebKeys.BBCKEY_CTRL;
		case KeyEvent.KEYCODE_ESCAPE: return BeebKeys.BBCKEY_ESCAPE;
		case KeyEvent.KEYCODE_TAB: return BeebKeys.BBCKEY_TAB;
		case KeyEvent.KEYCODE_CAPS_LOCK: return BeebKeys.BBCKEY_CAPS;
		case KeyEvent.KEYCODE_DPAD_LEFT: return BeebKeys.BBCKEY_ARROW_LEFT;
		case KeyEvent.KEYCODE_DPAD_RIGHT: return BeebKeys.BBCKEY_ARROW_RIGHT;
		case KeyEvent.KEYCODE_DPAD_UP: return BeebKeys.BBCKEY_ARROW_UP;
		case KeyEvent.KEYCODE_DPAD_DOWN: return BeebKeys.BBCKEY_ARROW_DOWN;
		case KeyEvent.KEYCODE_MOVE_END: return BeebKeys.BBCKEY_COPY;
		// PC F1-F9 -> BBC f1-f9, F10 -> f0 (as in B-em and BeebEm)
		case KeyEvent.KEYCODE_F1: return BeebKeys.BBCKEY_F1;
		case KeyEvent.KEYCODE_F2: return BeebKeys.BBCKEY_F2;
		case KeyEvent.KEYCODE_F3: return BeebKeys.BBCKEY_F3;
		case KeyEvent.KEYCODE_F4: return BeebKeys.BBCKEY_F4;
		case KeyEvent.KEYCODE_F5: return BeebKeys.BBCKEY_F5;
		case KeyEvent.KEYCODE_F6: return BeebKeys.BBCKEY_F6;
		case KeyEvent.KEYCODE_F7: return BeebKeys.BBCKEY_F7;
		case KeyEvent.KEYCODE_F8: return BeebKeys.BBCKEY_F8;
		case KeyEvent.KEYCODE_F9: return BeebKeys.BBCKEY_F9;
		case KeyEvent.KEYCODE_F10: return BeebKeys.BBCKEY_F0;
		//case KeyEvent.KEYCODE_GRAVE: return 0x??;
		//case KeyEvent.KEYCODE_LEFT_BRACKET: return 0x??;
		//case KeyEvent.KEYCODE_RIGHT_BRACKET: return 0x??;
		}
		return NO_BBC_KEY;
	}
	private static final int NO_BBC_KEY = 0xaa;

	//0x218=up arrow  0x118=%
	//0x278= 1/2      0x178=dbl vert pipe



	public static float DPI_MULT=1;
	public static float DP_SCREEN_WIDTH=320;
	public static float dp(float d) {
		return  (d * DPI_MULT + 0.5f);
	}
	public static boolean useDpad = false;

	/** The BBC display. Rendering is done by EmulatorThread with EGL14. */
	public static class BeebView extends SurfaceView {
		public BeebView(Context context, AttributeSet attrs) {
			super(context, attrs);
		}
	}

	/** Called by the native code on the emulator thread when a frame is drawn. */
	public void videoCallback() {
		fps++;
		if (emu != null) {
			emu.swapBuffers();
		}

		// Update status text once per second
		long now = System.currentTimeMillis();
		if (now - time_fps >= 1000) {
			final int shown = fps;
			if (tvFps != null) {
				handler.post(() -> tvFps.setText(getString(R.string.fps, shown)));
			}
			fps = 0;
			skipped = 0;
			time_fps = now;
		}
	}

	/** Reads a file into a direct buffer of at least minSize bytes (zero-filled). */
	public ByteBuffer loadFile(File file, int minSize) {
		InputStream strm;
		ByteBuffer buff = null;
		try {
			strm = new FileInputStream(file);
			int size = strm.available();
			buff = ByteBuffer.allocateDirect(Math.max(size, minSize));
			byte[] localbuff = new byte[size];
			strm.read(localbuff, 0, size);
			strm.close();
			buff.put(localbuff);
			buff.position(0);
		} catch (IOException e) {
			e.printStackTrace();
			return null;
		}
		return buff;
	}


	private static final int ID_SWITCHKEYBOARD = 1;
	private static final int ID_LOADDISK = 2;
	//private static final int ID_CONTROLLERS = 2;
	private static final int ID_ABOUT = 3;
	private static final int ID_SAVEDGAMES = 4;

	@Override
	public boolean onCreateOptionsMenu(Menu menu) {
		menu.add(0, ID_SWITCHKEYBOARD, 0, getString(R.string.button_switch_keyboard));
		menu.add(0, ID_LOADDISK, 1, getString(R.string.button_load_disk));
		menu.add(0, ID_ABOUT, 2, getString(R.string.button_about));
		return true;
	}
	@Override
	public boolean onOptionsItemSelected (MenuItem item) {
		switch (item.getItemId()) {
		case ID_SWITCHKEYBOARD:
			toggleKeyboard();
			return true;
		case ID_ABOUT:
			startActivity(new Intent(Beebdroid.this, AboutActivity.class));
			return true;
		}

		return false;
	}

	boolean playing;
	int audioRetry;
	int heh;


	long lastAudioCallbackTime;

	public void audioCallback(int pos, int cb) {
		/*String s = "";
		for (int i=0 ; i<16 ; i++) {
			s += Integer.toHexString(audiobuff[i]);
			s += " ";
		}
		Log.d(TAG, "audiocb " + s);*/
		if (audioMuted) {
			return;   // another app has audio focus
		}
		if (emu != null && (emu.isFastForwarding() || emu.isRewinding())) {
			return;   // silent while fast-forwarding or rewinding
		}
		if (audio == null) {
			// Creation failed earlier (for example straight after install);
			// try again occasionally rather than staying silent for good.
			if (++audioRetry % 250 != 0 || (audio = createAudioTrack()) == null) {
				return;
			}
			state.audio = audio;
		}
		byte[] raw = audiobuff.array();
		// Never block the emulator: if the buffer is full (the sound card's
		// clock runs a little slower than ours) drop the excess, so latency
		// stays at a few frames instead of growing.
		audio.write(raw, pos, cb, AudioTrack.WRITE_NON_BLOCKING);


		if (!playing) {
			audio.play();
			playing = true;
		}
	}


	/** The "more" (⋮) button: everything that isn't on the keyboard. */
	public void onMenuClicked(View v) {
		androidx.appcompat.widget.PopupMenu popup = new androidx.appcompat.widget.PopupMenu(this, v);
		popup.getMenuInflater().inflate(R.menu.main_overflow, popup.getMenu());
		popup.getMenu().findItem(R.id.menu_pip).setVisible(supportsPip());
		popup.setOnMenuItemClickListener(item -> {
			int id = item.getItemId();
			if (id == R.id.menu_load_disk) {
				onOpenClicked(v);
			} else if (id == R.id.menu_save_state) {
				openLoadDisk(LoadDisk.TAB_SAVED);
			} else if (id == R.id.menu_pip) {
				enterPip();
			} else if (id == R.id.menu_pause) {
				pauseForUser(getString(R.string.paused_by_menu));
			} else if (id == R.id.menu_paste) {
				pasteClipboard();
			} else if (id == R.id.menu_switch_input) {
				toggleKeyboard();
			} else if (id == R.id.menu_ctrl_break) {
				pressBreak(true, false);
			} else if (id == R.id.menu_share_screenshot) {
				Sharing.shareScreenshot(this);
			} else if (id == R.id.menu_share_disk) {
				onEmuWait(() -> { saveDiscIfChanged(); return null; });
				handler.postDelayed(() -> Sharing.shareDisk(this, diskInfo), 300);
			} else if (id == R.id.menu_export_disk) {
				exportDisk();
			} else if (id == R.id.menu_blank_disc) {
				newBlankDisc();
			} else if (id == R.id.menu_add_shortcut) {
				Sharing.addToHomeScreen(this, diskInfo);
			} else if (id == R.id.menu_machine) {
				chooseMachine();
			} else if (id == R.id.menu_sideways_roms) {
				chooseSidewaysRomBank();
			} else if (id == R.id.menu_serial_link) {
				showSerialLink();
			} else if (id == R.id.menu_settings) {
				startActivity(new Intent(this, SettingsActivity.class));
			} else if (id == R.id.menu_game_controls) {
				editGameControls();
			} else if (id == R.id.menu_type_command) {
				typeCommand();
			} else if (id == R.id.menu_about) {
				startActivity(new Intent(this, AboutActivity.class));
			} else if (id == R.id.menu_share || id == R.id.menu_input) {
				return false;     // opens the submenu
			} else {
				return false;
			}
			return true;
		});
		popup.show();
	}

	/** "Machine" menu item: choose the emulated BBC model. */
	private void chooseMachine() {
		String[] names = new String[Model.SupportedModels.length];
		for (int i = 0; i < names.length; i++) {
			names[i] = Model.SupportedModels[i].getName();
		}
		int current = Math.min(UserPrefs.getMachine(this), names.length - 1);
		new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
				.setTitle(R.string.menu_machine)
				.setSingleChoiceItems(names, current, (dialog, which) -> {
					dialog.dismiss();
					if (which != current) {
						selectMachine(which);
					}
				})
				.show();
	}

	// ---- Sideways ROMs -----------------------------------------------------

	/** "Sideways ROMs" menu item: pick a spare bank to load a ROM into. */
	// ---- Serial link (RS423 over Wi-Fi) -----------------------------------------

	private static final int REQUEST_LOCAL_NETWORK = 6502;
	private static final String ACCESS_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK";

	SerialLink serialLink;
	private DialogInterface serialDialog;

	/** "Serial link" menu item: host, join, or show the current link. */
	private void showSerialLink() {
		// Android 17 asks the user before an app can reach the local network.
		if (Build.VERSION.SDK_INT >= 37
				&& checkSelfPermission(ACCESS_LOCAL_NETWORK) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
			requestPermissions(new String[] {ACCESS_LOCAL_NETWORK}, REQUEST_LOCAL_NETWORK);
			return;
		}
		dismissSerialDialog();
		com.google.android.material.dialog.MaterialAlertDialogBuilder b =
				new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
				.setTitle(R.string.menu_serial_link);
		switch (serialLink.getState()) {
		case SerialLink.HOSTING:
			b.setMessage(getString(R.string.serial_hosting, hostAddressText()))
					.setNegativeButton(R.string.serial_stop, (d, w) -> serialLink.close())
					.setPositiveButton(R.string.serial_close_dialog, null);
			break;
		case SerialLink.CONNECTING:
			b.setMessage(getString(R.string.serial_connecting, serialLink.getPeer()))
					.setNegativeButton(R.string.serial_stop, (d, w) -> serialLink.close())
					.setPositiveButton(R.string.serial_close_dialog, null);
			break;
		case SerialLink.CONNECTED:
			b.setMessage(getString(R.string.serial_connected_info, serialLink.getPeer()))
					.setNegativeButton(R.string.serial_disconnect, (d, w) -> serialLink.close())
					.setPositiveButton(R.string.serial_close_dialog, null);
			break;
		default:
			b.setMessage(R.string.serial_intro)
					.setPositiveButton(R.string.serial_host, (d, w) -> {
						serialLink.host();
						handler.postDelayed(this::showSerialLink, 300);   // shows the address
					})
					.setNeutralButton(R.string.serial_join, (d, w) -> joinSerialLink())
					.setNegativeButton(android.R.string.cancel, null);
			break;
		}
		serialDialog = b.show();
	}

	@Override
	public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
		super.onRequestPermissionsResult(requestCode, permissions, grantResults);
		if (requestCode == REQUEST_LOCAL_NETWORK) {
			if (grantResults.length > 0 && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
				showSerialLink();
			} else {
				Toast.makeText(this, R.string.serial_needs_permission, Toast.LENGTH_LONG).show();
			}
		}
	}

	private String hostAddressText() {
		List<String> addresses = SerialLink.localAddresses(this);
		String a = addresses.isEmpty() ? getString(R.string.serial_no_network) : TextUtils.join(", ", addresses);
		int port = serialLink.getHostPort();
		return (port == 0 || port == SerialLink.PORT) ? a : a + " (port " + port + ")";
	}

	/** Lists devices hosting on this Wi-Fi, with a way to type an address. */
	private void joinSerialLink() {
		dismissSerialDialog();
		final android.widget.ArrayAdapter<SerialLink.Host> adapter =
				new android.widget.ArrayAdapter<>(this, android.R.layout.simple_list_item_1);
		android.widget.ListView list = new android.widget.ListView(this);
		list.setAdapter(adapter);
		TextView empty = new TextView(this);
		int pad = (int) (24 * getResources().getDisplayMetrics().density);
		empty.setPadding(pad, pad / 2, pad, pad / 2);
		empty.setText(R.string.serial_searching);
		android.widget.FrameLayout frame = new android.widget.FrameLayout(this);
		frame.addView(list);
		frame.addView(empty);
		list.setEmptyView(empty);

		final SerialLink.Discovery discovery = new SerialLink.Discovery(this, hosts -> {
			adapter.clear();
			adapter.addAll(hosts);
		});
		final androidx.appcompat.app.AlertDialog dialog = new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
				.setTitle(R.string.serial_join_title)
				.setView(frame)
				.setNeutralButton(R.string.serial_enter_address, (d, w) -> enterSerialAddress())
				.setNegativeButton(android.R.string.cancel, null)
				.create();
		list.setOnItemClickListener((parent, view, position, id) -> {
			SerialLink.Host h = adapter.getItem(position);
			dialog.dismiss();
			if (h != null) {
				serialLink.join(h.address, h.port);
			}
		});
		dialog.setOnDismissListener(d -> discovery.stop());
		dialog.show();
		serialDialog = dialog;
		discovery.start();
	}

	private void enterSerialAddress() {
		final android.widget.EditText edit = new android.widget.EditText(this);
		edit.setSingleLine();
		edit.setHint(R.string.serial_address_hint);
		edit.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI);
		android.widget.FrameLayout frame = new android.widget.FrameLayout(this);
		int pad = (int) (20 * getResources().getDisplayMetrics().density);
		frame.setPadding(pad, pad / 2, pad, 0);
		frame.addView(edit);
		new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
				.setTitle(R.string.serial_join_title)
				.setMessage(R.string.serial_address_message)
				.setView(frame)
				.setPositiveButton(R.string.serial_join, (d, w) -> {
					String text = edit.getText().toString().trim();
					if (text.isEmpty()) {
						return;
					}
					String host = text;
					int port = SerialLink.PORT;
					int colon = text.lastIndexOf(':');
					if (colon > 0 && text.indexOf(':') == colon) {     // not an IPv6 address
						try {
							port = Integer.parseInt(text.substring(colon + 1));
							host = text.substring(0, colon);
						} catch (NumberFormatException e) {
							// use the whole text as the host
						}
					}
					serialLink.join(host, port);
				})
				.setNegativeButton(android.R.string.cancel, null)
				.show();
	}

	private void dismissSerialDialog() {
		if (serialDialog != null) {
			serialDialog.dismiss();
			serialDialog = null;
		}
	}

	private void onSerialLinkChanged(int state, String message) {
		if (state == SerialLink.CONNECTED) {
			dismissSerialDialog();
			Toast.makeText(this, getString(R.string.serial_connected_toast, serialLink.getPeer()), Toast.LENGTH_LONG).show();
		} else if (state == SerialLink.IDLE && message != null) {
			dismissSerialDialog();
			Toast.makeText(this, message, Toast.LENGTH_LONG).show();
		}
	}

	private void chooseSidewaysRomBank() {
		final int machineIndex = Math.min(UserPrefs.getMachine(this), Model.SupportedModels.length - 1);
		final Model.ModelInfo info = Model.forIndex(machineIndex);
		final List<Integer> banks = new ArrayList<>();
		final List<String> labels = new ArrayList<>();
		for (int bank = 15; bank >= 0; bank--) {
			if (SidewaysRoms.isBuiltIn(info, bank)) {
				continue;
			}
			String title = SidewaysRoms.titleOf(this, machineIndex, bank);
			String empty = SidewaysRoms.isSidewaysRam(info, bank)
					? getString(R.string.rom_bank_empty_ram) : getString(R.string.rom_bank_empty);
			banks.add(bank);
			labels.add(getString(R.string.rom_bank_label, bank, title != null ? title : empty));
		}
		new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
				.setTitle(getString(R.string.rom_dialog_title, info.getName()))
				.setItems(labels.toArray(new String[0]), (d, which) -> onRomBankChosen(machineIndex, banks.get(which)))
				.setNegativeButton(R.string.close, null)
				.show();
	}

	private void onRomBankChosen(int machineIndex, int bank) {
		String title = SidewaysRoms.titleOf(this, machineIndex, bank);
		if (title == null) {
			pickRom(machineIndex, bank);
			return;
		}
		new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
				.setTitle(getString(R.string.rom_bank_label, bank, title))
				.setItems(new String[] {getString(R.string.rom_replace), getString(R.string.rom_remove)}, (d, which) -> {
					if (which == 0) {
						pickRom(machineIndex, bank);
					} else {
						SidewaysRoms.remove(this, machineIndex, bank);
						onEmu(() -> SidewaysRoms.putInBank(model, bank, null));
						pressBreak(true, false);
						Toast.makeText(this, getString(R.string.rom_removed, title, bank), Toast.LENGTH_LONG).show();
					}
				})
				.show();
	}

	private void pickRom(int machineIndex, int bank) {
		pendingRomMachine = machineIndex;
		pendingRomBank = bank;
		romPicker.launch(new String[] {"*/*"});
	}

	/** A ROM file was chosen: check it, keep a copy, load it and restart the BBC. */
	private void onRomPicked(android.net.Uri uri) {
		final int machineIndex = pendingRomMachine, bank = pendingRomBank;
		pendingRomMachine = pendingRomBank = -1;
		if (uri == null || bank < 0) {
			return;
		}
		final android.content.Context app = getApplicationContext();
		common.Network.EXECUTOR.execute(() -> {
			byte[] rom;
			try (java.io.InputStream in = app.getContentResolver().openInputStream(uri)) {
				rom = (in != null) ? SidewaysRoms.read(in) : null;
			} catch (IOException | SecurityException e) {
				rom = null;
			}
			final byte[] image = rom;
			final int message;
			if (image == null) {
				message = R.string.rom_cannot_read;
			} else if (image.length > SidewaysRoms.BANK_SIZE) {
				message = R.string.rom_too_big;
			} else if (!SidewaysRoms.looksLikeRom(image)) {
				message = R.string.rom_not_a_rom;
			} else if (!SidewaysRoms.save(app, machineIndex, bank, image)) {
				message = R.string.rom_cannot_save;
			} else {
				message = 0;
			}
			runOnUiThread(() -> {
				if (message != 0) {
					Toast.makeText(this, message, Toast.LENGTH_LONG).show();
					return;
				}
				// Only load it now if that machine is still the current one
				if (machineIndex == UserPrefs.getMachine(this)) {
					onEmu(() -> SidewaysRoms.putInBank(model, bank, image));
					pressBreak(true, false);
				}
				String title = SidewaysRoms.title(image);
				Toast.makeText(this, getString(R.string.rom_loaded, title != null ? title : "ROM", bank),
						Toast.LENGTH_LONG).show();
			});
		});
	}

	// ---- Game controls ----------------------------------------------------------

	private String currentGameKey() {
		return (diskInfo != null && diskInfo.key != null) ? diskInfo.key : CustomControls.NO_DISK;
	}

	/**
	 * The layout a game gets without its own saved one: its built-in layout
	 * (catalogue games), else the user's default (saved with no disk loaded),
	 * else the standard one.
	 */
	private ControllerInfo defaultControllerFor(String gameKey) {
		ControllerInfo c = Controllers.controllersForKnownDisks.get(gameKey);
		if (c != null) {
			return c;
		}
		if (!CustomControls.NO_DISK.equals(gameKey)) {
			return CustomControls.controllerFor(this, CustomControls.NO_DISK, Controllers.DEFAULT_CONTROLLER);
		}
		return Controllers.DEFAULT_CONTROLLER;
	}

	/** "Game controls": edit this game's on-screen and gamepad keys. */
	private void editGameControls() {
		String key = currentGameKey();
		int[] slots = CustomControls.load(this, key);
		if (slots == null) {
			slots = CustomControls.fromController(currentController != null ? currentController : defaultControllerFor(key));
		}
		String title = (diskInfo != null && diskInfo.title != null) ? diskInfo.title : getString(R.string.controls_no_disk);
		showControlsEditor(key, title, slots);
	}

	private void showControlsEditor(final String gameKey, final String title, final int[] slots) {
		final String[] rows = new String[CustomControls.SLOTS];
		for (int i = 0; i < CustomControls.SLOTS; i++) {
			String slotName = (i < 4) ? getString(DIRECTION_NAMES[i]) : getString(R.string.controls_button, i - 3, GAMEPAD_BUTTONS[i - 4]);
			String keyName = (slots[i] == CustomControls.NONE) ? getString(R.string.controls_none) : CustomControls.keyName(slots[i]);
			rows[i] = slotName + ":  " + keyName;
		}
		new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
				.setTitle(getString(R.string.controls_title, title))
				.setItems(rows, (d, which) -> pickControlKey(gameKey, title, slots, which))
				.setPositiveButton(R.string.controls_save, (d, w) -> {
					CustomControls.save(this, gameKey, slots);
					applyControls(gameKey);
					Toast.makeText(this, R.string.controls_saved, Toast.LENGTH_SHORT).show();
				})
				.setNeutralButton(R.string.controls_reset, (d, w) -> {
					CustomControls.remove(this, gameKey);
					applyControls(gameKey);
					Toast.makeText(this, R.string.controls_reset_done, Toast.LENGTH_SHORT).show();
				})
				.setNegativeButton(android.R.string.cancel, null)
				.show();
	}

	private static final int[] DIRECTION_NAMES = {
		R.string.controls_left, R.string.controls_right, R.string.controls_up, R.string.controls_down};
	private static final String[] GAMEPAD_BUTTONS = {"A", "B", "X", "Y"};

	/** Pick the BBC key for one slot, then come back to the editor. */
	private void pickControlKey(String gameKey, String title, int[] slots, int slot) {
		String[] names = new String[CustomControls.KEY_NAMES.length + 1];
		names[0] = getString(R.string.controls_none);
		System.arraycopy(CustomControls.KEY_NAMES, 0, names, 1, CustomControls.KEY_NAMES.length);
		int checked = (slots[slot] == CustomControls.NONE) ? 0 : CustomControls.keyIndex(slots[slot]) + 1;
		new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
				.setTitle(R.string.controls_pick_key)
				.setSingleChoiceItems(names, checked, (d, which) -> {
					slots[slot] = (which == 0) ? CustomControls.NONE : CustomControls.KEY_CODES[which - 1];
					d.dismiss();
					showControlsEditor(gameKey, title, slots);
				})
				.setOnCancelListener(d -> showControlsEditor(gameKey, title, slots))
				.show();
	}

	/** Use the (possibly just changed) layout now and show the game controls. */
	private void applyControls(String gameKey) {
		setController(CustomControls.controllerFor(this, gameKey, defaultControllerFor(gameKey)));
		showKeyboard(KeyboardState.CONTROLLER);
	}

	// ---- Blank discs and exporting --------------------------------------------

	/** "New blank disc": makes an empty disc, installs it and puts it in the drive. */
	private void newBlankDisc() {
		final Context app = getApplicationContext();
		common.Network.EXECUTOR.execute(() -> {
			DiskInfo made;
			try {
				made = DiskImporter.createBlankDisc(app);
			} catch (IOException e) {
				made = null;
			}
			final DiskInfo disk = made;
			runOnUiThread(() -> {
				if (disk == null) {
					Toast.makeText(this, R.string.blank_disc_failed, Toast.LENGTH_LONG).show();
					return;
				}
				DiskInfo registered = DiskImporter.register(disk);
				loadDisk(registered, false);
				Toast.makeText(this, getString(R.string.blank_disc_made, registered.title), Toast.LENGTH_LONG).show();
			});
		});
	}

	/** "Save disk to device": lets the user pick where to save a copy of the disc. */
	private void exportDisk() {
		if (diskInfo == null || diskInfo.getFile() == null || !diskInfo.getFile().isFile()
				|| DiskImporter.isTape(diskInfo.key)) {
			Toast.makeText(this, R.string.no_disk_loaded, Toast.LENGTH_SHORT).show();
			return;
		}
		onEmuWait(() -> { saveDiscIfChanged(); return null; });
		diskExporter.launch(diskInfo.getFile().getName());
	}

	private void onDiskExportChosen(android.net.Uri uri) {
		if (uri == null || diskInfo == null) {
			return;
		}
		final File source = diskInfo.getFile();
		final Context app = getApplicationContext();
		// Give the background save (if any) a moment to finish, then copy
		handler.postDelayed(() -> common.Network.EXECUTOR.execute(() -> {
			boolean ok;
			try (java.io.InputStream in = new java.io.FileInputStream(source);
			     java.io.OutputStream out = app.getContentResolver().openOutputStream(uri, "wt")) {
				byte[] buf = new byte[8192];
				int n;
				while ((n = in.read(buf)) > 0) {
					out.write(buf, 0, n);
				}
				ok = true;
			} catch (IOException | NullPointerException | SecurityException e) {
				ok = false;
			}
			final boolean saved = ok;
			runOnUiThread(() -> Toast.makeText(this, saved ? R.string.disk_exported : R.string.disk_export_failed,
					Toast.LENGTH_SHORT).show());
		}), 300);
	}

	private void selectMachine(int index) {
		final Model.ModelInfo machine = Model.forIndex(index);
		UserPrefs.setMachine(this, index);
		onEmu(() -> {
			model.loadRoms(getApplicationContext(), machine);
			SidewaysRoms.applyAll(getApplicationContext(), model, index);
			clearRewind();
			if (machine.machine == Model.MACHINE_MASTER) {
				bbcSetCmos(Model.loadCmos(getApplicationContext()));
			}
			bbcSetMachine(machine.machine, machine.swramMask);
		});
		Toast.makeText(this, machine.getName(), Toast.LENGTH_SHORT).show();
	}

	private void openLoadDisk(String tab) {
		Intent intent = new Intent(this, LoadDisk.class);
		intent.putExtra(LoadDisk.EXTRA_START_TAB, tab);
		loadDiskLauncher.launch(intent);
	}

	public void onOpenClicked(View v) {
		Intent intent = new Intent(this, LoadDisk.class);
		intent.putExtra("startTab", 0);
		loadDiskLauncher.launch(intent);
		//startDisksActivity((diskInfo == null) ? 0 : 2); // i.e. start on 'Installed' tab if no disk loaded, 'Saved' tab if a disk *is* loaded
	}




	String hintID;
	int hintResourceID;
	final Runnable showHint = new Runnable() {

		@Override
		public void run() {
			//incrementHintActionCount(hintID);
			Toast.makeText(Beebdroid.this, getString(hintResourceID), Toast.LENGTH_LONG).show();
		}
	};

	private void cancelPendingHints() {
		handler.removeCallbacks(showHint);
	}

	private void hintActioned(String hintID) {
		cancelPendingHints();
		UserPrefs.prefs(this).edit().putBoolean(hintID, true).apply();
	}

	/**
	 * 
	 * @param hintID the identifier we store in shared preferences to say if it's already happened or not
	 * @param hintResourceID the resource ID pointing to the string to display
	 * @param secondsDelay how many seconds until the hint should be shown
	 * returns true if hint shown, false if it was already actioned
	 */
	private boolean showHint(String hintID, int hintResourceID, int secondsDelay) {
		final boolean hintActioned = UserPrefs.prefs(this).getBoolean(hintID, false);
		if (!hintActioned) {
			this.hintID = hintID;
			this.hintResourceID = hintResourceID;
			cancelPendingHints();
			handler.postDelayed(showHint, secondsDelay * 1000);
			return true;
		}
		else {
			return false;
		}
	}


	// 
	// TRIGGERS
	//
	public void setTriggers(ControllerInfo controllerInfo) {
		short[] pc_triggers = {};
		if (controllerInfo.triggers != null) {
			pc_triggers = new short[controllerInfo.triggers.size()];
			for (int i=0 ; i<controllerInfo.triggers.size() ; i++) {
				pc_triggers[i] = controllerInfo.triggers.get(i).pc_trigger;
			}
		}
		final short[] t = pc_triggers;
		onEmu(() -> bbcSetTriggers(t));
		last_trigger = 0;
	}

}