package com.littlefluffytoys.beebdroid;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.net.Uri;
import android.widget.Toast;

import androidx.core.content.FileProvider;
import androidx.core.content.pm.ShortcutInfoCompat;
import androidx.core.content.pm.ShortcutManagerCompat;
import androidx.core.graphics.drawable.IconCompat;

/**
 * Sharing screenshots and disk images, and launcher shortcuts for games.
 */
final class Sharing {
	/** Intent action for "play this installed disk" (shortcuts). */
	static final String ACTION_PLAY_INSTALLED = "com.littlefluffytoys.beebdroid.PLAY_INSTALLED";
	static final String EXTRA_DISK_KEY = "disk_key";

	/** The emulated display is 672x272; pixels are drawn twice as tall. */
	private static final int SCREEN_W = 672, SCREEN_H = 272;
	private static final int MAX_DYNAMIC_SHORTCUTS = 4;

	private Sharing() {
	}

	private static String authority(Context context) {
		return context.getPackageName() + ".files";
	}

	/** Grabs the current BBC screen at 672x544 (4:3-ish, square pixels). */
	static Bitmap screenshot(Beebdroid beebdroid) {
		Bitmap raw = Bitmap.createBitmap(800, 600, Bitmap.Config.RGB_565);
		beebdroid.getThumbnail(raw);
		Bitmap out = Bitmap.createBitmap(SCREEN_W, SCREEN_H * 2, Bitmap.Config.ARGB_8888);
		new Canvas(out).drawBitmap(raw, new Rect(0, 0, SCREEN_W, SCREEN_H),
				new Rect(0, 0, SCREEN_W, SCREEN_H * 2), new Paint(Paint.FILTER_BITMAP_FLAG));
		raw.recycle();
		return out;
	}

	static void shareScreenshot(Beebdroid beebdroid) {
		Bitmap shot = screenshot(beebdroid);
		File file = new File(new File(beebdroid.getCacheDir(), "shared"), "beebdroid-screenshot.png");
		// Encode the PNG off the UI thread, then show the share sheet
		common.Network.EXECUTOR.execute(() -> {
			boolean ok = writePng(shot, file);
			shot.recycle();
			beebdroid.runOnUiThread(() -> {
				if (!ok) {
					Toast.makeText(beebdroid, "Could not save screenshot", Toast.LENGTH_SHORT).show();
					return;
				}
				Uri uri = FileProvider.getUriForFile(beebdroid, authority(beebdroid), file);
				Intent send = new Intent(Intent.ACTION_SEND)
						.setType("image/png")
						.putExtra(Intent.EXTRA_STREAM, uri)
						.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
				beebdroid.startActivity(Intent.createChooser(send, beebdroid.getString(R.string.menu_share_screenshot)));
			});
		});
	}

	@androidx.annotation.WorkerThread
	private static boolean writePng(Bitmap bmp, File file) {
		file.getParentFile().mkdirs();
		try (FileOutputStream out = new FileOutputStream(file)) {
			return bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
		} catch (IOException e) {
			return false;
		}
	}

	static void shareDisk(Context context, DiskInfo disk) {
		if (disk == null || disk.getFile() == null || !disk.getFile().isFile()) {
			Toast.makeText(context, R.string.no_disk_loaded, Toast.LENGTH_SHORT).show();
			return;
		}
		File file = disk.getFile();
		String name = file.getName();
		String type = DiskImporter.isTape(name) ? "application/octet-stream"
				: (name.toLowerCase(java.util.Locale.ROOT).endsWith(".dsd")
						? "application/vnd.acorn.disc-image.dsd"
						: "application/vnd.acorn.disc-image.ssd");
		try {
			Uri uri = FileProvider.getUriForFile(context, authority(context), file);
			Intent send = new Intent(Intent.ACTION_SEND)
					.setType(type)
					.putExtra(Intent.EXTRA_STREAM, uri)
					.putExtra(Intent.EXTRA_TITLE, disk.title)
					.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
			context.startActivity(Intent.createChooser(send, context.getString(R.string.menu_share_disk)));
		} catch (IllegalArgumentException e) {
			Toast.makeText(context, "This disk can't be shared", Toast.LENGTH_SHORT).show();
		}
	}

	private static Intent playIntent(Context context, DiskInfo disk) {
		return new Intent(ACTION_PLAY_INSTALLED)
				.setClass(context, Beebdroid.class)
				.putExtra(EXTRA_DISK_KEY, disk.key);
	}

	private static String label(DiskInfo disk) {
		String t = (disk.title != null && !disk.title.isEmpty()) ? disk.title : disk.key;
		return t.length() > 24 ? t.substring(0, 24) : t;
	}

	/** Square icon cropped from the current screen. */
	private static IconCompat icon(Beebdroid beebdroid) {
		Bitmap shot = screenshot(beebdroid);
		int size = Math.min(shot.getWidth(), shot.getHeight());
		Bitmap square = Bitmap.createBitmap(shot, (shot.getWidth() - size) / 2, (shot.getHeight() - size) / 2, size, size);
		Bitmap scaled = Bitmap.createScaledBitmap(square, 192, 192, true);
		shot.recycle();
		return IconCompat.createWithBitmap(scaled);
	}

	/** Pins a home-screen shortcut that boots this disk. */
	static void addToHomeScreen(Beebdroid beebdroid, DiskInfo disk) {
		if (disk == null) {
			Toast.makeText(beebdroid, R.string.no_disk_loaded, Toast.LENGTH_SHORT).show();
			return;
		}
		if (!ShortcutManagerCompat.isRequestPinShortcutSupported(beebdroid)) {
			Toast.makeText(beebdroid, "Your launcher doesn't support shortcuts", Toast.LENGTH_SHORT).show();
			return;
		}
		ShortcutInfoCompat info = new ShortcutInfoCompat.Builder(beebdroid, "disk:" + disk.key)
				.setShortLabel(label(disk))
				.setIcon(icon(beebdroid))
				.setIntent(playIntent(beebdroid, disk))
				.build();
		ShortcutManagerCompat.requestPinShortcut(beebdroid, info, null);
	}

	/** Adds the disk to the launcher's long-press "recent games" shortcuts. */
	static void reportPlayed(Context context, DiskInfo disk) {
		if (disk == null || disk.key == null) {
			return;
		}
		try {
			ShortcutInfoCompat info = new ShortcutInfoCompat.Builder(context, "recent:" + disk.key)
					.setShortLabel(label(disk))
					.setIcon(IconCompat.createWithResource(context, R.drawable.icon))
					.setIntent(playIntent(context, disk))
					.build();
			ShortcutManagerCompat.pushDynamicShortcut(context, info);
			// Keep only the most recent few
			List<ShortcutInfoCompat> all = ShortcutManagerCompat.getDynamicShortcuts(context);
			if (all.size() > MAX_DYNAMIC_SHORTCUTS) {
				List<String> remove = new ArrayList<>();
				for (int i = MAX_DYNAMIC_SHORTCUTS; i < all.size(); i++) {
					remove.add(all.get(i).getId());
				}
				ShortcutManagerCompat.removeDynamicShortcuts(context, remove);
			}
		} catch (RuntimeException e) {
			// Shortcuts are a nicety; never fail loading a disk over them
		}
	}
}
