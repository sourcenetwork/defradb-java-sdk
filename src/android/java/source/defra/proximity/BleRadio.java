// Copyright 2026 Democratized Data Foundation
//
// Use of this software is governed by the Business Source License
// included in the file licenses/BSL.txt.
//
// As of the Change Date specified in that file, in accordance with
// the Business Source License, use of this software will be governed
// by the Apache License, Version 2.0, included in the file
// licenses/APL.txt.

package source.defra.proximity;

import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothServerSocket;
import android.bluetooth.BluetoothSocket;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.os.Build;
import android.os.ParcelUuid;
import android.util.Log;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import source.defra.DefraLinkHost;
import source.defra.DefraLinks;

/**
 * The Bluetooth LE radio behind {@link DefraProximity}: it advertises this
 * node, scans for others in the same proximity network, reads each new
 * one's node ID and PSM once, reports it to the node, and opens and accepts
 * the L2CAP channels the node's links run over.
 *
 * <p>Its state (the device table, starting and stopping) changes on one
 * event thread. DefraDB's calls into it hand their work to its threads and
 * return at once.</p>
 */
@SuppressLint("MissingPermission")
@TargetApi(Build.VERSION_CODES.Q)
final class BleRadio implements DefraLinkHost {

    /** Where the radio reports its state. */
    interface Sink {
        void attached(DefraLinks links);

        void state(DefraProximity.State state, String detail);

        void detached();
    }

    private static final String TAG = "DefraProximity";
    private static final long SWEEP_MS = 5_000;
    private static final long LOST_AFTER_MS = 30_000;
    private static final long REPORT_EVERY_MS = 10_000;
    private static final long READ_RETRY_MS = 30_000;
    // Android turns a scan running longer than 30 minutes into an
    // opportunistic one, which finds nothing on its own.
    private static final long SCAN_RESTART_MS = 25 * 60_000L;
    private static final int TOKEN_CACHE = 256;
    // How long bytes for a link not registered yet are held.
    private static final long EARLY_MS = 10_000;

    private final Context context;
    private final BluetoothManager manager;
    private final UUID service;
    private final Sink sink;
    private final BleBeacon beacon;

    private final ScheduledExecutorService events = Executors.newSingleThreadScheduledExecutor(
            named("defra-ble-events"));
    private final ExecutorService gattReads = Executors.newSingleThreadExecutor(named("defra-ble-gatt"));
    private final ExecutorService opens = Executors.newCachedThreadPool(named("defra-ble-open"));

    private final AtomicLong nextHandle = new AtomicLong(1);
    private final ConcurrentHashMap<String, Device> byAddress = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Device> byHandle = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, ProximityIds.Info> tokens = new ConcurrentHashMap<>();
    private final Set<String> reading = ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<Long, BleChannel> channels = new ConcurrentHashMap<>();
    private final Set<Long> closing = ConcurrentHashMap.newKeySet();
    // Bytes the node sent to a link before it was registered: the node sends
    // its hello as soon as DefraLinks.opened names the link, which can be
    // before opened returns here. Guarded by itself.
    private final java.util.HashMap<Long, Early> early = new java.util.HashMap<>();

    private volatile DefraLinks links;
    private volatile String peerID;
    private volatile boolean running;
    private BluetoothServerSocket server;
    private BluetoothLeScanner scanner;
    private long scanStartedAt;

    private final ScanCallback scan = new ScanCallback() {
        @Override
        public void onScanResult(int callbackType, ScanResult result) {
            events.execute(() -> seen(result));
        }

        @Override
        public void onBatchScanResults(List<ScanResult> results) {
            events.execute(() -> {
                for (ScanResult result : results) {
                    seen(result);
                }
            });
        }

        @Override
        public void onScanFailed(int errorCode) {
            events.execute(() -> {
                scanner = null;
                sink.state(DefraProximity.State.FAILED, "scanning failed with Android error " + errorCode);
            });
        }
    };

    BleRadio(Context context, String network, Sink sink) {
        this.context = context;
        this.manager = (BluetoothManager) context.getSystemService(Context.BLUETOOTH_SERVICE);
        this.service = ProximityIds.service(network);
        this.sink = sink;
        this.beacon = new BleBeacon(context, manager, service, code -> events.execute(() ->
                sink.state(DefraProximity.State.FAILED, "advertising failed with Android error " + code)));
    }

    // DefraLinkHost: attach and detach run on the application's thread.

    @Override
    public void attach(DefraLinks links) {
        this.links = links;
        this.peerID = DefraProximity.peerID(links.node());
        sink.attached(links);
        events.scheduleWithFixedDelay(this::sweep, 0, SWEEP_MS, TimeUnit.MILLISECONDS);
    }

    @Override
    public void detach() {
        try {
            events.submit(this::stop).get(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            // Stopping is best effort: the node closes either way.
        }
        events.shutdownNow();
        gattReads.shutdownNow();
        opens.shutdownNow();
        links = null;
        sink.detached();
    }

    // DefraLinkHost: these run on DefraDB's network thread and return at once.

    @Override
    public void open(long request, long device) {
        try {
            opens.execute(() -> connect(request, device));
        } catch (RuntimeException e) {
            // Detached: the node is closing.
        }
    }

    @Override
    public int send(long link, byte[] bytes) {
        BleChannel channel = channels.get(link);
        if (channel != null) {
            return channel.send(bytes);
        }
        synchronized (early) {
            channel = channels.get(link);
            if (channel != null) {
                return channel.send(bytes);
            }
            // Not registered yet: held until it is. A link that is gone
            // instead is dropped from here by close or the sweep.
            Early held = early.get(link);
            if (held == null) {
                held = new Early(System.currentTimeMillis());
                early.put(link, held);
            }
            if (held.size + bytes.length > BleChannel.MAX_QUEUED_BYTES) {
                return SEND_FULL;
            }
            held.bytes.add(bytes);
            held.size += bytes.length;
            return SEND_QUEUED;
        }
    }

    @Override
    public void close(long link) {
        synchronized (early) {
            early.remove(link);
        }
        closing.add(link);
        BleChannel channel = channels.get(link);
        if (channel != null) {
            closing.remove(link);
            channel.close();
        }
    }

    @Override
    public void resume(long link) {
        BleChannel channel = channels.get(link);
        if (channel != null) {
            channel.resume();
        }
    }

    /** Starts the radio when it can, at once, instead of at the next sweep. */
    void refresh() {
        try {
            events.execute(this::start);
        } catch (RuntimeException e) {
            // Detached.
        }
    }

    /** Stops the radio until the next refresh or sweep, as when Bluetooth turns off. */
    void pause() {
        try {
            events.execute(this::stop);
        } catch (RuntimeException e) {
            // Detached.
        }
    }

    /** The open links, for a diagnostics screen. */
    List<DefraProximity.Link> links() {
        List<DefraProximity.Link> list = new ArrayList<>();
        for (BleChannel channel : channels.values()) {
            list.add(new DefraProximity.Link(channel.link, channel.address, channel.peerID, channel.inbound,
                    channel.openedAtMs, channel.bytesIn(), channel.bytesOut()));
        }
        return Collections.unmodifiableList(list);
    }

    // Below, on the event thread.

    private void start() {
        if (running || links == null) {
            return;
        }
        DefraProximity.State blocked = DefraProximity.blocked(context);
        if (blocked != null) {
            sink.state(blocked, null);
            return;
        }
        if (peerID == null) {
            sink.state(DefraProximity.State.FAILED, "the node has no P2P identity: proximity needs P2P enabled");
            return;
        }
        try {
            BluetoothAdapter adapter = manager.getAdapter();
            BluetoothServerSocket server = adapter.listenUsingInsecureL2capChannel();
            this.server = server;
            Thread accept = new Thread(() -> accept(server), "defra-ble-accept");
            accept.setDaemon(true);
            accept.start();
            beacon.start(ProximityIds.info(server.getPsm(), peerID),
                    ProximityIds.token(peerID, System.currentTimeMillis()));
            startScan();
            running = true;
            Log.i(TAG, "running: PSM " + server.getPsm() + ", node " + peerID);
            sink.state(DefraProximity.State.RUNNING, null);
        } catch (IOException | RuntimeException e) {
            stop();
            sink.state(DefraProximity.State.FAILED, e.toString());
        }
    }

    private void stop() {
        running = false;
        if (scanner != null) {
            try {
                scanner.stopScan(scan);
            } catch (RuntimeException e) {
                // Bluetooth went off under it.
            }
            scanner = null;
        }
        beacon.stop();
        if (server != null) {
            try {
                server.close();
            } catch (IOException e) {
                // The accept thread ends either way.
            }
            server = null;
        }
        for (BleChannel channel : channels.values()) {
            channel.close();
        }
        DefraLinks links = this.links;
        for (Device device : byHandle.values()) {
            if (links != null && device.reported != 0) {
                links.lost(device.handle);
            }
        }
        byHandle.clear();
        byAddress.clear();
    }

    private void startScan() {
        BluetoothLeScanner scanner = manager.getAdapter().getBluetoothLeScanner();
        if (scanner == null) {
            throw new IllegalStateException("Bluetooth LE scanning is unavailable");
        }
        // A filtered scan keeps running with the screen off; an unfiltered one does not.
        ScanFilter filter = new ScanFilter.Builder().setServiceUuid(new ParcelUuid(service)).build();
        ScanSettings settings = new ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_BALANCED)
                .build();
        scanner.startScan(Collections.singletonList(filter), settings, scan);
        this.scanner = scanner;
        this.scanStartedAt = System.currentTimeMillis();
    }

    private void sweep() {
        if (!running) {
            start();
            return;
        }
        long now = System.currentTimeMillis();
        try {
            beacon.advertise(ProximityIds.token(peerID, now));
            if (scanner == null || now - scanStartedAt > SCAN_RESTART_MS) {
                if (scanner != null) {
                    scanner.stopScan(scan);
                    scanner = null;
                }
                startScan();
            }
        } catch (RuntimeException e) {
            stop();
            sink.state(DefraProximity.State.FAILED, e.toString());
            return;
        }
        synchronized (early) {
            early.values().removeIf(held -> now - held.since > EARLY_MS);
        }
        DefraLinks links = this.links;
        for (Device device : byHandle.values()) {
            if (now - device.lastSeen > LOST_AFTER_MS) {
                byHandle.remove(device.handle);
                byAddress.remove(device.device.getAddress(), device);
                if (links != null && device.reported != 0) {
                    links.lost(device.handle);
                }
            }
        }
    }

    private void seen(ScanResult result) {
        if (!running) {
            return;
        }
        long now = System.currentTimeMillis();
        Device device = deviceFor(result.getDevice());
        device.lastSeen = now;
        if (device.info == null) {
            ScanRecord record = result.getScanRecord();
            byte[] token = record == null ? null : record.getServiceData(new ParcelUuid(service));
            String key = token == null ? null : hex(token);
            ProximityIds.Info known = key == null ? null : tokens.get(key);
            if (known != null) {
                device.info = known;
            } else {
                if (now - device.readFailedAt > READ_RETRY_MS && reading.add(device.device.getAddress())) {
                    gattReads.execute(() -> read(device, key));
                }
                return;
            }
        }
        report(device, now);
    }

    // On the GATT thread: one read at a time.
    private void read(Device device, String token) {
        ProximityIds.Info info = GattInfoReader.read(context, device.device, service);
        reading.remove(device.device.getAddress());
        try {
            events.execute(() -> {
                if (info == null) {
                    Log.i(TAG, "reading " + device.device.getAddress() + "'s node ID failed; retrying in 30 s");
                    device.readFailedAt = System.currentTimeMillis();
                    return;
                }
                Log.i(TAG, device.device.getAddress() + " is node " + info.peerID + ", PSM " + info.psm);
                device.info = info;
                if (token != null) {
                    if (tokens.size() >= TOKEN_CACHE) {
                        tokens.clear();
                    }
                    tokens.put(token, info);
                }
                report(device, System.currentTimeMillis());
            });
        } catch (RuntimeException e) {
            // Detached.
        }
    }

    private void report(Device device, long now) {
        DefraLinks links = this.links;
        if (links == null || device.info.peerID.equals(peerID) || now - device.reported < REPORT_EVERY_MS) {
            return;
        }
        if (links.discovered(device.handle, device.info.peerID)) {
            device.reported = now;
        } else {
            Log.w(TAG, "the node did not take the sighting of " + device.info.peerID);
        }
    }

    // Off the event thread.

    private void connect(long request, long handle) {
        DefraLinks links = this.links;
        Device device = byHandle.get(handle);
        if (links == null) {
            return;
        }
        if (device == null || device.info == null) {
            links.openFailed(request);
            return;
        }
        BluetoothSocket socket = null;
        try {
            socket = device.device.createInsecureL2capChannel(device.info.psm);
            socket.connect();
        } catch (IOException | RuntimeException e) {
            Log.i(TAG, "opening a channel to " + device.info.peerID + " failed: " + e);
            closeQuietly(socket);
            // What was read of the device may be stale (its app restarted on
            // a new PSM): forget it, so the next sighting reads it again.
            // Lost first, so the node does not ask for it again at once.
            forget(device);
            links.openFailed(request);
            return;
        }
        long link = links.opened(request, handle, false);
        if (link == 0) {
            Log.i(TAG, "the node refused the channel to " + device.info.peerID);
            closeQuietly(socket);
            return;
        }
        Log.i(TAG, "link " + link + " out to " + device.info.peerID);
        register(link, socket, device.info.peerID, false);
    }

    // Runs until `server` closes, which stop does.
    private void accept(BluetoothServerSocket server) {
        while (true) {
            BluetoothSocket socket;
            try {
                socket = server.accept();
            } catch (IOException e) {
                return;
            }
            DefraLinks links = this.links;
            Device device = deviceFor(socket.getRemoteDevice());
            long link = links == null ? 0 : links.opened(0, device.handle, true);
            if (link == 0) {
                Log.i(TAG, "the node refused an inbound channel from " + device.device.getAddress());
                closeQuietly(socket);
                continue;
            }
            Log.i(TAG, "link " + link + " in from " + device.device.getAddress());
            register(link, socket, device.info == null ? null : device.info.peerID, true);
        }
    }

    private void register(long link, BluetoothSocket socket, String peer, boolean inbound) {
        BleChannel[] self = new BleChannel[1];
        BleChannel channel = new BleChannel(link, socket, peer, inbound, links, () -> {
            channels.remove(link, self[0]);
            Log.i(TAG, "link " + link + " closed");
        });
        self[0] = channel;
        Early held;
        synchronized (early) {
            channels.put(link, channel);
            held = early.remove(link);
        }
        if (held != null) {
            for (byte[] bytes : held.bytes) {
                channel.send(bytes);
            }
        }
        // A close the node asked for before the channel was registered.
        if (closing.remove(link)) {
            channel.close();
        }
        channel.start();
    }

    private void forget(Device device) {
        byHandle.remove(device.handle);
        byAddress.remove(device.device.getAddress(), device);
        ProximityIds.Info info = device.info;
        if (info != null) {
            tokens.values().removeIf(known -> known == info);
        }
        DefraLinks links = this.links;
        if (links != null && device.reported != 0) {
            links.lost(device.handle);
        }
    }

    private Device deviceFor(BluetoothDevice bluetooth) {
        return byAddress.computeIfAbsent(bluetooth.getAddress(), address -> {
            Device device = new Device(nextHandle.getAndIncrement(), bluetooth);
            byHandle.put(device.handle, device);
            return device;
        });
    }

    private static void closeQuietly(BluetoothSocket socket) {
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException e) {
                // Nothing more to do with it.
            }
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder text = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            text.append(Character.forDigit((b >> 4) & 0xf, 16)).append(Character.forDigit(b & 0xf, 16));
        }
        return text.toString();
    }

    private static java.util.concurrent.ThreadFactory named(String name) {
        return runnable -> {
            Thread thread = new Thread(runnable, name);
            thread.setDaemon(true);
            return thread;
        };
    }

    /** Bytes held for a link not registered yet. */
    private static final class Early {
        final long since;
        final List<byte[]> bytes = new ArrayList<>();
        long size;

        Early(long since) {
            this.since = since;
        }
    }

    /** A nearby device, under the token the node knows it by. */
    private static final class Device {
        final long handle;
        final BluetoothDevice device;
        volatile ProximityIds.Info info;
        volatile long lastSeen;
        volatile long reported;
        volatile long readFailedAt;

        Device(long handle, BluetoothDevice device) {
            this.handle = handle;
            this.device = device;
        }
    }
}
