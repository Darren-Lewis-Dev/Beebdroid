package com.littlefluffytoys.beebdroid;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import common.Packageable;

import android.content.Context;

public class InstalledDisks {
	public static final int CURRENT_VERSION=1;
	
	public static List<DiskInfo> disks = new ArrayList<DiskInfo>();
	private static Map<String, DiskInfo> map = new HashMap<String, DiskInfo>();
	
	public static void load(Context context) {
		// The index used to live in the cache directory, which Android may
		// clear; move it to app files (also included in Auto Backup).
		File index = new File(context.getFilesDir(), "disks.dat");
		File legacy = new File(context.getCacheDir(), "disks.dat");
		if (!index.exists() && legacy.exists() && !legacy.renameTo(index)) {
			index = legacy;
		}
		packageable.load(context, index, CURRENT_VERSION);
		map.clear();
		for (DiskInfo disk : disks) {
			map.put(disk.key, disk);
		}
		rescanLocal(context);
	}

	/** Re-adds imported disks/tapes whose index entries were lost. */
	private static void rescanLocal(Context context) {
		File[] files = new File(context.getFilesDir(), "local").listFiles();
		if (files == null) {
			return;
		}
		boolean added = false;
		for (File f : files) {
			String key = "local/" + f.getName();
			if (f.isFile() && !f.getName().endsWith(".tmp") && !map.containsKey(key)) {
				DiskInfo disk = new DiskInfo();
				disk.key = key;
				int dot = f.getName().lastIndexOf('.');
				disk.title = (dot > 0) ? f.getName().substring(0, dot) : f.getName();
				disk.publisher = "Local file";
				disks.add(disk);
				map.put(key, disk);
				added = true;
			}
		}
		if (added) {
			packageable.save();
		}
	}
	public static int getCount() {
		return disks.size();
	}
	public static DiskInfo getByIndex(int index) {
		return disks.get(index);
	}
	public static DiskInfo getByKey(String key) {
		return map.get(key);
	}
	public static DiskInfo add(DiskInfo diskInfo) {
		disks.add(0, diskInfo);
		map.put(diskInfo.key, diskInfo);
		packageable.save();
		return diskInfo;
	}
	
	static Packageable packageable = new Packageable() {
		@Override
		public void readFromPackage(PackageInputStream in) throws IOException {
			disks = in.readPackageableList(DiskInfo.class);
		}
	
		@Override
		public void writeToPackage(PackageOutputStream out) throws IOException {
			out.writePackageableList(disks);
		}
	};
	
	
	
}
