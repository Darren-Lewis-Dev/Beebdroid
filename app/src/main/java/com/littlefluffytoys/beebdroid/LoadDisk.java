package com.littlefluffytoys.beebdroid;


import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.json.JSONArray;
import org.json.JSONException;

import common.ImageCache;
import common.Network;
import common.Utils;

import android.app.Activity;
import android.content.Intent;
import android.graphics.drawable.BitmapDrawable;
import android.net.Uri;
import android.os.Bundle;
import androidx.fragment.app.FragmentTabHost;
import androidx.fragment.app.ListFragment;
import androidx.appcompat.app.AppCompatActivity;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.AdapterView.OnItemClickListener;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.Toast;


import android.database.Cursor;
import android.provider.OpenableColumns;
import android.view.LayoutInflater;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.fragment.app.Fragment;

import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;


public class LoadDisk extends AppCompatActivity {
	private static final String TAG="LoadDisk";
	
	private static final String SERVER_ROOT = "https://www.stairwaytohell.com/";
	//private static final String SERVER_ROOT = "http://www.littlefluffytoys.com/beebdroid/";
	private static final int ID_DELETE = 1;
	public static final int ID_RESULT_LOADDISK = 101;
	public static final int ID_RESULT_SAVE = 102;
	public static final int ID_RESULT_RESTORE = 103;
	
	protected FragmentTabHost mTabHost;

    public static class GamesListFragment extends ListFragment {
        public GamesListFragment() {
            setListAdapter(adapter);
            refreshOnlineList();
        }

        List<DiskInfo> onlineDisks = new ArrayList<DiskInfo>();
        BaseAdapter adapter = new BaseAdapter() {

            private static final int TYPE_DISK = 0;
            private static final int TYPE_SEPARATOR = 1;




            @Override
            public int getItemViewType(int position) {
                if (position == 0) {
                    return TYPE_SEPARATOR;
                }
                if (position<=InstalledDisks.disks.size()) {
                    return TYPE_DISK;
                }
                if (position == InstalledDisks.disks.size() + 1) {
                    return TYPE_SEPARATOR;
                }
                return TYPE_DISK;
            }

            @Override
            public int getViewTypeCount() {
                return 2;
            }

            @Override
            public int getCount() {
                return 1+InstalledDisks.disks.size() + 1 + onlineDisks.size();
            }

            @Override
            public String getItem(int position) {
                return null;
            }

            @Override
            public long getItemId(int position) {
                return position;
            }

            public View getView(int position, View view, ViewGroup parent) {
                int rowType = getItemViewType(position);

                if (view == null) {
                    if (rowType == TYPE_DISK) {
                        view = getActivity().getLayoutInflater().inflate(R.layout.listitem_diskinfo, null);
                    } else {
                        view = getActivity().getLayoutInflater().inflate(R.layout.listitem_diskinfo_header, null);
                    }
                }

                if (rowType == TYPE_DISK) {
                    DiskInfo diskInfo = null;
                    if (position <= InstalledDisks.disks.size())  {
                        diskInfo = InstalledDisks.disks.get(position-1);
                    } else {
                        diskInfo = onlineDisks.get(position - (InstalledDisks.disks.size() + 2));
                    }
                    view.setTag(diskInfo);
                    ImageCache.getImage(view, R.id.image, diskInfo.coverUrl);
                    Utils.setText(view, R.id.title, diskInfo.title);
                    Utils.setText(view, R.id.subtitle, diskInfo.publisher);
                    //Utils.setVisibility(view, R.id.installed, (InstalledDisks.getByKey(diskInfo.key) == null) ? View.GONE : View.VISIBLE);
                } else {
                    Utils.setText(view, R.id.title, (position==0) ? "Installed" : "Online");
                }
                return view;
            }

        };

        //
        // Get the list of online disks
        //
        Network.DownloadJsonTask downloadTask;
        private void refreshOnlineList() {
            downloadTask = new Network.DownloadJsonTask() {
                @Override
                protected String getUrl() {
                    return SERVER_ROOT + "beebdroid.json";
                }

                @Override
                protected void onDownloadJsonComplete(Object object) throws JSONException {
                    JSONArray a = (JSONArray)object;
                    onlineDisks.clear();
                    for (int i=0 ; i<a.length() ; i++) {
                        DiskInfo diskInfo = new DiskInfo(a.getJSONObject(i));
                        if (TextUtils.isEmpty(diskInfo.coverUrl)) {
                            diskInfo.coverUrl = SERVER_ROOT + diskInfo.key + ".jpg";
                        }
                        if (TextUtils.isEmpty(diskInfo.diskUrl)) {
                            diskInfo.diskUrl = SERVER_ROOT + diskInfo.key + ".zip";
                        }
                        if (InstalledDisks.getByKey(diskInfo.key) == null) {
                            onlineDisks.add(diskInfo);
                        }
                    }
                    adapter.notifyDataSetChanged();
                }
                @Override
                protected void onError(String errorText) {
                    Toast.makeText(getActivity(), errorText, Toast.LENGTH_SHORT).show();
                }
            };
            downloadTask.execute();
        }


        @Override
        public void onListItemClick(ListView l, View view, int position, long id) {
            DiskInfo diskInfo = (DiskInfo)view.getTag();
            if (diskInfo == null) {
                return; // "Installed" / "Online" section header
            }
            if (null != InstalledDisks.getByKey(diskInfo.key)) {
                getActivity().setResult(ID_RESULT_LOADDISK);
                selectedDisk = (DiskInfo)view.getTag();
                getActivity().finish();
            } else {
                startDownload(diskInfo);
            }
        }

        private void startDownload(final DiskInfo onlineDiskInfo) {
            final File dir = App.app.getFilesDir();
            final File tmpFile = new File(dir, "tmp.bin");
            Network.DownloadBinaryTask task = new Network.DownloadBinaryTask(tmpFile.getAbsolutePath(), false) {
                @Override
                protected String getUrl() {
                    return onlineDiskInfo.diskUrl;
                }

                @Override
                protected void onDownloadComplete() {
                    File targetFile = new File(dir, onlineDiskInfo.key);
                    if (contentType.startsWith("application/zip") || onlineDiskInfo.diskUrl.toLowerCase().endsWith(".zip")) {
                        try {
                            Utils.unzip(tmpFile, targetFile, true);
                        } catch (IOException e) {
                            Toast.makeText(getActivity(), "Error processing zipped disk image: " + e.toString(), Toast.LENGTH_SHORT).show();
                            return;
                        }
                    }
                    else {
                        tmpFile.renameTo(targetFile);
                    }
                    Toast.makeText(getActivity(), "Installed OK!", Toast.LENGTH_SHORT).show();
                    getActivity().setResult(ID_RESULT_LOADDISK);
                    selectedDisk = InstalledDisks.add(onlineDiskInfo);
                    getActivity().finish();
                }
                @Override
                protected void onError(String errorText) {
                    Toast.makeText(getActivity(), errorText, Toast.LENGTH_SHORT).show();
                }

            };
            task.execute();
        }
    }

	/*
	 * ACTIVITY MANAGEMENT (i.e. functions generally called by the OS)
	 */
	@Override
	protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_loaddisk);
        mTabHost = (FragmentTabHost) findViewById(android.R.id.tabhost);
        //mTabHost.setup();
        mTabHost.setup(this, getSupportFragmentManager(), android.R.id.tabcontent);
        //mTabHost.setOnTabChangedListener(this);
        //setupTab("Recent", installedAdapter, R.layout.listview, onInstalledItemClickListener);
        //setupTab("Online", onlineAdapter, R.layout.listview_online, onOnlineItemClickListener);
		//setupTab("Local", localAdapter, R.layout.listview, onInstalledItemClickListener);

        ListFragment frag;

        mTabHost.addTab(
                mTabHost.newTabSpec("games").setIndicator("Games", null),
                GamesListFragment.class, null);

        mTabHost.addTab(
                mTabHost.newTabSpec("local").setIndicator("Local", null),
                LocalDiskFragment.class, null);

        //TabSpec spec = mTabHost.newTabSpec(tag);


        //setupTab("Saved", savedAdapter, R.layout.listview, onSaveItemClickListener);
        //int tab = getIntent().getIntExtra("startTab", 0);
       // mTabHost.setCurrentTab(tab);
        if (SavedGameInfo.savedGames == null) {
        	SavedGameInfo.init(this);
        }
     
	}

	public static DiskInfo selectedDisk;
	


	
	/*
	 * SAVED GAMES ADAPTER
	 */
	BaseAdapter savedAdapter = new BaseAdapter() {
		
		@Override
		public int getCount() {
			return SavedGameInfo.savedGames.size() + 1;
		}
		@Override
		public Object getItem(int position) {
			return null;
		}
	
		@Override
		public long getItemId(int position) {
			return position;
		}
	
		@Override
		public View getView(int position, View view, ViewGroup parent) {
			if (position == 0) {
				return getLayoutInflater().inflate(R.layout.listitem_add_new_saved_game, null);
			}
			position--;
			SavedGameInfo info = SavedGameInfo.savedGames.get(position);
			if (view == null || view.getTag()==null) {
				view = getLayoutInflater().inflate(R.layout.listitem_savedgame, null);
			}
			view.setTag(position);
			
			ImageView img = (ImageView)view.findViewById(R.id.image);
			img.setBackgroundDrawable(new BitmapDrawable(info.thumbnail));
			//img.setImageBitmap(info.thumbnail);
			
			Utils.setText(view, R.id.title, (info.diskInfo==null)? "No disk" : info.diskInfo.title);
			Utils.setText(view, R.id.age, Utils.age(info.timestamp) + " ");
	
			// Expand load/save buttons area
			View buttons = view.findViewById(R.id.buttons);
			if (info.equals(SavedGameInfo.current)) {
				buttons.setVisibility(View.VISIBLE);
				view.setBackgroundColor(0xffd0d0ff);
				buttons.findViewById(R.id.btnRestore).setTag(position);
				buttons.findViewById(R.id.btnOverwrite).setTag(position);
			}
			else {
				buttons.setVisibility(View.GONE);	
				view.setBackgroundDrawable(null);
			}
			return view;
		}
		
	};

	
	OnItemClickListener onOnlineItemClickListener = new OnItemClickListener() {
		@Override
		public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
		}
	};
	OnItemClickListener onSaveItemClickListener = new OnItemClickListener() {
		@Override
        public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
            if (position == 0) {
				doSave(-1);
				return;
			}
			doRestore(position - 1);		
		}
	};
	

	

	
	//
	// Saved states
	//
	/*@Override
	public void onCreateContextMenu(ContextMenu menu, View v, ContextMenu.ContextMenuInfo menuInfo) {
		menu.add(0, ID_DELETE, 0, "Delete");
	}
	@Override
	public boolean onContextItemSelected (MenuItem item) {
		AdapterView.AdapterContextMenuInfo info = (AdapterView.AdapterContextMenuInfo)item.getMenuInfo();
		SavedGameInfo.delete(this, info.position-1);
		adapter.notifyDataSetChanged();
		return true;
	}*/
	
	public void onOverwriteClicked(View view) {
		doSave((Integer)view.getTag());
	}
	public void onRestoreClicked(View view) {
		doRestore((Integer)view.getTag());
	}
	private void doSave(int index) {
		Intent data = new Intent();
		data.putExtra("index", index);
		setResult(ID_RESULT_SAVE, data);
		finish();
	}
	private void doRestore(int index) {
		Intent data = new Intent();
		data.putExtra("index", index);
		setResult(ID_RESULT_RESTORE, data);
		finish();
	}


    public void onCloseClicked(View view) {
        setResult(Activity.RESULT_CANCELED);
        finish();
    }

    /**
     * "Local" tab: picks a disk image with the Storage Access Framework and
     * copies it into app-private storage, so no storage permission is needed.
     */
    public static class LocalDiskFragment extends Fragment {
        private ActivityResultLauncher<String[]> openDocument;

        @Override
        public void onCreate(Bundle savedInstanceState) {
            super.onCreate(savedInstanceState);
            openDocument = registerForActivityResult(
                    new ActivityResultContracts.OpenDocument(), this::onDocumentPicked);
        }

        @Override
        public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
            View view = inflater.inflate(R.layout.fragment_local_disk, container, false);
            view.findViewById(R.id.choose_disk).setOnClickListener(
                    v -> openDocument.launch(new String[] {"*/*"}));
            return view;
        }

        private void onDocumentPicked(Uri uri) {
            if (uri == null || getActivity() == null) {
                return;
            }
            final Activity activity = getActivity();
            final String name = displayName(activity, uri);
            Network.EXECUTOR.execute(() -> {
                String error = null;
                DiskInfo disk = null;
                try {
                    disk = importDisk(activity, uri, name);
                } catch (IOException e) {
                    error = "Could not load " + name + ": " + e.getMessage();
                }
                final DiskInfo result = disk;
                final String errorText = error;
                Network.MAIN.post(() -> {
                    if (activity.isFinishing()) {
                        return;
                    }
                    if (result == null) {
                        Toast.makeText(activity, errorText, Toast.LENGTH_LONG).show();
                        return;
                    }
                    // InstalledDisks is only touched on the main thread
                    DiskInfo existing = InstalledDisks.getByKey(result.key);
                    selectedDisk = (existing != null) ? existing : InstalledDisks.add(result);
                    activity.setResult(ID_RESULT_LOADDISK);
                    activity.finish();
                });
            });
        }

        private static String displayName(Activity activity, Uri uri) {
            try (Cursor c = activity.getContentResolver().query(uri,
                    new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    String n = c.getString(0);
                    if (!TextUtils.isEmpty(n)) {
                        return n;
                    }
                }
            } catch (Exception e) {
                // fall through
            }
            String last = uri.getLastPathSegment();
            return (last != null) ? last : "disk.ssd";
        }

        /** Copies (and unzips if needed) the picked file into app storage. */
        private static DiskInfo importDisk(Activity activity, Uri uri, String name) throws IOException {
            File dir = new File(activity.getFilesDir(), "local");
            if (!dir.isDirectory() && !dir.mkdirs()) {
                throw new IOException("cannot create " + dir);
            }
            String safeName = name.replaceAll("[^A-Za-z0-9._-]", "_");
            File tmp = new File(dir, safeName + ".tmp");
            try (InputStream in = activity.getContentResolver().openInputStream(uri);
                 OutputStream out = new FileOutputStream(tmp)) {
                if (in == null) {
                    throw new IOException("cannot open");
                }
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) != -1) {
                    out.write(buf, 0, n);
                }
            }
            String baseName = safeName;
            File target;
            if (safeName.toLowerCase().endsWith(".zip")) {
                baseName = safeName.substring(0, safeName.length() - 4);
                target = new File(dir, baseName);
                Utils.unzip(tmp, target, true);
            } else {
                target = new File(dir, safeName);
                if (target.exists()) {
                    target.delete();
                }
                if (!tmp.renameTo(target)) {
                    throw new IOException("cannot save disk image");
                }
            }
            DiskInfo disk = new DiskInfo();
            disk.key = "local/" + target.getName();
            disk.title = baseName;
            disk.publisher = "Local file";
            return disk;
        }
    }

}