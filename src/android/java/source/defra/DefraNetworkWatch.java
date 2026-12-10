// Copyright 2026 Democratized Data Foundation
//
// Use of this software is governed by the Business Source License
// included in the file licenses/BSL.txt.
//
// As of the Change Date specified in that file, in accordance with
// the Business Source License, use of this software will be governed
// by the Apache License, Version 2.0, included in the file
// licenses/APL.txt.

package source.defra;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Tells a node when the phone's network changes (Wi-Fi to cellular, a new
 * address), so it probes its paths at once instead of waiting to notice:
 *
 * <pre>{@code
 * DefraNode node = new DefraNode(options);
 * DefraNetworkWatch watch = DefraNetworkWatch.start(context, node);
 * ...
 * watch.close();
 * node.close();
 * }</pre>
 *
 * <p>It needs {@code ACCESS_NETWORK_STATE}, which the SDK's manifest
 * declares; without it, it watches nothing.</p>
 */
public final class DefraNetworkWatch implements AutoCloseable {

    private final ConnectivityManager connectivity;
    private final ConnectivityManager.NetworkCallback callback;
    private final ExecutorService tell = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "defra-network-watch");
        thread.setDaemon(true);
        return thread;
    });

    private DefraNetworkWatch(ConnectivityManager connectivity, DefraNode node) {
        this.connectivity = connectivity;
        this.callback = connectivity == null ? null : new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
                changed(node);
            }

            @Override
            public void onLost(Network network) {
                changed(node);
            }

            @Override
            public void onLinkPropertiesChanged(Network network, LinkProperties properties) {
                changed(node);
            }
        };
    }

    /**
     * Starts telling {@code node} of every network change, until
     * {@link #close}.
     *
     * @param context any context of the app
     * @param node the node to tell
     * @return the watch, to close before the node
     */
    public static DefraNetworkWatch start(Context context, DefraNode node) {
        Context app = context.getApplicationContext();
        ConnectivityManager connectivity = app.checkSelfPermission(Manifest.permission.ACCESS_NETWORK_STATE)
                == PackageManager.PERMISSION_GRANTED
                ? app.getSystemService(ConnectivityManager.class)
                : null;
        DefraNetworkWatch watch = new DefraNetworkWatch(connectivity, node);
        if (watch.callback != null) {
            connectivity.registerDefaultNetworkCallback(watch.callback);
        }
        return watch;
    }

    /** Stops watching. */
    @Override
    public void close() {
        if (callback != null) {
            try {
                connectivity.unregisterNetworkCallback(callback);
            } catch (RuntimeException e) {
                // Already unregistered.
            }
        }
        tell.shutdownNow();
    }

    // On Android's connectivity thread; the node is told on the watch's own.
    private void changed(DefraNode node) {
        try {
            tell.execute(() -> {
                try {
                    node.notifyNetworkChange(null);
                } catch (DefraException | RuntimeException e) {
                    // The node is closing, or has no P2P.
                }
            });
        } catch (RuntimeException e) {
            // Closed.
        }
    }
}
