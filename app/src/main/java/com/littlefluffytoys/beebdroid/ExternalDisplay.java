package com.littlefluffytoys.beebdroid;

import android.app.Presentation;
import android.content.Context;
import android.graphics.Color;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.SurfaceView;
import android.view.WindowManager;
import android.widget.FrameLayout;

/**
 * Shows the BBC screen on a second display (HDMI / USB-C, Miracast, or a
 * "cast" display that the system exposes as a presentation display) while
 * the phone or tablet keeps the keyboard and controls.
 */
final class ExternalDisplay implements DisplayManager.DisplayListener {
	private static final String TAG = "ExternalDisplay";

	private final Beebdroid host;
	private final DisplayManager displayManager;
	private final Handler handler = new Handler(Looper.getMainLooper());
	private BbcPresentation presentation;

	ExternalDisplay(Beebdroid host) {
		this.host = host;
		this.displayManager = (DisplayManager) host.getSystemService(Context.DISPLAY_SERVICE);
	}

	void start() {
		if (displayManager == null) {
			return;
		}
		displayManager.registerDisplayListener(this, handler);
		update();
	}

	void stop() {
		if (displayManager != null) {
			displayManager.unregisterDisplayListener(this);
		}
		dismiss();
	}

	boolean isShowing() {
		return presentation != null;
	}

	@Override
	public void onDisplayAdded(int displayId) {
		update();
	}

	@Override
	public void onDisplayRemoved(int displayId) {
		update();
	}

	@Override
	public void onDisplayChanged(int displayId) {
		update();
	}

	private void update() {
		Display[] displays = displayManager.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION);
		Display target = displays.length > 0 ? displays[0] : null;
		if (presentation != null && presentation.getDisplay() != target) {
			dismiss();
		}
		if (presentation == null && target != null) {
			show(target);
		}
	}

	private void show(Display display) {
		BbcPresentation p = new BbcPresentation(host, display);
		try {
			p.show();
		} catch (WindowManager.InvalidDisplayException e) {
			Log.w(TAG, "Display went away", e);
			return;
		}
		presentation = p;
		host.moveScreenTo(p.screen.getHolder(), display.getName());
	}

	private void dismiss() {
		if (presentation != null) {
			BbcPresentation p = presentation;
			presentation = null;
			host.moveScreenTo(null, null);       // back to the built-in screen
			p.dismiss();
		}
	}

	/** A black window with the BBC picture centred at 4:3. */
	private static final class BbcPresentation extends Presentation {
		SurfaceView screen;

		BbcPresentation(Context context, Display display) {
			super(context, display);
		}

		@Override
		protected void onCreate(Bundle savedInstanceState) {
			super.onCreate(savedInstanceState);
			FrameLayout frame = new FrameLayout(getContext());
			frame.setBackgroundColor(Color.BLACK);
			screen = new AspectSurfaceView(getContext());
			frame.addView(screen, new FrameLayout.LayoutParams(
					FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER));
			setContentView(frame);
		}
	}

	/** Fits the largest 4:3 rectangle in the space it is given. */
	private static final class AspectSurfaceView extends SurfaceView {
		AspectSurfaceView(Context context) {
			super(context);
		}

		@Override
		protected void onMeasure(int widthSpec, int heightSpec) {
			int w = MeasureSpec.getSize(widthSpec);
			int h = MeasureSpec.getSize(heightSpec);
			if (w * 3 > h * 4) {
				w = h * 4 / 3;
			} else {
				h = w * 3 / 4;
			}
			setMeasuredDimension(w, h);
		}
	}
}
