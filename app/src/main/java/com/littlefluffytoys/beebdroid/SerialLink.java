package com.littlefluffytoys.beebdroid;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.BindException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

/**
 * A serial cable over Wi-Fi: joins the BBC's RS423 port to another Beebdroid
 * (or anything that speaks plain TCP, such as a PC running netcat).
 *
 * One device hosts (listens on {@link #PORT} and advertises itself on the
 * local network) and the other joins. The bytes are sent as they are, with
 * nothing added, exactly as they would travel along a cable.
 *
 * The link lives for the whole app process, so it survives the activity
 * being recreated. The native side is fed by {@link #pump} on the emulator
 * thread once a frame; the socket threads never touch the emulator.
 */
final class SerialLink {
	private static final String TAG = "SerialLink";

	static final int PORT = 6502;
	static final String SERVICE_TYPE = "_beebdroid._tcp";

	static final int IDLE = 0;
	static final int HOSTING = 1;
	static final int CONNECTING = 2;
	static final int CONNECTED = 3;

	/** Told about changes, on the main thread. */
	interface Listener {
		/** @param message why the link closed or failed, or null */
		void onSerialLinkChanged(int state, String message);
	}

	@android.annotation.SuppressLint("StaticFieldLeak")    // holds the application context only
	private static SerialLink instance;

	static synchronized SerialLink get(Context context) {
		if (instance == null) {
			instance = new SerialLink(context.getApplicationContext());
		}
		return instance;
	}

	private final Context context;
	private final Handler main = new Handler(Looper.getMainLooper());
	private Listener listener;

	private volatile int state = IDLE;
	private volatile String peer;          // address of the other end
	private volatile int hostPort;
	private ServerSocket server;
	private NsdManager.RegistrationListener registration;
	private volatile Connection connection;

	// Emulator thread only
	private boolean nativeConnected;
	private final byte[] takeBuffer = new byte[4096];

	private SerialLink(Context context) {
		this.context = context;
	}

	void setListener(Listener l) {
		listener = l;
	}

	int getState() {
		return state;
	}

	String getPeer() {
		return peer;
	}

	int getHostPort() {
		return hostPort;
	}

	private void setState(int s, String message) {
		state = s;
		main.post(() -> {
			if (listener != null) {
				listener.onSerialLinkChanged(s, message);
			}
		});
	}

	// ---- Hosting -----------------------------------------------------------------

	/** Waits for another device to join. */
	synchronized void host() {
		close();
		setState(HOSTING, null);
		new Thread(this::acceptOne, "SerialLink host").start();
	}

	private void acceptOne() {
		ServerSocket ss;
		try {
			ss = new ServerSocket();
			ss.setReuseAddress(true);
			try {
				ss.bind(new InetSocketAddress(PORT));
			} catch (BindException e) {
				ss.bind(new InetSocketAddress(0));   // 6502 in use: any free port
			}
		} catch (IOException e) {
			fail("Can't listen for a connection: " + e.getMessage());
			return;
		}
		synchronized (this) {
			if (state != HOSTING) {
				closeQuietly(ss);
				return;
			}
			server = ss;
			hostPort = ss.getLocalPort();
		}
		setState(HOSTING, null);                  // the port is known now
		advertise(hostPort);
		try {
			Socket s = ss.accept();
			synchronized (this) {
				stopHosting();
				if (state != HOSTING) {
					closeQuietly(s);
					return;
				}
				start(s);
			}
		} catch (IOException e) {
			if (state == HOSTING) {
				fail("Stopped waiting: " + e.getMessage());
			}
		}
	}

	private void advertise(int port) {
		NsdManager nsd = (NsdManager) context.getSystemService(Context.NSD_SERVICE);
		if (nsd == null) {
			return;
		}
		NsdServiceInfo info = new NsdServiceInfo();
		info.setServiceName("Beebdroid on " + Build.MODEL);
		info.setServiceType(SERVICE_TYPE);
		info.setPort(port);
		NsdManager.RegistrationListener l = new NsdManager.RegistrationListener() {
			@Override public void onRegistrationFailed(NsdServiceInfo i, int err) {
				Log.w(TAG, "Advertising failed: " + err);
			}
			@Override public void onUnregistrationFailed(NsdServiceInfo i, int err) {
			}
			@Override public void onServiceRegistered(NsdServiceInfo i) {
			}
			@Override public void onServiceUnregistered(NsdServiceInfo i) {
			}
		};
		synchronized (this) {
			if (state != HOSTING) {
				return;
			}
			registration = l;
		}
		try {
			nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, l);
		} catch (RuntimeException e) {
			Log.w(TAG, "Advertising failed", e);
		}
	}

	private synchronized void stopHosting() {
		if (registration != null) {
			NsdManager nsd = (NsdManager) context.getSystemService(Context.NSD_SERVICE);
			try {
				nsd.unregisterService(registration);
			} catch (RuntimeException e) {
				// not registered (yet)
			}
			registration = null;
		}
		if (server != null) {
			closeQuietly(server);
			server = null;
		}
	}

	// ---- Joining -----------------------------------------------------------------

	/** Connects to a device that is hosting. */
	synchronized void join(String host, int port) {
		close();
		peer = host;
		setState(CONNECTING, null);
		new Thread(() -> {
			Socket s = new Socket();
			try {
				s.connect(new InetSocketAddress(host, port), 8000);
				synchronized (this) {
					if (state != CONNECTING) {
						closeQuietly(s);
						return;
					}
					start(s);
				}
			} catch (IOException e) {
				closeQuietly(s);
				if (state == CONNECTING) {
					fail("Can't connect to " + host + ": " + e.getMessage());
				}
			}
		}, "SerialLink join").start();
	}

	// ---- Connected -------------------------------------------------------------

	/** One connection: a socket with a reader and a writer thread. */
	private final class Connection {
		final Socket socket;
		final LinkedBlockingQueue<byte[]> outgoing = new LinkedBlockingQueue<>();
		final Object inLock = new Object();
		final byte[] in = new byte[16384];
		int inLength;
		volatile boolean closed;

		Connection(Socket socket) {
			this.socket = socket;
		}

		void read() {
			byte[] buf = new byte[4096];
			try {
				InputStream is = socket.getInputStream();
				int n;
				while ((n = is.read(buf)) != -1) {
					int off = 0;
					synchronized (inLock) {
						while (off < n) {
							// Wait while the BBC catches up: TCP then slows the sender.
							while (inLength == in.length && !closed) {
								inLock.wait(500);
							}
							if (closed) {
								return;
							}
							int m = Math.min(n - off, in.length - inLength);
							System.arraycopy(buf, off, in, inLength, m);
							inLength += m;
							off += m;
						}
					}
				}
				lost(this, "The other device closed the link");
			} catch (IOException e) {
				lost(this, "The link was broken: " + e.getMessage());
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}

		void write() {
			try {
				OutputStream os = socket.getOutputStream();
				while (!closed) {
					byte[] b = outgoing.take();
					if (b.length == 0) {
						break;                      // close() wakes us with this
					}
					os.write(b);
					os.flush();
				}
			} catch (IOException e) {
				lost(this, "The link was broken: " + e.getMessage());
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}

		void close() {
			closed = true;
			outgoing.offer(new byte[0]);
			synchronized (inLock) {
				inLock.notifyAll();
			}
			closeQuietly(socket);
		}
	}

	private void start(Socket s) {
		try {
			s.setTcpNoDelay(true);
			s.setKeepAlive(true);
		} catch (IOException e) {
			// not fatal
		}
		InetAddress a = s.getInetAddress();
		peer = (a != null) ? a.getHostAddress() : "?";
		Connection c = new Connection(s);
		connection = c;
		new Thread(c::read, "SerialLink read").start();
		new Thread(c::write, "SerialLink write").start();
		setState(CONNECTED, null);
	}

	private synchronized void lost(Connection c, String why) {
		if (connection != c || c.closed) {
			return;
		}
		c.close();
		connection = null;
		setState(IDLE, why);
	}

	private synchronized void fail(String why) {
		stopHosting();
		setState(IDLE, why);
	}

	/** Disconnects, or stops hosting or joining. */
	synchronized void close() {
		stopHosting();
		Connection c = connection;
		connection = null;
		if (c != null) {
			c.close();
		}
		if (state != IDLE) {
			setState(IDLE, null);
		}
	}

	/**
	 * Moves bytes between the link and the emulated RS423 port. Called on the
	 * emulator thread after every frame.
	 */
	void pump(Beebdroid bbc) {
		Connection c = connection;
		boolean connected = (c != null);
		if (connected != nativeConnected) {
			bbc.bbcSerialConnect(connected ? 1 : 0);
			nativeConnected = connected;
		}
		if (c == null) {
			return;
		}
		int n = bbc.bbcSerialTake(takeBuffer);
		if (n > 0) {
			c.outgoing.offer(Arrays.copyOf(takeBuffer, n));
		}
		synchronized (c.inLock) {
			if (c.inLength > 0) {
				int given = bbc.bbcSerialGive(c.in, Math.min(c.inLength, 4096));
				if (given > 0) {
					System.arraycopy(c.in, given, c.in, 0, c.inLength - given);
					c.inLength -= given;
					c.inLock.notifyAll();
				}
			}
		}
	}

	// ---- Finding hosts ---------------------------------------------------------

	/** A device found hosting a serial link. */
	static final class Host {
		final String name;
		final String address;
		final int port;

		Host(String name, String address, int port) {
			this.name = name;
			this.address = address;
			this.port = port;
		}

		@Override
		public String toString() {
			return name + "\n" + address;
		}
	}

	/** Looks for devices hosting a serial link on this network. */
	static final class Discovery {
		interface Callback {
			/** The current list of hosts, on the main thread. */
			void onHostsChanged(List<Host> hosts);
		}

		private final NsdManager nsd;
		private final Callback callback;
		private final Handler main = new Handler(Looper.getMainLooper());
		private final List<Host> hosts = new ArrayList<>();
		private final List<NsdServiceInfo> toResolve = new ArrayList<>();
		private boolean resolving;
		private boolean stopped;
		private NsdManager.DiscoveryListener discovery;

		Discovery(Context context, Callback callback) {
			this.nsd = (NsdManager) context.getSystemService(Context.NSD_SERVICE);
			this.callback = callback;
		}

		void start() {
			if (nsd == null) {
				return;
			}
			discovery = new NsdManager.DiscoveryListener() {
				@Override public void onStartDiscoveryFailed(String type, int err) {
					Log.w(TAG, "Discovery failed: " + err);
				}
				@Override public void onStopDiscoveryFailed(String type, int err) {
				}
				@Override public void onDiscoveryStarted(String type) {
				}
				@Override public void onDiscoveryStopped(String type) {
				}
				@Override public void onServiceFound(NsdServiceInfo info) {
					synchronized (Discovery.this) {
						toResolve.add(info);
					}
					resolveNext();
				}
				@Override public void onServiceLost(NsdServiceInfo info) {
					main.post(() -> {
						for (int i = hosts.size() - 1; i >= 0; i--) {
							if (hosts.get(i).name.equals(info.getServiceName())) {
								hosts.remove(i);
							}
						}
						report();
					});
				}
			};
			try {
				nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discovery);
			} catch (RuntimeException e) {
				Log.w(TAG, "Discovery failed", e);
				discovery = null;
			}
		}

		/** NsdManager resolves one service at a time, so they queue. */
		@SuppressWarnings("deprecation")
		private void resolveNext() {
			NsdServiceInfo next;
			synchronized (this) {
				if (resolving || stopped || toResolve.isEmpty()) {
					return;
				}
				resolving = true;
				next = toResolve.remove(0);
			}
			nsd.resolveService(next, new NsdManager.ResolveListener() {
				@Override public void onResolveFailed(NsdServiceInfo info, int err) {
					done();
				}
				@Override public void onServiceResolved(NsdServiceInfo info) {
					InetAddress a = info.getHost();
					if (a != null) {
						Host h = new Host(info.getServiceName(), a.getHostAddress(), info.getPort());
						main.post(() -> {
							for (int i = hosts.size() - 1; i >= 0; i--) {
								if (hosts.get(i).name.equals(h.name)) {
									hosts.remove(i);
								}
							}
							hosts.add(h);
							report();
						});
					}
					done();
				}
				private void done() {
					synchronized (Discovery.this) {
						resolving = false;
					}
					resolveNext();
				}
			});
		}

		private void report() {
			if (!stopped) {
				callback.onHostsChanged(new ArrayList<>(hosts));
			}
		}

		void stop() {
			synchronized (this) {
				stopped = true;
			}
			if (discovery != null) {
				try {
					nsd.stopServiceDiscovery(discovery);
				} catch (RuntimeException e) {
					// already stopped
				}
				discovery = null;
			}
		}
	}

	// ---- Helpers -------------------------------------------------------------------

	/** This device's IPv4 addresses on its current network (usually one). */
	static List<String> localAddresses(Context context) {
		List<String> list = new ArrayList<>();
		ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
		if (cm == null) {
			return list;
		}
		Network net = cm.getActiveNetwork();
		LinkProperties lp = (net != null) ? cm.getLinkProperties(net) : null;
		if (lp != null) {
			for (LinkAddress la : lp.getLinkAddresses()) {
				if (la.getAddress() instanceof Inet4Address) {
					list.add(la.getAddress().getHostAddress());
				}
			}
		}
		return list;
	}

	private static void closeQuietly(java.io.Closeable c) {
		try {
			c.close();
		} catch (IOException e) {
			// ignore
		}
	}
}
