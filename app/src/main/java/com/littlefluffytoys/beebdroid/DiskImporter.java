package com.littlefluffytoys.beebdroid;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.text.TextUtils;

/**
 * Copies disk images from content:// URIs, files or downloads into
 * app-private storage (files/local/), unzipping if necessary.
 *
 * Methods here do blocking I/O and must run off the main thread, except
 * {@link #register}, which must run on the main thread.
 */
public final class DiskImporter {

	/** Largest image accepted (a double-sided 80-track DFS disk is 400 KB). */
	public static final long MAX_DISK_BYTES = 1024 * 1024;

	/** Largest zip accepted. */
	private static final long MAX_ZIP_BYTES = 4 * 1024 * 1024;

	private DiskImporter() {
	}

	/** Best-effort display name for a URI, e.g. "Elite.ssd". */
	public static String displayName(Context context, Uri uri) {
		if ("content".equals(uri.getScheme())) {
			try (Cursor c = context.getContentResolver().query(uri,
					new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
				if (c != null && c.moveToFirst()) {
					String n = c.getString(0);
					if (!TextUtils.isEmpty(n)) {
						return n;
					}
				}
			} catch (RuntimeException e) {
				// Some providers don't support the query; fall through
			}
		}
		String last = uri.getLastPathSegment();
		return !TextUtils.isEmpty(last) ? last : "disk.ssd";
	}

	/** Imports a disk image from a content:// or file:// URI. */
	public static DiskInfo importUri(Context context, Uri uri, String name) throws IOException {
		File tmp = tempFile(context);
		try (InputStream in = context.getContentResolver().openInputStream(uri)) {
			if (in == null) {
				throw new IOException("cannot open " + name);
			}
			copyLimited(in, tmp, MAX_ZIP_BYTES);
		}
		return importFile(context, tmp, name);
	}

	/**
	 * Imports an already-downloaded file (which is consumed). If it is a zip,
	 * the first .ssd/.dsd inside (or else the first entry) is extracted.
	 */
	public static DiskInfo importFile(Context context, File source, String name) throws IOException {
		try {
			File dir = localDir(context);
			String diskName = name;
			File extracted = source;
			if (isZip(source)) {
				extracted = tempFile(context);
				diskName = unzipDisk(source, extracted, name);
			}
			long limit = isTape(diskName) ? MAX_ZIP_BYTES : MAX_DISK_BYTES;
			if (extracted.length() == 0 || extracted.length() > limit) {
				extracted.delete();
				throw new IOException(name + " is not a BBC Micro disk or tape image");
			}
			File target = new File(dir, safeName(diskName));
			if (target.exists()) {
				target.delete();
			}
			if (!extracted.renameTo(target)) {
				throw new IOException("cannot save disk image");
			}
			DiskInfo disk = new DiskInfo();
			disk.key = "local/" + target.getName();
			disk.title = stripExtension(diskName);
			disk.publisher = "Local file";
			return disk;
		} finally {
			source.delete();
		}
	}

	/**
	 * Adds the disk to the installed list, or returns the existing entry
	 * with the same key. Main thread only.
	 */
	public static DiskInfo register(DiskInfo disk) {
		DiskInfo existing = InstalledDisks.getByKey(disk.key);
		return (existing != null) ? existing : InstalledDisks.add(disk);
	}

	/**
	 * Creates an empty 80-track DFS disc ("Blank disc 1.ssd", 2, ...) in the
	 * local disks folder. Not yet registered in the installed list.
	 */
	public static DiskInfo createBlankDisc(Context context) throws IOException {
		File dir = localDir(context);
		int n = 1;
		while (new File(dir, safeName("Blank disc " + n + ".ssd")).exists()) {
			n++;
		}
		String name = "Blank disc " + n + ".ssd";
		byte[] img = new byte[Beebdroid.FULL_SSD_BYTES];
		byte[] title = "BLANK".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
		System.arraycopy(title, 0, img, 0, title.length);   // title (first 8 chars)
		int sectors = 80 * 10;
		img[256 + 4] = 0;                                    // write cycle
		img[256 + 5] = 0;                                    // no files
		img[256 + 6] = (byte) ((sectors >> 8) & 3);          // boot option 0, sectors high bits
		img[256 + 7] = (byte) (sectors & 0xFF);              // sectors low byte
		File tmp = tempFile(context);
		try (java.io.FileOutputStream out = new java.io.FileOutputStream(tmp)) {
			out.write(img);
		}
		return importFile(context, tmp, name);
	}

	/** True for UEF cassette images. */
	public static boolean isTape(String key) {
		return key != null && key.toLowerCase(Locale.ROOT).endsWith(".uef");
	}

	/** True for double-sided (interleaved) .dsd images. */
	public static boolean isDoubleSided(String key) {
		return key != null && key.toLowerCase(Locale.ROOT).endsWith(".dsd");
	}

	// ---- helpers --------------------------------------------------------

	private static File localDir(Context context) throws IOException {
		File dir = new File(context.getFilesDir(), "local");
		if (!dir.isDirectory() && !dir.mkdirs()) {
			throw new IOException("cannot create " + dir);
		}
		return dir;
	}

	private static File tempFile(Context context) throws IOException {
		return File.createTempFile("import", ".tmp", context.getCacheDir());
	}

	private static void copyLimited(InputStream in, File out, long limit) throws IOException {
		long total = 0;
		byte[] buf = new byte[16384];
		try (OutputStream os = new FileOutputStream(out)) {
			int n;
			while ((n = in.read(buf)) != -1) {
				total += n;
				if (total > limit) {
					throw new IOException("file is too large to be a disk image");
				}
				os.write(buf, 0, n);
			}
		}
	}

	private static boolean isZip(File f) throws IOException {
		try (InputStream in = new FileInputStream(f)) {
			byte[] sig = new byte[4];
			return in.read(sig) == 4 && sig[0] == 'P' && sig[1] == 'K' && sig[2] == 3 && sig[3] == 4;
		}
	}

	/** Extracts the best disk entry; returns its file name. */
	private static String unzipDisk(File zip, File out, String zipName) throws IOException {
		String chosen = null;
		// First pass: find a .ssd/.dsd entry
		try (ZipInputStream zin = new ZipInputStream(new FileInputStream(zip))) {
			ZipEntry e;
			String first = null;
			while ((e = zin.getNextEntry()) != null) {
				if (e.isDirectory()) {
					continue;
				}
				String n = e.getName();
				if (first == null) {
					first = n;
				}
				String lower = n.toLowerCase(Locale.ROOT);
				if (lower.endsWith(".ssd") || lower.endsWith(".dsd") || lower.endsWith(".uef")) {
					chosen = n;
					break;
				}
			}
			if (chosen == null) {
				chosen = first;
			}
		}
		if (chosen == null) {
			throw new IOException(zipName + " is empty");
		}
		// Second pass: extract it
		try (ZipInputStream zin = new ZipInputStream(new FileInputStream(zip))) {
			ZipEntry e;
			while ((e = zin.getNextEntry()) != null) {
				if (chosen.equals(e.getName())) {
					copyLimited(zin, out, MAX_ZIP_BYTES);
					break;
				}
			}
		}
		// Use the entry's own file name (without any folder)
		String base = chosen.substring(chosen.lastIndexOf('/') + 1);
		return TextUtils.isEmpty(base) ? stripExtension(zipName) + ".ssd" : base;
	}

	private static String safeName(String name) {
		String s = name.replaceAll("[^A-Za-z0-9._-]", "_");
		return s.isEmpty() || s.startsWith(".") ? "disk" + s : s;
	}

	private static String stripExtension(String name) {
		int dot = name.lastIndexOf('.');
		return (dot > 0) ? name.substring(0, dot) : name;
	}
}
