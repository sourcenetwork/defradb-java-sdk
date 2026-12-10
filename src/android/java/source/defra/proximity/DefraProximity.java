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

import android.Manifest;
import android.app.Activity;
import android.app.Application;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.List;

import org.json.JSONArray;
import org.json.JSONException;

import source.defra.DefraException;
import source.defra.DefraLinkEvents;
import source.defra.DefraLinkHost;
import source.defra.DefraNode;

/**
 * Connects nearby phones running the same app over Bluetooth LE, so their
 * nodes sync with no network at all. Give its link host to the node:
 *
 * <pre>{@code
 * DefraProximity proximity = new DefraProximity(context);
 * DefraNodeInitOptions options = new DefraNodeInitOptions();
 * options.disableP2P = false;
 * options.linkHost = proximity.linkHost();
 * DefraNode node = new DefraNode(options);   // proximity starts with the node
 * proximity.setListener((state, detail) -> { ... });
 * ...
 * node.close();                              // and stops with it
 * }</pre>
 *
 * <p>A link carries the node's P2P connection like any other path:
 * replicators, signed pushes and access control work over it unchanged.
 * Phones find each other in the proximity network the options name; the
 * node's allowlist ({@code pincAllowedPeers}) decides who is admitted.</p>
 *
 * <p>Missing permissions, Bluetooth being off, and an unsupported phone are
 * states, never exceptions: proximity reports them through its
 * {@link Listener} and starts by itself once the cause is fixed, at the
 * latest when the app comes back to the screen. Proximity needs Android 10
 * (API 29) for L2CAP channels and reports {@link State#UNSUPPORTED} below
 * it.</p>
 */
public final class DefraProximity {

    /** Where proximity stands. */
    public enum State {
        /** The node has not started yet, or has closed. */
        STOPPED,
        /** This phone has no Bluetooth LE, or is older than Android 10. */
        UNSUPPORTED,
        /** A permission in {@link #missingPermissions} is not granted yet. */
        NEEDS_PERMISSION,
        /** Bluetooth is off; proximity starts when it comes on. */
        BLUETOOTH_OFF,
        /** Advertising, scanning and accepting links. */
        RUNNING,
        /** Bluetooth refused something; the detail says what. Proximity tries again. */
        FAILED,
    }

    /** Hears every state change, on the main thread. */
    public interface Listener {
        /**
         * Proximity's state changed.
         *
         * @param state the new state
         * @param detail what went wrong, for {@link State#FAILED}; otherwise null
         */
        void onStateChanged(State state, String detail);
    }

    /** What one open link looked like when asked, for a diagnostics screen. */
    public static final class LinkInfo {
        /** The radio's handle for the link. */
        public final long id;
        /** The nearby device's Bluetooth address, which Android may rotate. */
        public final String address;
        /** The node ID the device advertises, or null when it opened the link before this phone read it. */
        public final String peerID;
        /** Whether the nearby device opened the link. */
        public final boolean inbound;
        /** When the link opened, in milliseconds since the epoch. */
        public final long openedAtMs;
        /** Bytes received over the link. */
        public final long bytesIn;
        /** Bytes sent over the link. */
        public final long bytesOut;

        LinkInfo(long id, String address, String peerID, boolean inbound, long openedAtMs, long bytesIn, long bytesOut) {
            this.id = id;
            this.address = address;
            this.peerID = peerID;
            this.inbound = inbound;
            this.openedAtMs = openedAtMs;
            this.bytesIn = bytesIn;
            this.bytesOut = bytesOut;
        }
    }

    private final Context context;
    private final DefraProximityOptions options;
    private final BleRadio radio;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile State state = State.STOPPED;
    private volatile String detail;
    private volatile Listener listener;
    private BroadcastReceiver bluetoothState;
    private Application.ActivityLifecycleCallbacks resumed;

    /**
     * Proximity in the app's own network (its package name), running while
     * the app is open.
     *
     * @param context any context of the app
     */
    public DefraProximity(Context context) {
        this(context, new DefraProximityOptions());
    }

    /**
     * Proximity as {@code options} say.
     *
     * @param context any context of the app
     * @param options how proximity runs
     */
    public DefraProximity(Context context, DefraProximityOptions options) {
        this.context = context.getApplicationContext();
        this.options = options;
        String name = options.network == null || options.network.isEmpty()
                ? this.context.getPackageName()
                : options.network;
        this.radio = new BleRadio(this.context, name, new BleRadio.Sink() {
            @Override
            public void attached(DefraLinkEvents links) {
                DefraProximity.this.attached();
            }

            @Override
            public void state(State state, String detail) {
                report(state, detail);
            }

            @Override
            public void detached() {
                DefraProximity.this.detached();
            }
        });
    }

    /**
     * The link host to set as {@code DefraNodeInitOptions.linkHost}: the node
     * constructed with it starts proximity, and closing that node stops it.
     * The node needs P2P.
     *
     * @return the link host
     */
    public DefraLinkHost linkHost() {
        return radio;
    }

    /**
     * The runtime permissions proximity needs on this Android release. The
     * SDK's manifest declares them.
     */
    static String[] requiredPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return new String[] {
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_ADVERTISE,
                Manifest.permission.BLUETOOTH_CONNECT,
            };
        }
        // Before Android 12, scanning for Bluetooth LE needs location.
        return new String[] {Manifest.permission.ACCESS_FINE_LOCATION};
    }

    /**
     * Asks the user for the permissions proximity still needs, if any.
     * Proximity starts by itself once they are granted.
     *
     * @param activity the activity to ask from
     * @param requestCode passed back to its {@code onRequestPermissionsResult}
     */
    public static void requestPermissions(Activity activity, int requestCode) {
        String[] missing = missingPermissions(activity);
        if (missing.length > 0) {
            activity.requestPermissions(missing, requestCode);
        }
    }

    /**
     * The runtime permissions proximity needs and is not granted yet.
     *
     * @param context any context of the app
     * @return the permissions still to request, empty when none
     */
    public static String[] missingPermissions(Context context) {
        List<String> missing = new ArrayList<>();
        for (String permission : requiredPermissions()) {
            if (context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
                missing.add(permission);
            }
        }
        return missing.toArray(new String[0]);
    }

    /**
     * Proximity's state now.
     *
     * @return the state
     */
    public State state() {
        return state;
    }

    /**
     * What went wrong, for {@link State#FAILED}; otherwise null.
     *
     * @return the detail
     */
    public String detail() {
        return detail;
    }

    /**
     * Hears every state change on the main thread, starting with the state now.
     *
     * @param listener the listener, or null for none
     */
    public void setListener(Listener listener) {
        this.listener = listener;
        if (listener != null) {
            State now = state;
            String why = detail;
            main.post(() -> listener.onStateChanged(now, why));
        }
    }

    /**
     * The open links.
     *
     * @return a snapshot of each open link
     */
    public List<LinkInfo> links() {
        return radio.links();
    }

    /**
     * Why proximity cannot start on this phone now, or null when it can.
     * Package-private: the radio asks before each start.
     */
    static State blocked(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
                || !context.getPackageManager().hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)) {
            return State.UNSUPPORTED;
        }
        BluetoothManager manager = (BluetoothManager) context.getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
        if (adapter == null) {
            return State.UNSUPPORTED;
        }
        if (missingPermissions(context).length > 0) {
            return State.NEEDS_PERMISSION;
        }
        return adapter.isEnabled() ? null : State.BLUETOOTH_OFF;
    }

    /**
     * The node's peer ID, from the first of its P2P addresses
     * ({@code <peer id>@<udp address>}), or null when it has none.
     */
    static String peerID(DefraNode node) {
        try {
            JSONArray addresses = new JSONArray(node.getP2PInfo());
            String first = addresses.length() == 0 ? "" : addresses.getString(0);
            int at = first.indexOf('@');
            return at == 64 ? first.substring(0, at) : null;
        } catch (DefraException | JSONException e) {
            return null;
        }
    }

    private void attached() {
        bluetoothState = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                int now = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR);
                if (now == BluetoothAdapter.STATE_ON) {
                    radio.refresh();
                } else if (now == BluetoothAdapter.STATE_TURNING_OFF || now == BluetoothAdapter.STATE_OFF) {
                    radio.pause();
                    report(State.BLUETOOTH_OFF, null);
                }
            }
        };
        context.registerReceiver(bluetoothState, new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED));
        // An app comes back to the screen after the user granted a
        // permission or turned Bluetooth on in settings: start at once.
        if (context instanceof Application) {
            resumed = new Resumed();
            ((Application) context).registerActivityLifecycleCallbacks(resumed);
        }
        if (options.foregroundService) {
            try {
                ProximityService.start(context, options);
            } catch (RuntimeException e) {
                // Android 12 refuses a foreground service started from the
                // background; proximity then runs while the app is open.
                report(state, "the foreground service could not start: " + e);
            }
        }
    }

    private void detached() {
        if (bluetoothState != null) {
            context.unregisterReceiver(bluetoothState);
            bluetoothState = null;
        }
        if (resumed != null) {
            ((Application) context).unregisterActivityLifecycleCallbacks(resumed);
            resumed = null;
        }
        if (options.foregroundService) {
            ProximityService.stop(context);
        }
        report(State.STOPPED, null);
    }

    /** Starts the radio when any of the app's activities resumes, if it can. */
    private final class Resumed implements Application.ActivityLifecycleCallbacks {
        @Override
        public void onActivityResumed(Activity activity) {
            if (state != State.RUNNING) {
                radio.refresh();
            }
        }

        @Override
        public void onActivityCreated(Activity activity, Bundle saved) {
        }

        @Override
        public void onActivityStarted(Activity activity) {
        }

        @Override
        public void onActivityPaused(Activity activity) {
        }

        @Override
        public void onActivityStopped(Activity activity) {
        }

        @Override
        public void onActivitySaveInstanceState(Activity activity, Bundle state) {
        }

        @Override
        public void onActivityDestroyed(Activity activity) {
        }
    }

    private void report(State state, String detail) {
        if (state == this.state && (detail == null ? this.detail == null : detail.equals(this.detail))) {
            return;
        }
        this.state = state;
        this.detail = detail;
        Listener listener = this.listener;
        if (listener != null) {
            main.post(() -> listener.onStateChanged(state, detail));
        }
    }
}
