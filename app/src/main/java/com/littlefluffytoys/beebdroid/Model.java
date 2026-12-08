package com.littlefluffytoys.beebdroid;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;

import android.content.Context;
import android.util.Log;

/**
 * The emulated machine: RAM and paged ROM buffers shared with the native
 * code, and the list of supported machine types.
 */
public class Model {
	// Native machine types (see mem.h)
	public static final int MACHINE_B = 0;
	public static final int MACHINE_BPLUS = 1;
	public static final int MACHINE_MASTER = 2;

	public static class ModelInfo {
		final String name;
		final int machine;
		/** OS ROM asset (16K), or for the Master the 128K MOS image. */
		final String os;
		/** "bank:asset" entries for paged ROMs. */
		final String[] roms;
		/** Bit n set = paged bank n is sideways RAM. */
		final int swramMask;

		ModelInfo(String name, int machine, String os, String[] roms, int swramMask) {
			this.name = name;
			this.machine = machine;
			this.os = os;
			this.roms = roms;
			this.swramMask = swramMask;
		}

		public String getName() {
			return name;
		}
	}

	/** Machines offered in the "Machine" menu. Index 0 is the default. */
	public static final ModelInfo[] SupportedModels = {
		new ModelInfo("BBC Model B", MACHINE_B, "os",
				new String[] {"15:b/DFS-0.9.rom", "14:b/BASIC.ROM"}, 0),
		new ModelInfo("BBC Model B + 64K sideways RAM", MACHINE_B, "os",
				new String[] {"15:b/DFS-0.9.rom", "14:b/BASIC.ROM"}, 0x00F0),
		new ModelInfo("BBC B+ 64K", MACHINE_BPLUS, "bplus/bpos.rom",
				new String[] {"15:b/BASIC.ROM", "13:bplus/dfs226.rom"}, 0),
		new ModelInfo("BBC B+ 128K", MACHINE_BPLUS, "bplus/bpos.rom",
				new String[] {"15:b/BASIC.ROM", "11:bplus/dfs226.rom"},
				(1 << 0) | (1 << 1) | (1 << 12) | (1 << 13)),
		new ModelInfo("BBC Master 128", MACHINE_MASTER, "master/mos320.rom",
				new String[0], 0x00F0),
	};

	/**
	 * Machine for a name given by a launcher or link, or -1 if unknown.
	 * Accepts Beebdroid's names (b, bswram, bplus, bplus128, master), jsbeeb
	 * model names (B-DFS0.9, B, BPlus, Master...) and the menu index (0-4).
	 */
	public static int indexForName(String name) {
		if (name == null) {
			return -1;
		}
		String n = name.trim().toLowerCase(java.util.Locale.ROOT).replace(" ", "").replace("-", "").replace("_", "");
		if (n.isEmpty()) {
			return -1;
		}
		if (n.matches("[0-9]+")) {
			int i = Integer.parseInt(n);
			return (i >= 0 && i < SupportedModels.length) ? i : -1;
		}
		if (n.startsWith("master")) {
			return 4;
		}
		if (n.equals("bplus128") || n.equals("b+128") || n.equals("b+128k") || n.equals("bplus128k")) {
			return 3;
		}
		if (n.startsWith("bplus") || n.startsWith("b+")) {
			return 2;
		}
		if (n.equals("bswram") || n.equals("bsidewaysram") || n.equals("b64k")) {
			return 1;
		}
		if (n.equals("b") || n.equals("modelb") || n.equals("bbcb") || n.startsWith("bdfs") || n.startsWith("bbcbdfs")) {
			return 0;
		}
		return -1;
	}

	public static ModelInfo forIndex(int index) {
		return (index >= 0 && index < SupportedModels.length) ? SupportedModels[index] : SupportedModels[0];
	}

	ModelInfo info;
	ByteBuffer mem;
	ByteBuffer roms;

	public Model() {
		mem = ByteBuffer.allocateDirect(65536);
		roms = ByteBuffer.allocateDirect(16 * 16384);
	}

	private static byte[] readAsset(Context context, String assetPath) {
		try (InputStream strm = context.getAssets().open(assetPath)) {
			java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
			byte[] buf = new byte[16384];
			int n;
			while ((n = strm.read(buf)) != -1) {
				out.write(buf, 0, n);
			}
			return out.toByteArray();
		} catch (IOException e) {
			Log.e("Beebdroid", "Missing ROM " + assetPath, e);
			return null;
		}
	}

	private static void put(ByteBuffer buff, int offset, byte[] data, int from, int len) {
		buff.position(offset);
		buff.put(data, from, len);
		buff.position(0);
	}

	private static final String CMOS_FILE = "master_cmos.bin";

	/** Master CMOS: the saved copy, or the default from B-em. */
	public static byte[] loadCmos(Context context) {
		java.io.File f = new java.io.File(context.getFilesDir(), CMOS_FILE);
		if (f.length() == 64) {
			try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
				byte[] data = new byte[64];
				if (in.read(data) == 64) {
					return data;
				}
			} catch (IOException e) {
				Log.w("Beebdroid", "Cannot read saved CMOS", e);
			}
		}
		byte[] def = readAsset(context, "roms/master/cmos.bin");
		return (def != null) ? def : new byte[64];
	}

	public static void saveCmos(Context context, byte[] data) {
		try (java.io.FileOutputStream out = new java.io.FileOutputStream(
				new java.io.File(context.getFilesDir(), CMOS_FILE))) {
			out.write(data, 0, 64);
		} catch (IOException e) {
			Log.w("Beebdroid", "Cannot save CMOS", e);
		}
	}

	/** Fills the RAM/ROM buffers for a machine. */
	public void loadRoms(Context context, ModelInfo info) {
		this.info = info;
		// Clear all paged ROM/RAM banks
		byte[] zero = new byte[16384];
		for (int bank = 0; bank < 16; bank++) {
			put(roms, bank * 16384, zero, 0, 16384);
		}

		byte[] os = readAsset(context, "roms/" + info.os);
		if (os != null) {
			// OS ROM at &C000
			put(mem, 0xC000, os, 0, 16384);
			// Master MOS image: the OS is followed by ROM banks 9-15
			for (int bank = 9, off = 16384; off + 16384 <= os.length && bank <= 15; bank++, off += 16384) {
				put(roms, bank * 16384, os, off, 16384);
			}
		}
		for (String entry : info.roms) {
			int colon = entry.indexOf(':');
			int bank = Integer.parseInt(entry.substring(0, colon));
			byte[] rom = readAsset(context, "roms/" + entry.substring(colon + 1));
			if (rom != null) {
				put(roms, bank * 16384, rom, 0, Math.min(rom.length, 16384));
			}
		}
	}
}
