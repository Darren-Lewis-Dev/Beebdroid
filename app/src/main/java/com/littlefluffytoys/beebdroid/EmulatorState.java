package com.littlefluffytoys.beebdroid;

import java.nio.ByteBuffer;

import android.media.AudioTrack;

import androidx.lifecycle.ViewModel;

/**
 * Emulator state that must survive configuration changes (rotation,
 * resizing, split-screen). Replaces the old onRetainNonConfigurationInstance()
 * approach, which retained the whole Activity.
 */
public class EmulatorState extends ViewModel {
	boolean initialised;
	Model model;
	AudioTrack audio;
	ByteBuffer audiobuff;
	DiskInfo diskInfo;
	int lastTrigger;
	Object keyboardShowing;
	ControllerInfo currentController;

	@Override
	protected void onCleared() {
		if (audio != null) {
			audio.release();
			audio = null;
		}
	}
}
