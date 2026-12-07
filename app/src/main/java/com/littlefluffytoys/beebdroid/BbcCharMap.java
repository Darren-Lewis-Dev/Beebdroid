package com.littlefluffytoys.beebdroid;

/**
 * Maps characters to BBC Micro (UK) key codes, for typed/pasted text and for
 * symbols on PC keyboards whose layout differs from the BBC's.
 *
 * Returned codes may carry 0x100 (press with SHIFT) or 0x200 (press without
 * SHIFT); see {@link Beebdroid#bbcKey}. Letters assume CAPS LOCK is on (the
 * BBC default): upper case unshifted, lower case shifted.
 */
final class BbcCharMap {
	static final int NONE = 0xaa;
	private static final int SHIFT = 0x100;
	private static final int NO_SHIFT = 0x200;

	private static final int[] MAP = new int[128];

	static {
		java.util.Arrays.fill(MAP, NONE);
		String letters = "ABCDEFGHIJKLMNOPQRSTUVWXYZ";
		int[] letterCodes = {
			BeebKeys.BBCKEY_A, BeebKeys.BBCKEY_B, BeebKeys.BBCKEY_C, BeebKeys.BBCKEY_D,
			BeebKeys.BBCKEY_E, BeebKeys.BBCKEY_F, BeebKeys.BBCKEY_G, BeebKeys.BBCKEY_H,
			BeebKeys.BBCKEY_I, BeebKeys.BBCKEY_J, BeebKeys.BBCKEY_K, BeebKeys.BBCKEY_L,
			BeebKeys.BBCKEY_M, BeebKeys.BBCKEY_N, BeebKeys.BBCKEY_O, BeebKeys.BBCKEY_P,
			BeebKeys.BBCKEY_Q, BeebKeys.BBCKEY_R, BeebKeys.BBCKEY_S, BeebKeys.BBCKEY_T,
			BeebKeys.BBCKEY_U, BeebKeys.BBCKEY_V, BeebKeys.BBCKEY_W, BeebKeys.BBCKEY_X,
			BeebKeys.BBCKEY_Y, BeebKeys.BBCKEY_Z,
		};
		for (int i = 0; i < 26; i++) {
			MAP[letters.charAt(i)] = letterCodes[i] | NO_SHIFT;
			MAP[Character.toLowerCase(letters.charAt(i))] = letterCodes[i] | SHIFT;
		}
		int[] digits = {
			BeebKeys.BBCKEY_0, BeebKeys.BBCKEY_1, BeebKeys.BBCKEY_2, BeebKeys.BBCKEY_3,
			BeebKeys.BBCKEY_4, BeebKeys.BBCKEY_5, BeebKeys.BBCKEY_6, BeebKeys.BBCKEY_7,
			BeebKeys.BBCKEY_8, BeebKeys.BBCKEY_9,
		};
		for (int i = 0; i < 10; i++) {
			MAP['0' + i] = digits[i] | NO_SHIFT;
		}
		// SHIFT + digit
		String shiftedDigits = "!\"#$%&'()";
		for (int i = 0; i < shiftedDigits.length(); i++) {
			MAP[shiftedDigits.charAt(i)] = digits[i + 1] | SHIFT;
		}
		put(' ', BeebKeys.BBCKEY_SPACE, 0);
		put('\n', BeebKeys.BBCKEY_ENTER, 0);
		put('\r', BeebKeys.BBCKEY_ENTER, 0);
		put('\t', BeebKeys.BBCKEY_TAB, 0);
		put('-', BeebKeys.BBCKEY_MINUS, NO_SHIFT);
		put('=', BeebKeys.BBCKEY_MINUS, SHIFT);
		put('^', BeebKeys.BBCKEY_CARET, NO_SHIFT);
		put('~', BeebKeys.BBCKEY_CARET, SHIFT);
		put('\\', BeebKeys.BBCKEY_BACKSLASH, NO_SHIFT);
		put('|', BeebKeys.BBCKEY_BACKSLASH, SHIFT);
		put('@', BeebKeys.BBCKEY_AT, NO_SHIFT);
		put('[', BeebKeys.BBCKEY_BRACKET_LEFT_SQ, NO_SHIFT);
		put('{', BeebKeys.BBCKEY_BRACKET_LEFT_SQ, SHIFT);
		put('_', BeebKeys.BBCKEY_UNDERSCORE, NO_SHIFT);
		put('`', BeebKeys.BBCKEY_UNDERSCORE, SHIFT);   // the BBC shows this as '£'
		put(';', BeebKeys.BBCKEY_SEMICOLON, NO_SHIFT);
		put('+', BeebKeys.BBCKEY_SEMICOLON, SHIFT);
		put(':', BeebKeys.BBCKEY_COLON, NO_SHIFT);
		put('*', BeebKeys.BBCKEY_COLON, SHIFT);
		put(']', BeebKeys.BBCKEY_BRACKET_RIGHT_SQ, NO_SHIFT);
		put('}', BeebKeys.BBCKEY_BRACKET_RIGHT_SQ, SHIFT);
		put(',', BeebKeys.BBCKEY_COMMA, NO_SHIFT);
		put('<', BeebKeys.BBCKEY_COMMA, SHIFT);
		put('.', BeebKeys.BBCKEY_PERIOD, NO_SHIFT);
		put('>', BeebKeys.BBCKEY_PERIOD, SHIFT);
		put('/', BeebKeys.BBCKEY_SLASH, NO_SHIFT);
		put('?', BeebKeys.BBCKEY_SLASH, SHIFT);
	}

	private static void put(char c, int key, int shift) {
		MAP[c] = (key & 0xff) | shift;
	}

	private BbcCharMap() {
	}

	/** BBC key code for a character, or {@link #NONE}. */
	static int codeFor(char c) {
		if (c == '£') {                       // '£'
			return BeebKeys.BBCKEY_UNDERSCORE | SHIFT;
		}
		return (c < 128) ? MAP[c] : NONE;
	}
}
