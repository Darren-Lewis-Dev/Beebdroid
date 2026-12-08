package com.littlefluffytoys.beebdroid;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;

import android.content.Context;
import android.util.Log;

/**
 * Sideways ROMs the user has added (Wordwise, View, utilities...), like
 * plugging a ROM chip into a spare socket or loading one into sideways RAM.
 *
 * Beebdroid ships no extra ROMs: the user supplies the image. Each machine
 * keeps its own set, stored as files/sideways/m&lt;machine&gt;/bank&lt;n&gt;.rom and
 * put back into the paged ROM buffer whenever that machine's ROMs are loaded.
 */
final class SidewaysRoms {
	private static final String TAG = "SidewaysRoms";
	static final int BANK_SIZE = 16384;

	private SidewaysRoms() {
	}

	private static File dir(Context context, int machineIndex) {
		return new File(new File(context.getFilesDir(), "sideways"), "m" + machineIndex);
	}

	static File file(Context context, int machineIndex, int bank) {
		return new File(dir(context, machineIndex), "bank" + bank + ".rom");
	}

	/** Banks holding one of the machine's own ROMs (not available to the user). */
	static boolean isBuiltIn(Model.ModelInfo info, int bank) {
		if (info.machine == Model.MACHINE_MASTER && bank >= 9) {
			return true;                 // MOS 3.20 ROMs: Terminal, View, ADFS, BASIC, DFS...
		}
		for (String entry : info.roms) {
			if (Integer.parseInt(entry.substring(0, entry.indexOf(':'))) == bank) {
				return true;
			}
		}
		return false;
	}

	static boolean isSidewaysRam(Model.ModelInfo info, int bank) {
		return (info.swramMask & (1 << bank)) != 0;
	}

	/** Copies a ROM image into a bank; 8K images are mirrored, as in a 16K socket. */
	static void putInBank(Model model, int bank, byte[] rom) {
		byte[] image = new byte[BANK_SIZE];
		if (rom != null && rom.length > 0) {
			if (rom.length <= BANK_SIZE / 2) {
				System.arraycopy(rom, 0, image, 0, rom.length);
				System.arraycopy(rom, 0, image, BANK_SIZE / 2, rom.length);
			} else {
				System.arraycopy(rom, 0, image, 0, Math.min(rom.length, BANK_SIZE));
			}
		}
		synchronized (model.roms) {
			model.roms.position(bank * BANK_SIZE);
			model.roms.put(image);
			model.roms.position(0);
		}
	}

	/** Puts the user's ROMs for this machine back after Model.loadRoms(). */
	static void applyAll(Context context, Model model, int machineIndex) {
		Model.ModelInfo info = Model.forIndex(machineIndex);
		for (int bank = 0; bank < 16; bank++) {
			File f = file(context, machineIndex, bank);
			if (f.isFile() && !isBuiltIn(info, bank)) {
				byte[] rom = read(f);
				if (rom != null) {
					putInBank(model, bank, rom);
				}
			}
		}
	}

	/** Title and version from a ROM header, e.g. "Wordwise-Plus 1.4F". */
	static String title(byte[] rom) {
		if (rom == null || rom.length < 10) {
			return null;
		}
		StringBuilder sb = new StringBuilder();
		int i = 9;
		int copyright = rom[7] & 0xFF;
		for (; i < rom.length && i < copyright && rom[i] != 0; i++) {
			char c = (char) (rom[i] & 0x7F);
			sb.append(c >= ' ' ? c : ' ');
		}
		// Optional version string after the title
		if (i + 1 < copyright && rom[i] == 0) {
			sb.append(' ');
			for (i++; i < rom.length && i < copyright && rom[i] != 0; i++) {
				char c = (char) (rom[i] & 0x7F);
				sb.append(c >= ' ' ? c : ' ');
			}
		}
		String t = sb.toString().trim().replaceAll(" +", " ");
		return t.isEmpty() ? null : t;
	}

	/**
	 * Checks for a sideways ROM header: the copyright offset at byte 7 must
	 * point at "\0(C)", as the MOS itself checks before using a ROM.
	 */
	static boolean looksLikeRom(byte[] rom) {
		if (rom == null || rom.length < 16 || rom.length > BANK_SIZE) {
			return false;
		}
		int off = rom[7] & 0xFF;
		return off + 3 < rom.length && rom[off] == 0 && rom[off + 1] == '('
				&& (rom[off + 2] == 'C' || rom[off + 2] == 'c') && rom[off + 3] == ')';
	}

	static String titleOf(Context context, int machineIndex, int bank) {
		File f = file(context, machineIndex, bank);
		if (!f.isFile()) {
			return null;
		}
		String t = title(read(f));
		return (t != null) ? t : "ROM";
	}

	static boolean save(Context context, int machineIndex, int bank, byte[] rom) {
		File f = file(context, machineIndex, bank);
		f.getParentFile().mkdirs();
		try (FileOutputStream out = new FileOutputStream(f)) {
			out.write(rom);
			return true;
		} catch (IOException e) {
			Log.w(TAG, "Cannot save ROM", e);
			return false;
		}
	}

	static void remove(Context context, int machineIndex, int bank) {
		File f = file(context, machineIndex, bank);
		if (f.isFile() && !f.delete()) {
			Log.w(TAG, "Cannot delete " + f);
		}
	}

	/** Reads at most one bank's worth plus one byte (to detect oversized files). */
	static byte[] read(InputStream in) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		byte[] buf = new byte[4096];
		int n;
		while ((n = in.read(buf)) != -1) {
			out.write(buf, 0, n);
			if (out.size() > BANK_SIZE) {
				break;
			}
		}
		return out.toByteArray();
	}

	private static byte[] read(File f) {
		try (FileInputStream in = new FileInputStream(f)) {
			return read(in);
		} catch (IOException e) {
			Log.w(TAG, "Cannot read " + f, e);
			return null;
		}
	}
}
