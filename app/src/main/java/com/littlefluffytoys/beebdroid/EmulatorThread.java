package com.littlefluffytoys.beebdroid;

import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.os.Process;
import android.util.Log;
import android.view.Surface;
import android.view.SurfaceHolder;

/**
 * Runs the emulator on its own thread instead of the UI thread.
 *
 * - Executes one 1/50s BBC frame per 20ms of real time, catching up after
 *   short stalls and resynchronising after long ones.
 * - Owns the EGL14 context and window surface; all GL calls (made by the
 *   native code during a frame, and the buffer swap in videoCallback) happen
 *   here.
 * - All other native calls (keys, disc loading, resets, save states) are
 *   queued with {@link #post} or {@link #call} and run between frames, so
 *   the native emulator state is only ever touched by this thread.
 * - Queued commands still run while emulation is paused (e.g. a save state
 *   requested while another activity is in front).
 */
final class EmulatorThread extends Thread implements SurfaceHolder.Callback {
	private static final String TAG = "EmulatorThread";
	private static final long FRAME_NS = 20_000_000L;          // 50Hz
	private static final long MAX_LAG_NS = 200_000_000L;       // resync after this
	private static final int MAX_CATCHUP_FRAMES = 3;

	private final Beebdroid host;
	private final Object lock = new Object();
	private final ConcurrentLinkedQueue<Runnable> commands = new ConcurrentLinkedQueue<>();

	// Guarded by lock
	private boolean running = true;
	private boolean paused = true;
	private Surface surface;          // current window surface, or null
	private int width, height;
	private boolean surfaceDirty;     // (re)create the EGL surface

	// EGL state: only touched on this thread
	private EGLDisplay eglDisplay = EGL14.EGL_NO_DISPLAY;
	private EGLContext eglContext = EGL14.EGL_NO_CONTEXT;
	private EGLConfig eglConfig;
	private EGLSurface eglSurface = EGL14.EGL_NO_SURFACE;

	EmulatorThread(Beebdroid host) {
		super("BBC Micro");
		this.host = host;
	}

	// ---- Control (any thread) ------------------------------------------

	void setPaused(boolean p) {
		synchronized (lock) {
			paused = p;
			lock.notifyAll();
		}
	}

	// ---- Fast-forward and rewind (any thread) ---------------------------

	/** Emulated frames per 20ms while fast-forwarding; 1 = normal speed. */
	private volatile int speed = 1;
	private volatile boolean rewinding;
	private volatile boolean rewindEnabled = true;
	private static final long REWIND_STEP_NS = 250_000_000L;   // one second back per step

	void setSpeed(int s) {
		speed = Math.max(1, s);
		wake();
	}

	boolean isFastForwarding() {
		return speed > 1;
	}

	void setRewinding(boolean on) {
		rewinding = on && rewindEnabled;
		wake();
	}

	boolean isRewinding() {
		return rewinding;
	}

	void setRewindEnabled(boolean on) {
		rewindEnabled = on;
		if (!on) {
			rewinding = false;
			post(host::clearRewind);     // free the memory
		}
	}

	boolean isRewindEnabled() {
		return rewindEnabled;
	}

	private void wake() {
		synchronized (lock) {
			lock.notifyAll();
		}
	}

	void shutdown() {
		synchronized (lock) {
			running = false;
			lock.notifyAll();
		}
		try {
			join(2000);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	/** Runs r on the emulator thread between frames. */
	void post(Runnable r) {
		commands.add(r);
		synchronized (lock) {
			lock.notifyAll();
		}
	}

	/** Runs c on the emulator thread and waits for the result. */
	<T> T call(Callable<T> c) {
		if (Thread.currentThread() == this) {
			try {
				return c.call();
			} catch (Exception e) {
				throw new RuntimeException(e);
			}
		}
		FutureTask<T> task = new FutureTask<>(c);
		post(task);
		try {
			return task.get(3, TimeUnit.SECONDS);
		} catch (Exception e) {
			Log.e(TAG, "call failed", e);
			return null;
		}
	}

	boolean isEmulatorThread() {
		return Thread.currentThread() == this;
	}

	// ---- SurfaceHolder.Callback (UI thread) ----------------------------

	@Override
	public void surfaceCreated(SurfaceHolder holder) {
	}

	@Override
	public void surfaceChanged(SurfaceHolder holder, int format, int w, int h) {
		synchronized (lock) {
			surface = holder.getSurface();
			width = w;
			height = h;
			surfaceDirty = true;
			lock.notifyAll();
		}
	}

	@Override
	public void surfaceDestroyed(SurfaceHolder holder) {
		synchronized (lock) {
			surface = null;
			surfaceDirty = true;
			lock.notifyAll();
		}
		// The surface must not be used after this returns, so wait for the
		// emulator thread to let go of it.
		if (isAlive()) {
			call(() -> {
				releaseSurface();
				return null;
			});
		}
	}

	// ---- Thread body ------------------------------------------------------

	@Override
	public void run() {
		Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY);
		openHintSession();
		long next = System.nanoTime();
		try {
			while (true) {
				Surface s;
				boolean dirty;
				int w, h;
				synchronized (lock) {
					while (running && (paused || surface == null)) {
						drainCommands();
						if (surface == null && eglSurface != EGL14.EGL_NO_SURFACE) {
							releaseSurface();
						}
						try {
							lock.wait();
						} catch (InterruptedException e) {
							return;
						}
						next = System.nanoTime();
					}
					if (!running) {
						break;
					}
					s = surface;
					dirty = surfaceDirty;
					surfaceDirty = false;
					w = width;
					h = height;
				}
				drainCommands();

				if (dirty || eglSurface == EGL14.EGL_NO_SURFACE) {
					if (!makeSurface(s)) {
						synchronized (lock) {
							// Wait for a new surface
							if (surface == s) {
								surface = null;
							}
						}
						continue;
					}
					host.bbcInitGl(w, h);
				}

				int frames = 0;
				long now = System.nanoTime();
				if (rewinding) {
					// Step back through the recent snapshots while rewind is held
					if (now >= nextRewindStep) {
						host.rewindStep();
						nextRewindStep = now + REWIND_STEP_NS;
					}
					next = now + FRAME_NS;      // resume smoothly on release
				} else {
					nextRewindStep = 0;
					// Fast-forward runs several frames per 20ms; otherwise one.
					// Run up to a few frames to catch up after short stalls.
					int mult = speed;
					long frameNs = FRAME_NS / mult;
					if (now - next > MAX_LAG_NS) {
						next = now;      // long stall (e.g. debugger, GC): resync
					}
					while (now >= next && frames < MAX_CATCHUP_FRAMES * mult) {
						long start = System.nanoTime();
						int trigger = host.bbcRun();
						host.onFrame(trigger);
						next += frameNs;
						frames++;
						now = System.nanoTime();
						reportWork(now - start);
					}
				}

				long sleepNs = next - System.nanoTime();
				if (sleepNs > 0) {
					synchronized (lock) {
						if (commands.isEmpty() && running && !paused) {
							try {
								lock.wait(sleepNs / 1_000_000L, (int) (sleepNs % 1_000_000L));
							} catch (InterruptedException e) {
								return;
							}
						}
					}
				}
			}
		} finally {
			drainCommands();
			releaseSurface();
			releaseEgl();
			closeHintSession();
		}
	}

	// ---- Performance hints (API 31+) -------------------------------------
	// Tells the CPU governor this thread must finish a frame every 20ms, so
	// it can pick a suitable clock speed/core instead of guessing.

	private Object hintSession;      // PerformanceHintManager.Session
	private long nextRewindStep;
	private int skipCount;

	private void openHintSession() {
		if (android.os.Build.VERSION.SDK_INT < 31) {
			return;
		}
		try {
			android.os.PerformanceHintManager phm = host.getSystemService(android.os.PerformanceHintManager.class);
			if (phm != null) {
				hintSession = phm.createHintSession(new int[] {Process.myTid()}, FRAME_NS);
			}
		} catch (RuntimeException e) {
			Log.w(TAG, "No performance hint session", e);
		}
	}

	private void reportWork(long ns) {
		if (hintSession != null && android.os.Build.VERSION.SDK_INT >= 31) {
			((android.os.PerformanceHintManager.Session) hintSession).reportActualWorkDuration(ns);
		}
	}

	private void closeHintSession() {
		if (hintSession != null && android.os.Build.VERSION.SDK_INT >= 31) {
			((android.os.PerformanceHintManager.Session) hintSession).close();
			hintSession = null;
		}
	}

	private void drainCommands() {
		Runnable r;
		while ((r = commands.poll()) != null) {
			try {
				r.run();
			} catch (RuntimeException e) {
				Log.e(TAG, "command failed", e);
			}
		}
	}

	// ---- EGL (emulator thread) -------------------------------------------

	/** Called from native videoCallback via Beebdroid at the end of a frame. */
	void swapBuffers() {
		// Showing a frame waits for the display (60Hz), which would cap
		// fast-forward at about 1.2x, so only show every Nth frame then.
		int mult = speed;
		if (mult > 1 && (++skipCount % mult) != 0) {
			return;
		}
		if (eglSurface != EGL14.EGL_NO_SURFACE) {
			EGL14.eglSwapBuffers(eglDisplay, eglSurface);
		}
	}

	private boolean makeSurface(Surface s) {
		if (s == null || !s.isValid()) {
			return false;
		}
		if (eglDisplay == EGL14.EGL_NO_DISPLAY && !initEgl()) {
			return false;
		}
		releaseSurface();
		eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, eglConfig, s,
				new int[] {EGL14.EGL_NONE}, 0);
		if (eglSurface == null || eglSurface == EGL14.EGL_NO_SURFACE) {
			Log.e(TAG, "eglCreateWindowSurface failed: 0x" + Integer.toHexString(EGL14.eglGetError()));
			eglSurface = EGL14.EGL_NO_SURFACE;
			return false;
		}
		if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
			Log.e(TAG, "eglMakeCurrent failed: 0x" + Integer.toHexString(EGL14.eglGetError()));
			releaseSurface();
			return false;
		}
		return true;
	}

	private boolean initEgl() {
		eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
		int[] version = new int[2];
		if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) {
			Log.e(TAG, "eglInitialize failed");
			eglDisplay = EGL14.EGL_NO_DISPLAY;
			return false;
		}
		eglConfig = chooseConfig();
		if (eglConfig == null) {
			Log.e(TAG, "no suitable EGL config");
			return false;
		}
		eglContext = EGL14.eglCreateContext(eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT,
				new int[] {EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
		if (eglContext == null || eglContext == EGL14.EGL_NO_CONTEXT) {
			Log.e(TAG, "eglCreateContext failed");
			eglContext = EGL14.EGL_NO_CONTEXT;
			return false;
		}
		return true;
	}

	/** GLES2 window config, preferring RGB565 (as the original did), else RGB888. */
	private EGLConfig chooseConfig() {
		int[][] candidates = {
			{EGL14.EGL_RED_SIZE, 5, EGL14.EGL_GREEN_SIZE, 6, EGL14.EGL_BLUE_SIZE, 5,
			 EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
			 EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT, EGL14.EGL_NONE},
			{EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
			 EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
			 EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT, EGL14.EGL_NONE},
		};
		for (int[] attribs : candidates) {
			EGLConfig[] configs = new EGLConfig[16];
			int[] num = new int[1];
			if (EGL14.eglChooseConfig(eglDisplay, attribs, 0, configs, 0, configs.length, num, 0) && num[0] > 0) {
				int[] v = new int[1];
				for (int i = 0; i < num[0]; i++) {
					EGL14.eglGetConfigAttrib(eglDisplay, configs[i], EGL14.EGL_RED_SIZE, v, 0);
					if (v[0] == attribs[1]) {
						return configs[i];
					}
				}
				return configs[0];
			}
		}
		return null;
	}

	private void releaseSurface() {
		if (eglSurface != EGL14.EGL_NO_SURFACE) {
			EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
			EGL14.eglDestroySurface(eglDisplay, eglSurface);
			eglSurface = EGL14.EGL_NO_SURFACE;
		}
	}

	private void releaseEgl() {
		if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
			if (eglContext != EGL14.EGL_NO_CONTEXT) {
				EGL14.eglDestroyContext(eglDisplay, eglContext);
				eglContext = EGL14.EGL_NO_CONTEXT;
			}
			EGL14.eglTerminate(eglDisplay);
			eglDisplay = EGL14.EGL_NO_DISPLAY;
		}
	}
}
