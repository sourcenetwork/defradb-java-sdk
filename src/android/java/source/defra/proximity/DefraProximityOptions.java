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
    boolean foregroundService;
    String notificationTitle;
    String notificationText;
    int notificationIcon;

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
     * Keeps proximity running while the app is in the background, for as
     * long as the node is open, under a foreground service showing this
     * notification. Without it, Android stops Bluetooth work soon after the
     * app leaves the screen.
     *
     * @param title the notification's title
     * @param text its text, or empty for none
     * @param icon its small icon, a drawable resource ID
     * @return these options
     */
    public DefraProximityOptions foregroundService(String title, String text, int icon) {
        this.foregroundService = true;
        this.notificationTitle = title;
        this.notificationText = text;
        this.notificationIcon = icon;
        return this;
    }
}
