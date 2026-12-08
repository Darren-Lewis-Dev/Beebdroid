package com.littlefluffytoys.beebdroid;

import java.util.ArrayList;
import java.util.List;

import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;

/**
 * Bluetooth / USB gamepad support.
 *
 * A gamepad drives the BBC in two ways at once, so it works with games that
 * use the keyboard and with games that use the BBC analogue joystick:
 *
 * - Directions (D-pad, hat or left stick) press the current game's
 *   Left/Right/Up/Down keys (from its on-screen controller layout) and move
 *   BBC joystick 1 (read with ADVAL).
 * - Face and shoulder buttons press the game's action keys (Fire, Jump, ...)
 *   in order: A = first action, B = second, X = third, Y = fourth;
 *   L1/R1 = first. A, L1 and R1 are also BBC joystick fire.
 * - START = SPACE, SELECT = ESCAPE.
 * - Hold R2 to fast-forward, L2 to rewind.
 * - SELECT+START together (or the MODE/guide button) opens the menu.
 */
final class Gamepad {
	private static final int LEFT = 0, RIGHT = 1, UP = 2, DOWN = 3;
	private static final int SRC_KEY = 1, SRC_AXIS = 2;
	private static final float AXIS_THRESHOLD = 0.5f;
	private static final int[] DPAD_KEYCODES = {
		KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
		KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
	};
	private static final String[] DIRECTION_LABELS = {"left", "right", "up", "down"};

	private final Beebdroid host;
	private final int[] dirSources = new int[4];          // bitmask of SRC_* holding each direction
	private final int[] dirScancode = {-1, -1, -1, -1};    // key currently pressed per direction
	private final android.util.SparseIntArray buttonScancode = new android.util.SparseIntArray();
	private float stickX, stickY;
	private boolean selectDown, startDown;

	/** SELECT+START together opens the menu (for handhelds without a touch toolbar). */
	private boolean menuCombo() {
		if (selectDown && startDown) {
			releaseButton(KeyEvent.KEYCODE_BUTTON_SELECT);
			releaseButton(KeyEvent.KEYCODE_BUTTON_START);
			selectDown = startDown = false;
			host.openMenuFromGamepad();
			return true;
		}
		return false;
	}
	private boolean fireDown;

	Gamepad(Beebdroid host) {
		this.host = host;
	}

	/** True for buttons and D-pad keys that come from a gamepad (not a keyboard). */
	static boolean isGamepadKey(KeyEvent e) {
		int kc = e.getKeyCode();
		if (KeyEvent.isGamepadButton(kc)) {
			return true;
		}
		if (kc >= KeyEvent.KEYCODE_DPAD_UP && kc <= KeyEvent.KEYCODE_DPAD_CENTER) {
			InputDevice d = e.getDevice();
			return d != null && !d.isVirtual()
					&& (d.getSources() & (InputDevice.SOURCE_GAMEPAD | InputDevice.SOURCE_JOYSTICK)) != 0
					&& d.getKeyboardType() != InputDevice.KEYBOARD_TYPE_ALPHABETIC;
		}
		return false;
	}

	static boolean isJoystickMotion(MotionEvent e) {
		return (e.getSource() & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
				&& e.getAction() == MotionEvent.ACTION_MOVE;
	}

	boolean onKey(KeyEvent e) {
		if (e.getAction() != KeyEvent.ACTION_DOWN && e.getAction() != KeyEvent.ACTION_UP) {
			return false;
		}
		if (e.getRepeatCount() > 0) {
			return true;
		}
		boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
		switch (e.getKeyCode()) {
			case KeyEvent.KEYCODE_DPAD_LEFT:  setDirection(LEFT, SRC_KEY, down);  return true;
			case KeyEvent.KEYCODE_DPAD_RIGHT: setDirection(RIGHT, SRC_KEY, down); return true;
			case KeyEvent.KEYCODE_DPAD_UP:    setDirection(UP, SRC_KEY, down);    return true;
			case KeyEvent.KEYCODE_DPAD_DOWN:  setDirection(DOWN, SRC_KEY, down);  return true;
			case KeyEvent.KEYCODE_BUTTON_A:
			case KeyEvent.KEYCODE_DPAD_CENTER:
			case KeyEvent.KEYCODE_BUTTON_L1:
			case KeyEvent.KEYCODE_BUTTON_R1:
				fireDown = down;
				updateJoystick();
				button(e.getKeyCode(), 0, down);
				return true;
			case KeyEvent.KEYCODE_BUTTON_B: button(e.getKeyCode(), 1, down); return true;
			case KeyEvent.KEYCODE_BUTTON_X: button(e.getKeyCode(), 2, down); return true;
			case KeyEvent.KEYCODE_BUTTON_Y: button(e.getKeyCode(), 3, down); return true;
			case KeyEvent.KEYCODE_BUTTON_START:
				startDown = down;
				if (menuCombo()) {
					return true;
				}
				fixedKey(e.getKeyCode(), BeebKeys.BBCKEY_SPACE, down);
				return true;
			case KeyEvent.KEYCODE_BUTTON_SELECT:
				selectDown = down;
				if (menuCombo()) {
					return true;
				}
				fixedKey(e.getKeyCode(), BeebKeys.BBCKEY_ESCAPE, down);
				return true;
			case KeyEvent.KEYCODE_BUTTON_MODE:
				if (down) {
					host.openMenuFromGamepad();
				}
				return true;
			case KeyEvent.KEYCODE_BUTTON_R2:
				host.setFastForward(down);       // hold to fast-forward
				return true;
			case KeyEvent.KEYCODE_BUTTON_L2:
				host.setRewinding(down);         // hold to rewind
				return true;
			default:
				return false;
		}
	}

	boolean onMotion(MotionEvent e) {
		InputDevice dev = e.getDevice();
		float x = centered(dev, e, MotionEvent.AXIS_X);
		float y = centered(dev, e, MotionEvent.AXIS_Y);
		float hx = e.getAxisValue(MotionEvent.AXIS_HAT_X);
		float hy = e.getAxisValue(MotionEvent.AXIS_HAT_Y);
		// The hat (D-pad) wins over the stick when both are used
		stickX = (hx != 0) ? hx : x;
		stickY = (hy != 0) ? hy : y;
		setDirection(LEFT, SRC_AXIS, stickX <= -AXIS_THRESHOLD);
		setDirection(RIGHT, SRC_AXIS, stickX >= AXIS_THRESHOLD);
		setDirection(UP, SRC_AXIS, stickY <= -AXIS_THRESHOLD);
		setDirection(DOWN, SRC_AXIS, stickY >= AXIS_THRESHOLD);
		updateJoystick();
		return true;
	}

	/** Releases everything (e.g. when the activity pauses). */
	void releaseAll() {
		for (int d = 0; d < 4; d++) {
			dirSources[d] = 0;
			pressDirection(d, false);
		}
		for (int i = 0; i < buttonScancode.size(); i++) {
			host.bbcKey(buttonScancode.valueAt(i), 0, 0);
		}
		buttonScancode.clear();
		stickX = stickY = 0;
		fireDown = false;
		updateJoystick();
	}

	// ---- internals -----------------------------------------------------

	private static float centered(InputDevice dev, MotionEvent e, int axis) {
		float v = e.getAxisValue(axis);
		InputDevice.MotionRange range = (dev != null) ? dev.getMotionRange(axis, e.getSource()) : null;
		float flat = (range != null) ? range.getFlat() : 0.1f;
		return (Math.abs(v) > flat) ? v : 0;
	}

	private void setDirection(int dir, int src, boolean on) {
		int before = dirSources[dir];
		dirSources[dir] = on ? (before | src) : (before & ~src);
		if ((before == 0) != (dirSources[dir] == 0)) {
			pressDirection(dir, dirSources[dir] != 0);
			if (src == SRC_KEY) {
				updateJoystick();
			}
		}
	}

	private void pressDirection(int dir, boolean down) {
		if (down) {
			int sc = directionScancode(dir);
			if (sc >= 0) {
				dirScancode[dir] = sc;
				host.bbcKey(sc, 0, 1);
			}
		} else if (dirScancode[dir] >= 0) {
			host.bbcKey(dirScancode[dir], 0, 0);
			dirScancode[dir] = -1;
		}
	}

	private void button(int keycode, int actionIndex, boolean down) {
		if (down) {
			int sc = actionScancode(actionIndex);
			if (sc >= 0) {
				buttonScancode.put(keycode, sc);
				host.bbcKey(sc, 0, 1);
			}
		} else {
			releaseButton(keycode);
		}
	}

	private void fixedKey(int keycode, int scancode, boolean down) {
		if (down) {
			buttonScancode.put(keycode, scancode);
			host.bbcKey(scancode, 0, 1);
		} else {
			releaseButton(keycode);
		}
	}

	private void releaseButton(int keycode) {
		int idx = buttonScancode.indexOfKey(keycode);
		if (idx >= 0) {
			host.bbcKey(buttonScancode.valueAt(idx), 0, 0);
			buttonScancode.removeAt(idx);
		}
	}

	private void updateJoystick() {
		float x = stickX, y = stickY;
		if ((dirSources[LEFT] & SRC_KEY) != 0) x = -1;
		if ((dirSources[RIGHT] & SRC_KEY) != 0) x = 1;
		if ((dirSources[UP] & SRC_KEY) != 0) y = -1;
		if ((dirSources[DOWN] & SRC_KEY) != 0) y = 1;
		host.setJoystick(0, Math.round(x * 127), Math.round(y * 127), fireDown);
	}

	private ControllerInfo controller() {
		ControllerInfo c = host.currentControllerInfo();
		return (c != null) ? c : Controllers.DEFAULT_CONTROLLER;
	}

	private int directionScancode(int dir) {
		ControllerInfo c = controller();
		for (ControllerInfo.KeyInfo k : c.keyinfos) {
			if (k.label != null && k.label.trim().equalsIgnoreCase(DIRECTION_LABELS[dir])) {
				return k.scancode;
			}
		}
		ControllerInfo.KeyInfo mapped = c.keyinfosMappedByAndroidKeycode.get(DPAD_KEYCODES[dir]);
		return (mapped != null) ? mapped.scancode : -1;
	}

	/** The game's non-direction keys, in layout order. */
	private int actionScancode(int index) {
		List<Integer> actions = new ArrayList<>();
		for (ControllerInfo.KeyInfo k : controller().keyinfos) {
			String l = (k.label != null) ? k.label.trim().toLowerCase(java.util.Locale.ROOT) : "";
			boolean isDirection = false;
			for (String d : DIRECTION_LABELS) {
				if (l.equals(d)) {
					isDirection = true;
				}
			}
			if (!isDirection) {
				actions.add(k.scancode);
			}
		}
		if (index < actions.size()) {
			return actions.get(index);
		}
		// Sensible defaults when the layout has fewer actions
		int[] defaults = {BeebKeys.BBCKEY_ENTER, BeebKeys.BBCKEY_SPACE, BeebKeys.BBCKEY_SHIFT, BeebKeys.BBCKEY_ESCAPE};
		return defaults[Math.min(index, defaults.length - 1)];
	}
}
