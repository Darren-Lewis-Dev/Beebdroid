/*
 * Copyright (c) 2015, Little Fluffy Toys Ltd
 * All rights reserved.
 */
package com.littlefluffytoys.beebdroid;

import java.util.Locale;

import android.content.Context;
import android.content.SharedPreferences;

public class UserPrefs {

	public static final String PREFKEY_MACHINE = "Machine";

	public static int getMachine(Context context) {
		return prefs(context).getInt(PREFKEY_MACHINE, 0);
	}

	public static void setMachine(Context context, int index) {
		prefs(context).edit().putInt(PREFKEY_MACHINE, index).apply();
	}

	public static boolean getMouseJoystick(Context context) {
		return prefs(context).getBoolean("MouseJoystick", false);
	}

	public static void setMouseJoystick(Context context, boolean on) {
		prefs(context).edit().putBoolean("MouseJoystick", on).apply();
	}

	public static boolean getPcLetters(Context context) {
		return prefs(context).getBoolean("PcLetters", false);
	}

	public static void setPcLetters(Context context, boolean on) {
		prefs(context).edit().putBoolean("PcLetters", on).apply();
	}

	public static boolean getTrimBorders(Context context) {
		return prefs(context).getBoolean("TrimBorders", true);
	}

	/**
	 * Picture shape: "portrait" (default: true shape in landscape; in portrait
	 * up to 1.6x taller, as the original Beebdroid looked), "true" or "stretch".
	 * Earlier 2.2 test builds had an on/off "KeepShape" switch.
	 */
	public static String getPictureShape(Context context) {
		SharedPreferences p = prefs(context);
		String s = p.getString("PictureShape", null);
		if (s != null) {
			return s;
		}
		return p.getBoolean("KeepShape", true) ? "portrait" : "stretch";
	}

	public static boolean getCrtEffect(Context context) {
		return prefs(context).getBoolean("CrtEffect", false);
	}

	public static boolean getRewind(Context context) {
		return prefs(context).getBoolean("Rewind", true);
	}

	/** Fast-forward multiplier (stored as a string by the Settings list). */
	public static int getFastForwardSpeed(Context context) {
		try {
			return Integer.parseInt(prefs(context).getString("FastForwardSpeed", "4"));
		} catch (NumberFormatException e) {
			return 4;
		}
	}

	/** Same file the old default shared preferences used. */
	public static SharedPreferences prefs(Context context) {
		return context.getSharedPreferences(context.getPackageName() + "_preferences", Context.MODE_PRIVATE);
	}

	private static final String TAG="UserPrefs";
	
	public static final String PREFKEY_ABOUT_CHECKBOX = "AboutCheckbox";
	public static final String PREFKEY_GRANDFATHERED_IN = "GrandfatheredIn";
	
	public static final int ABOUTSCREEN_FIRST_EVER = 0;
	public static final int ABOUTSCREEN_SHOW = 1;
	public static final int ABOUTSCREEN_HIDE = 2;
	
	public static int aboutScreenCheckbox = ABOUTSCREEN_FIRST_EVER;

	public static int getAboutScreenCheckbox(Context context) {
		return prefs(context).getInt(PREFKEY_ABOUT_CHECKBOX, ABOUTSCREEN_FIRST_EVER);
	}
	public static void setAboutScreenCheckbox(Context context, int value) {
		aboutScreenCheckbox = value;
		putInt(context, UserPrefs.PREFKEY_ABOUT_CHECKBOX, aboutScreenCheckbox);
	}

	public static void hideSplashScreen(Context context) {
		setAboutScreenCheckbox(context, ABOUTSCREEN_HIDE);
	}
	
	public static boolean shouldShowSplashScreen(Context context) {
		return (getAboutScreenCheckbox(context) != ABOUTSCREEN_HIDE);
	}
	
	public static void setGrandfatheredIn(Context context, boolean value) {
		putBoolean(context, UserPrefs.PREFKEY_GRANDFATHERED_IN, value);
	}
    static int safeGetPrefsInt(SharedPreferences prefs, String key, int defaultVal) {
    	// This function is stupidly named. The preference must be stored as a string, not an integer.
    	// Be absolutely 100% certain sure that your preference is stored as a string not an integer,
    	// else you have an epic runtime fail
    	return Integer.parseInt(prefs.getString(key, String.valueOf(defaultVal)));
    }
	static float safeGetPrefsFloat(SharedPreferences prefs, String key, float defaultVal) {
		int i = safeGetPrefsInt(prefs, key, (int)(100 * defaultVal));
		return ((float)i)/100f;
	}

	static void refresh(Context context) {
		SharedPreferences prefs = prefs(context);		
		aboutScreenCheckbox = prefs.getInt(PREFKEY_ABOUT_CHECKBOX, ABOUTSCREEN_FIRST_EVER);
		
	}

	static int getInt(Context context, String key, int defaultVal) {
		SharedPreferences prefs = prefs(context);		
	    int intValue = prefs.getInt(key, defaultVal);
	    prefs = null;
	    return intValue; 
	}
	static void putInt(Context context, String key, int val) {
		SharedPreferences prefs = prefs(context);		
		SharedPreferences.Editor editor = prefs.edit();
		editor.putInt(key, val);
		editor.apply();
		editor = null;
		prefs = null;
	}
	static void putLong(Context context, String key, long val) {
		SharedPreferences prefs = prefs(context);		
		SharedPreferences.Editor editor = prefs.edit();
		editor.putLong(key, val);
		editor.apply();
		editor = null;
		prefs = null;
	}
	static void putBoolean(Context context, String key, boolean val) {
		SharedPreferences prefs = prefs(context);		
		SharedPreferences.Editor editor = prefs.edit();
		editor.putBoolean(key, val);
		editor.apply();
		editor = null;
		prefs = null;
	}
	static void putString(Context context, String key, String val) {
		SharedPreferences prefs = prefs(context);		
		SharedPreferences.Editor editor = prefs.edit();
		editor.putString(key, val);
		editor.apply();
		editor = null;
		prefs = null;
	}
}
