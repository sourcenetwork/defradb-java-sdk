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

/** How {@link DefraProximity} runs. Every setter returns the options, for chaining. */
public final class DefraProximityOptions {

    String network;
    DefraProximity.Background background = DefraProximity.Background.NONE;
    int maxLinks;
    boolean watchNetwork = true;
    String notificationTitle = "Syncing with nearby devices";
    String notificationText = "";
    int notificationIcon = android.R.drawable.stat_sys_data_bluetooth;

    /**
     * Which phones may see each other: only phones using the same network
     * name find each other. The default is the application's package name,
     * so different apps never connect to each other by accident. The node's
     * allowlist ({@code pincAllowedPeers}) still decides who is admitted.
     *
     * @param network the proximity network's name
     * @return these options
     */
    public DefraProximityOptions network(String network) {
        this.network = network;
        return this;
    }

    /**
     * Whether proximity keeps running while the app is in the background:
     * {@link DefraProximity.Background#FOREGROUND_SERVICE} runs a foreground
     * service with a notification for as long as the node is open. With
     * {@link DefraProximity.Background#NONE}, the default, Android stops
     * Bluetooth work soon after the app leaves the screen.
     *
     * @param background how to run in the background
     * @return these options
     */
    public DefraProximityOptions background(DefraProximity.Background background) {
        this.background = background;
        return this;
    }

    /**
     * The most nearby peers linked at once, 1 to 16; 0 for the node's
     * default (4).
     *
     * @param maxLinks the most links at once
     * @return these options
     */
    public DefraProximityOptions maxLinks(int maxLinks) {
        this.maxLinks = maxLinks;
        return this;
    }

    /**
     * Whether proximity tells the node when the phone's network changes
     * (Wi-Fi to cellular, a new address), so the node probes its paths at once
     * instead of waiting to notice. On by default.
     *
     * @param watchNetwork whether to watch the network
     * @return these options
     */
    public DefraProximityOptions watchNetwork(boolean watchNetwork) {
        this.watchNetwork = watchNetwork;
        return this;
    }

    /**
     * The foreground service's notification.
     *
     * @param title its title
     * @param text its text, or empty for none
     * @param icon its small icon, a drawable resource ID
     * @return these options
     */
    public DefraProximityOptions notification(String title, String text, int icon) {
        this.notificationTitle = title;
        this.notificationText = text;
        this.notificationIcon = icon;
        return this;
    }
}
