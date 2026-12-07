package common;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.UnknownHostException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;

/**
 * Small HTTP helpers built on HttpURLConnection.
 *
 * Work runs on a shared background executor and results are delivered on
 * the main thread. Replaces the old AsyncTask + Apache HttpClient code.
 */
public class Network {

	private static final int TIMEOUT_MS = 20000;
	private static final int MAX_REDIRECTS = 5;

	/** Shared executor for background I/O. */
	public static final ExecutorService EXECUTOR = Executors.newCachedThreadPool();

	/** Main-thread handler for delivering results. */
	public static final Handler MAIN = new Handler(Looper.getMainLooper());

	/**
	 * Cleartext HTTP is blocked by default on current Android, so upgrade
	 * plain http:// URLs to https://.
	 */
	public static String toHttps(String url) {
		if (url != null && url.startsWith("http://")) {
			return "https://" + url.substring(7);
		}
		return url;
	}

	/**
	 * Opens a GET connection, following redirects (including between hosts).
	 * The caller must disconnect() the result.
	 */
	public static HttpURLConnection openGet(String url, long rangeStart) throws IOException {
		String current = toHttps(url);
		for (int i = 0; i <= MAX_REDIRECTS; i++) {
			HttpURLConnection conn = (HttpURLConnection) new URL(current).openConnection();
			conn.setConnectTimeout(TIMEOUT_MS);
			conn.setReadTimeout(TIMEOUT_MS);
			conn.setInstanceFollowRedirects(false);
			if (rangeStart > 0) {
				conn.setRequestProperty("Range", "bytes=" + rangeStart + "-");
			}
			int code = conn.getResponseCode();
			if (code >= 300 && code < 400) {
				String location = conn.getHeaderField("Location");
				conn.disconnect();
				if (location == null) {
					throw new IOException("Redirect without Location");
				}
				current = toHttps(new URL(new URL(current), location).toString());
				continue;
			}
			return conn;
		}
		throw new IOException("Too many redirects");
	}

	public static String readText(InputStream in) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream(4096);
		byte[] buf = new byte[4096];
		int n;
		while ((n = in.read(buf)) != -1) {
			out.write(buf, 0, n);
		}
		return out.toString("UTF-8");
	}

	//
	// DownloadTaskBase
	//
	abstract public static class DownloadTaskBase {
		protected static final String TAG = "DownloadTask";
		protected String errorMessage;
		protected int httpCode;
		private volatile boolean cancelled;
		private Future<?> future;

		// Functions to be implemented by derived classes
		abstract protected String getUrl();
		abstract protected void onError(String errorText);

		/** Runs on the background thread; returns null on failure. */
		abstract protected String doInBackground();

		/** Runs on the main thread with the result of doInBackground(). */
		abstract protected void onPostExecute(String result);

		public final void execute() {
			future = EXECUTOR.submit(() -> {
				final String result = doInBackground();
				MAIN.post(() -> {
					if (!cancelled) {
						onPostExecute(result);
					}
				});
			});
		}

		public final void cancel() {
			cancelled = true;
			if (future != null) {
				future.cancel(true);
			}
		}

		public final boolean isCancelled() {
			return cancelled;
		}

		protected boolean processStatus(HttpURLConnection conn) throws IOException {
			httpCode = conn.getResponseCode();
			Log.d(TAG, "got HTTP " + httpCode);
			if (httpCode != 200 && httpCode != 206) {
				if (httpCode == 403) {
					errorMessage = "Access Denied";
				}
				else {
					errorMessage = "HTTP Error " + httpCode;
				}
				return false;
			}
			return true;
		}

		protected void reportError() {
			if (TextUtils.isEmpty(errorMessage)) {
				errorMessage = "Unspecified error";
			}
			Log.e(TAG, errorMessage);
			onError(errorMessage);
		}
	}

	//
	// DownloadTextTask - a background task for downloading relatively small
	//                    amounts of text.
	//
	abstract public static class DownloadTextTask extends DownloadTaskBase {

		protected String responseETag = "";

		// Functions to be implemented by derived classes
		abstract protected void onDownloadComplete(String str);

		@Override
		protected String doInBackground() {
			HttpURLConnection conn = null;
			try {
				conn = openGet(getUrl(), 0);
				if (!processStatus(conn)) {
					return null;
				}
				String etag = conn.getHeaderField("ETag");
				responseETag = (etag != null) ? etag : "";
				try (InputStream in = conn.getInputStream()) {
					return readText(in);
				}
			}
			catch (UnknownHostException e) {
				errorMessage = "No network";
			}
			catch (IOException e) {
				errorMessage = "Error during download: " + e.getMessage();
			}
			finally {
				if (conn != null) {
					conn.disconnect();
				}
			}
			return null;
		}

		@Override
		protected void onPostExecute(String str) {
			if (str == null) {
				reportError();
				return;
			}
			onDownloadComplete(str);
		}
	}

	//
	// DownloadJsonTask - helper for downloading JSON
	//
	abstract public static class DownloadJsonTask extends DownloadTextTask {

		// Functions to be implemented by derived classes
		abstract protected void onDownloadJsonComplete(Object object) throws JSONException;

		// Parse the text response into JSON
		@Override
		protected final void onDownloadComplete(String str) {
			JSONTokener tokener = new JSONTokener(str);
			try {
				Object object = tokener.nextValue();
				if (object instanceof JSONObject || object instanceof JSONArray) {
					onDownloadJsonComplete(object);
				}
				else {
					onError("JSON response is an unexpected data type");
				}
			} catch (JSONException e) {
				onError("JSONException while parsing response: " + e.getLocalizedMessage());
			}
		}
	}

	//
	// DownloadBinaryTask - a background task for downloading any size any kind of data
	//
	abstract public static class DownloadBinaryTask extends DownloadTaskBase {
		protected String localPath;
		protected long cbTotalSize = -1;
		protected boolean append;
		public String contentType = "";

		// Functions to be implemented by derived classes
		abstract protected void onDownloadComplete();

		public DownloadBinaryTask(String localPath, boolean append) {
			this.localPath = localPath;
			this.append = append;
		}

		@Override
		protected String doInBackground() {
			File outputFile = new File(localPath);
			long cbDownloaded = 0;
			if (outputFile.exists()) {
				if (!append) {
					outputFile.delete();
				}
				else {
					cbDownloaded = outputFile.length();
				}
			}
			HttpURLConnection conn = null;
			try {
				conn = openGet(getUrl(), cbDownloaded);
				if (!processStatus(conn)) {
					return null;
				}
				String type = conn.getContentType();
				contentType = (type != null) ? type : "";
				long cbThisDownloadSize = conn.getContentLengthLong();
				cbTotalSize = cbDownloaded + cbThisDownloadSize;
				byte[] buffer = new byte[16384];
				try (InputStream in = conn.getInputStream();
					 RandomAccessFile output = new RandomAccessFile(localPath, "rw")) {
					if (cbDownloaded > 0) {
						output.seek(cbDownloaded);
					}
					int readBytes;
					while ((readBytes = in.read(buffer)) != -1) {
						output.write(buffer, 0, readBytes);
						if (isCancelled()) {
							return null;
						}
					}
				}
				return "OK";
			}
			catch (IOException e) {
				errorMessage = "Exception in download: " + e.getLocalizedMessage();
			}
			finally {
				if (conn != null) {
					conn.disconnect();
				}
			}
			return null;
		}

		@Override
		protected void onPostExecute(String str) {
			if (str == null) {
				reportError();
				return;
			}
			onDownloadComplete();
		}
	}
}
