package com.littlefluffytoys.beebdroid;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.KeyEvent;

/**
 * Game controls chosen by the user, saved per game.
 *
 * A layout has eight slots: Left, Right, Up and Down (the on-screen D-pad
 * and a gamepad's D-pad/stick) and four buttons (on screen, and gamepad
 * A, B, X and Y in that order). Each holds a BBC key, or {@link #NONE}.
 * The layout becomes an ordinary {@link ControllerInfo}, so the on-screen
 * controls and the gamepad (which reads the current controller) both use it.
 */
final class CustomControls {
	static final int NONE = -1;
	static final int SLOTS = 8;
	static final String[] DIRECTIONS = {"Left", "Right", "Up", "Down"};

	/** Used when no disk is loaded: the user's own default layout. */
	static final String NO_DISK = "_nodisk";

	private static final String PREFS = "game_controls";

	private CustomControls() {
	}

	// ---- BBC keys offered in the picker ---------------------------------

	static final String[] KEY_NAMES;
	static final int[] KEY_CODES;

	static {
		Object[][] keys = {
			{"SPACE", BeebKeys.BBCKEY_SPACE}, {"RETURN", BeebKeys.BBCKEY_ENTER},
			{"SHIFT", BeebKeys.BBCKEY_SHIFT}, {"CTRL", BeebKeys.BBCKEY_CTRL},
			{"CAPS LOCK", BeebKeys.BBCKEY_CAPS}, {"SHIFT LOCK", BeebKeys.BBCKEY_SHIFTLOCK},
			{"TAB", BeebKeys.BBCKEY_TAB}, {"ESCAPE", BeebKeys.BBCKEY_ESCAPE},
			{"DELETE", BeebKeys.BBCKEY_DELETE}, {"COPY", BeebKeys.BBCKEY_COPY},
			{"Cursor left", BeebKeys.BBCKEY_ARROW_LEFT}, {"Cursor right", BeebKeys.BBCKEY_ARROW_RIGHT},
			{"Cursor up", BeebKeys.BBCKEY_ARROW_UP}, {"Cursor down", BeebKeys.BBCKEY_ARROW_DOWN},
			{"A", BeebKeys.BBCKEY_A}, {"B", BeebKeys.BBCKEY_B}, {"C", BeebKeys.BBCKEY_C},
			{"D", BeebKeys.BBCKEY_D}, {"E", BeebKeys.BBCKEY_E}, {"F", BeebKeys.BBCKEY_F},
			{"G", BeebKeys.BBCKEY_G}, {"H", BeebKeys.BBCKEY_H}, {"I", BeebKeys.BBCKEY_I},
			{"J", BeebKeys.BBCKEY_J}, {"K", BeebKeys.BBCKEY_K}, {"L", BeebKeys.BBCKEY_L},
			{"M", BeebKeys.BBCKEY_M}, {"N", BeebKeys.BBCKEY_N}, {"O", BeebKeys.BBCKEY_O},
			{"P", BeebKeys.BBCKEY_P}, {"Q", BeebKeys.BBCKEY_Q}, {"R", BeebKeys.BBCKEY_R},
			{"S", BeebKeys.BBCKEY_S}, {"T", BeebKeys.BBCKEY_T}, {"U", BeebKeys.BBCKEY_U},
			{"V", BeebKeys.BBCKEY_V}, {"W", BeebKeys.BBCKEY_W}, {"X", BeebKeys.BBCKEY_X},
			{"Y", BeebKeys.BBCKEY_Y}, {"Z", BeebKeys.BBCKEY_Z},
			{"0", BeebKeys.BBCKEY_0}, {"1", BeebKeys.BBCKEY_1}, {"2", BeebKeys.BBCKEY_2},
			{"3", BeebKeys.BBCKEY_3}, {"4", BeebKeys.BBCKEY_4}, {"5", BeebKeys.BBCKEY_5},
			{"6", BeebKeys.BBCKEY_6}, {"7", BeebKeys.BBCKEY_7}, {"8", BeebKeys.BBCKEY_8},
			{"9", BeebKeys.BBCKEY_9},
			{": (colon)", BeebKeys.BBCKEY_COLON}, {"; (semicolon)", BeebKeys.BBCKEY_SEMICOLON},
			{", (comma)", BeebKeys.BBCKEY_COMMA}, {". (full stop)", BeebKeys.BBCKEY_PERIOD},
			{"/ (slash)", BeebKeys.BBCKEY_SLASH}, {"- (minus)", BeebKeys.BBCKEY_MINUS},
			{"^ (caret)", BeebKeys.BBCKEY_CARET}, {"@", BeebKeys.BBCKEY_AT},
			{"[", BeebKeys.BBCKEY_BRACKET_LEFT_SQ}, {"]", BeebKeys.BBCKEY_BRACKET_RIGHT_SQ},
			{"\\ (backslash)", BeebKeys.BBCKEY_BACKSLASH}, {"_ (underscore)", BeebKeys.BBCKEY_UNDERSCORE},
			{"f0", BeebKeys.BBCKEY_F0}, {"f1", BeebKeys.BBCKEY_F1}, {"f2", BeebKeys.BBCKEY_F2},
			{"f3", BeebKeys.BBCKEY_F3}, {"f4", BeebKeys.BBCKEY_F4}, {"f5", BeebKeys.BBCKEY_F5},
			{"f6", BeebKeys.BBCKEY_F6}, {"f7", BeebKeys.BBCKEY_F7}, {"f8", BeebKeys.BBCKEY_F8},
			{"f9", BeebKeys.BBCKEY_F9},
		};
		KEY_NAMES = new String[keys.length];
		KEY_CODES = new int[keys.length];
		for (int i = 0; i < keys.length; i++) {
			KEY_NAMES[i] = (String) keys[i][0];
			KEY_CODES[i] = (Integer) keys[i][1];
		}
	}

	/** Short name for a key, as shown on buttons ("Z", "SPACE", ":"). */
	static String keyName(int scancode) {
		for (int i = 0; i < KEY_CODES.length; i++) {
			if (KEY_CODES[i] == scancode) {
				String n = KEY_NAMES[i];
				int paren = n.indexOf(" (");
				return paren > 0 ? n.substring(0, paren) : n;
			}
		}
		return "?";
	}

	/** Index in the picker list (for a scancode that may carry SHIFT flags). */
	static int keyIndex(int scancode) {
		for (int i = 0; i < KEY_CODES.length; i++) {
			if (KEY_CODES[i] == scancode) {
				return i;
			}
		}
		for (int i = 0; i < KEY_CODES.length; i++) {
			if ((KEY_CODES[i] & 0xFF) == (scancode & 0xFF)) {
				return i;
			}
		}
		return -1;
	}

	// ---- Layout <-> ControllerInfo ------------------------------------------

	/** Slots taken from an existing layout: its direction keys, then up to four others. */
	static int[] fromController(ControllerInfo c) {
		int[] slots = new int[SLOTS];
		java.util.Arrays.fill(slots, NONE);
		int button = 4;
		if (c == null) {
			return slots;
		}
		for (ControllerInfo.KeyInfo k : c.keyinfos) {
			String label = (k.label != null) ? k.label.trim() : "";
			int dir = -1;
			for (int d = 0; d < 4; d++) {
				if (label.equalsIgnoreCase(DIRECTIONS[d])) {
					dir = d;
				}
			}
			if (dir >= 0) {
				slots[dir] = k.scancode;
			} else if (button < SLOTS) {
				slots[button++] = k.scancode;
			}
		}
		return slots;
	}

	/**
	 * Builds the on-screen layout: a D-pad for the directions on the left,
	 * and the buttons in a 2x2 block on the right (button 1 at the top right).
	 * Gamepad A/B/X/Y follow button order; the D-pad keys also match the
	 * gamepad's D-pad codes.
	 */
	static ControllerInfo toController(int[] slots) {
		ControllerInfo c = new ControllerInfo();
		c.name = "custom";
		int[] dpadKeycodes = {KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
				KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN};
		boolean anyDirection = false;
		for (int d = 0; d < 4; d++) {
			if (slots[d] != NONE) {
				c.addKey(DIRECTIONS[d], keyName(slots[d]), 0, -1, 1f, 1f, slots[d], dpadKeycodes[d]);
				anyDirection = true;
			}
		}
		c.useDPad = anyDirection;
		float[][] pos = {{-1, 0}, {-2, 0}, {-1, 1}, {-2, 1}};
		for (int b = 0; b < 4; b++) {
			int sc = slots[4 + b];
			if (sc != NONE) {
				String name = keyName(sc);
				c.addKey(name, name, pos[b][0], pos[b][1], 1f, 1f, sc);
			}
		}
		return c;
	}

	// ---- Storage -----------------------------------------------------------------

	private static SharedPreferences prefs(Context context) {
		return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
	}

	/** The saved layout for a game, or null if it uses its default. */
	static int[] load(Context context, String gameKey) {
		String s = prefs(context).getString(gameKey, null);
		if (s == null) {
			return null;
		}
		String[] parts = s.split(",");
		if (parts.length != SLOTS) {
			return null;
		}
		int[] slots = new int[SLOTS];
		try {
			for (int i = 0; i < SLOTS; i++) {
				slots[i] = Integer.parseInt(parts[i].trim());
			}
		} catch (NumberFormatException e) {
			return null;
		}
		return slots;
	}

	static void save(Context context, String gameKey, int[] slots) {
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < SLOTS; i++) {
			if (i > 0) {
				sb.append(',');
			}
			sb.append(slots[i]);
		}
		prefs(context).edit().putString(gameKey, sb.toString()).apply();
	}

	static void remove(Context context, String gameKey) {
		prefs(context).edit().remove(gameKey).apply();
	}

	/** The layout to use for a game: the user's, else the given default. */
	static ControllerInfo controllerFor(Context context, String gameKey, ControllerInfo fallback) {
		int[] slots = load(context, gameKey);
		return (slots != null) ? toController(slots) : fallback;
	}
}
