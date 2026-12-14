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


import android.view.LayoutInflater;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.fragment.app.Fragment;



public class LoadDisk extends AppCompatActivity {
	private static final String TAG="LoadDisk";
	
	private static final String SERVER_ROOT = "https://www.stairwaytohell.com/";
	//private static final String SERVER_ROOT = "http://www.littlefluffytoys.com/beebdroid/";
	private static final int ID_DELETE = 1;
	public static final int ID_RESULT_LOADDISK = 101;
	public static final int ID_RESULT_SAVE = 102;
	public static final int ID_RESULT_RESTORE = 103;
	
	public static final String EXTRA_START_TAB = "startTab";
	public static final String TAB_GAMES = "games";
	public static final String TAB_LOCAL = "local";
	public static final String TAB_SAVED = "saved";
	private static final String STATE_TAB = "tab";
	private String currentTab;

    public static class GamesListFragment extends ListFragment {
        public GamesListFragment() {
            setListAdapter(adapter);
        }

        @Override
        public void onCreate(Bundle savedInstanceState) {
            super.onCreate(savedInstanceState);
            // Start the download once the fragment is attached, not in the
            // constructor: with no network the error came back before the
            // fragment had an activity, and the toast crashed.
            refreshOnlineList();
        }

        @Override
        public void onDestroy() {
            if (downloadTask != null) {
                downloadTask.cancel();
            }
            super.onDestroy();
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
                    if (getActivity() != null) {
                        Toast.makeText(getActivity(), errorText, Toast.LENGTH_SHORT).show();
                    }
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
                    if (contentType.startsWith("application/zip") || onlineDiskInfo.diskUrl.toLowerCase(java.util.Locale.ROOT).endsWith(".zip")) {
                        try {
                            Utils.unzip(tmpFile, targetFile, true);
                        } catch (IOException e) {
                            Toast.makeText(App.app, "Error processing zipped disk image: " + e.toString(), Toast.LENGTH_SHORT).show();
                            return;
                        }
                    }
                    else {
                        tmpFile.renameTo(targetFile);
                    }
                    Toast.makeText(App.app, "Installed OK!", Toast.LENGTH_SHORT).show();
                    selectedDisk = InstalledDisks.add(onlineDiskInfo);
                    // The user may have left this screen while the download ran.
                    Activity activity = getActivity();
                    if (activity != null) {
                        activity.setResult(ID_RESULT_LOADDISK);
                        activity.finish();
                    }
                }
                @Override
                protected void onError(String errorText) {
                    Toast.makeText(App.app, errorText, Toast.LENGTH_SHORT).show();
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
        if (SavedGameInfo.savedGames == null) {
        	SavedGameInfo.init(this);
        }

        findViewById(R.id.tab_games).setOnClickListener(v -> showTab(TAB_GAMES));
        findViewById(R.id.tab_local).setOnClickListener(v -> showTab(TAB_LOCAL));
        findViewById(R.id.tab_saved).setOnClickListener(v -> showTab(TAB_SAVED));

        String tab = (savedInstanceState != null) ? savedInstanceState.getString(STATE_TAB) : null;
        if (tab == null) {
        	tab = getIntent().getStringExtra(EXTRA_START_TAB);
        }
        showTab(tab != null ? tab : TAB_GAMES);
	}

	@Override
	protected void onSaveInstanceState(Bundle out) {
		super.onSaveInstanceState(out);
		out.putString(STATE_TAB, currentTab);
	}

	/** Shows one of the tabs; fragments are kept (hidden) once created. */
	private void showTab(String tab) {
		currentTab = tab;
		findViewById(R.id.tab_games).setSelected(TAB_GAMES.equals(tab));
		findViewById(R.id.tab_local).setSelected(TAB_LOCAL.equals(tab));
		findViewById(R.id.tab_saved).setSelected(TAB_SAVED.equals(tab));

		androidx.fragment.app.FragmentManager fm = getSupportFragmentManager();
		androidx.fragment.app.FragmentTransaction ft = fm.beginTransaction();
		for (String t : new String[] {TAB_GAMES, TAB_LOCAL, TAB_SAVED}) {
			Fragment f = fm.findFragmentByTag(t);
			if (t.equals(tab)) {
				if (f == null) {
					f = TAB_GAMES.equals(t) ? new GamesListFragment()
							: TAB_LOCAL.equals(t) ? new LocalDiskFragment()
							: new SavedGamesFragment();
					ft.add(R.id.tab_content, f, t);
				} else {
					ft.show(f);
				}
			} else if (f != null) {
				ft.hide(f);
			}
		}
		ft.commit();
	}


	public static DiskInfo selectedDisk;
	


	
	/*
	 * "Saved" tab: save states with thumbnails.
	 * Tap a state to show its Restore / Overwrite buttons; long-press to delete.
	 */
	public static class SavedGamesFragment extends ListFragment {
		private int selected = -1;

		private final BaseAdapter adapter = new BaseAdapter() {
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
			public int getViewTypeCount() {
				return 2;
			}

			@Override
			public int getItemViewType(int position) {
				return position == 0 ? 0 : 1;
			}

			@Override
			public View getView(int position, View view, ViewGroup parent) {
				if (position == 0) {
					if (view == null) {
						view = getLayoutInflater().inflate(R.layout.listitem_add_new_saved_game, parent, false);
					}
					Utils.setText(view, R.id.title, getString(R.string.save_new_state));
					return view;
				}
				int index = position - 1;
				SavedGameInfo info = SavedGameInfo.savedGames.get(index);
				if (view == null) {
					view = getLayoutInflater().inflate(R.layout.listitem_savedgame, parent, false);
				}
				ImageView img = view.findViewById(R.id.image);
				img.setImageBitmap(info.thumbnail);
				Utils.setText(view, R.id.title, (info.diskInfo == null) ? getString(R.string.no_disk) : info.diskInfo.title);
				Utils.setText(view, R.id.age, Utils.age(info.timestamp) + " ");

				View buttons = view.findViewById(R.id.buttons);
				boolean expanded = (index == selected);
				buttons.setVisibility(expanded ? View.VISIBLE : View.GONE);
				view.setBackgroundColor(expanded ? 0xffd0d0ff : 0x00000000);
				buttons.findViewById(R.id.btnRestore).setTag(index);
				buttons.findViewById(R.id.btnOverwrite).setTag(index);
				return view;
			}
		};

		@Override
		public void onViewCreated(View view, Bundle savedInstanceState) {
			super.onViewCreated(view, savedInstanceState);
			setListAdapter(adapter);
			getListView().setOnItemLongClickListener((parent, v, position, id) -> {
				if (position == 0) {
					return false;
				}
				final int index = position - 1;
				new com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
						.setMessage(R.string.delete_saved_state)
						.setPositiveButton(R.string.delete, (d, w) -> {
							SavedGameInfo.delete(requireContext(), index);
							selected = -1;
							adapter.notifyDataSetChanged();
						})
						.setNegativeButton(R.string.cancel, null)
						.show();
				return true;
			});
		}

		@Override
		public void onListItemClick(ListView l, View v, int position, long id) {
			if (position == 0) {
				((LoadDisk) requireActivity()).doSave(-1);
				return;
			}
			int index = position - 1;
			selected = (selected == index) ? -1 : index;
			adapter.notifyDataSetChanged();
		}
	}

	public void onOverwriteClicked(View view) {
		doSave((Integer)view.getTag());
	}
	public void onRestoreClicked(View view) {
		doRestore((Integer)view.getTag());
	}
	void doSave(int index) {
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
            final android.content.Context appContext = activity.getApplicationContext();
            Network.EXECUTOR.execute(() -> {
                String name = DiskImporter.displayName(appContext, uri);
                DiskInfo disk = null;
                String error = null;
                try {
                    disk = DiskImporter.importUri(appContext, uri, name);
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
                    selectedDisk = DiskImporter.register(result);
                    activity.setResult(ID_RESULT_LOADDISK);
                    activity.finish();
                });
            });
        }
    }

}