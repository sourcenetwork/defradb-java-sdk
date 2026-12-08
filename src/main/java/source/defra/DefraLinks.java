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

/**
 * Where a {@link DefraLinkHost} reports what its radio does. Every method
 * copies what it is given and returns at once, from any thread, except from
 * inside a call DefraDB makes into the host. Once the node closes, each
 * method does nothing and answers as for an unknown node.
 */
public final class DefraLinks {

    /** {@link #received}'s answer: the node took the bytes. */
    public static final int RECEIVED_TAKEN = 0;
    /**
     * {@link #received}'s answer: the node has no room. Keep the bytes and stop
     * reading the link until {@link DefraLinkHost#resume} names it, then offer
     * them again.
     */
    public static final int RECEIVED_FULL = 1;
    /** {@link #received}'s answer: the node has no such link. */
    public static final int RECEIVED_UNKNOWN = 2;

    private static native int LinkDiscoveredNative(long nodePtr, long device, String peerID);
    private static native int LinkLostNative(long nodePtr, long device);
    private static native long LinkOpenedNative(long nodePtr, long request, long device, boolean inbound);
    private static native int LinkOpenFailedNative(long nodePtr, long request);
    private static native int LinkReceivedNative(long nodePtr, long link, byte[] bytes, int offset, int length);
    private static native void LinkClosedNative(long nodePtr, long link);

    private final DefraNode node;
    private volatile long nodePtr;

    DefraLinks(DefraNode node, long nodePtr) {
        this.node = node;
        this.nodePtr = nodePtr;
    }

    /** Stops reporting, before the node's handle is freed. */
    void invalidate() {
        this.nodePtr = 0;
    }

    /**
     * The node these links belong to, for calls outside DefraDB's callbacks,
     * such as {@link DefraNode#notifyNetworkChange}.
     *
     * @return the node
     */
    public DefraNode node() {
        return node;
    }

    /**
     * A device is in range, running the node {@code peerID}.
     *
     * @param device the host's own token for the device, the same for as long
     *     as it stays the same device
     * @param peerID the node ID the device advertises, 64 hex characters
     * @return true when the node took the report; false when it did not (no
     *     links, a malformed peer ID, or no room now: report it again on the
     *     next sighting)
     */
    public boolean discovered(long device, String peerID) {
        long ptr = nodePtr;
        return ptr != 0 && peerID != null && LinkDiscoveredNative(ptr, device, peerID) != 0;
    }

    /**
     * {@code device} is out of range.
     *
     * @param device the device's token
     * @return true when the node took the report
     */
    public boolean lost(long device) {
        long ptr = nodePtr;
        return ptr != 0 && LinkLostNative(ptr, device) != 0;
    }

    /**
     * A channel to {@code device} is up: the one {@link DefraLinkHost#open}
     * asked for with {@code request}, or, when {@code inbound}, one the device
     * opened ({@code request} is then ignored).
     *
     * <p>The node sends on the link at once: {@link DefraLinkHost#send} can
     * name it before this call returns. Keep what it sends until the channel
     * is ready for it, as the first bytes are the link's identity hello,
     * which the node sends only once.</p>
     *
     * @param request the open request this answers
     * @param device the device's token
     * @param inbound whether the device opened the channel
     * @return the link's ID, which names it from now on, or 0 when the node
     *     takes no more links: close the channel and report nothing more of it
     */
    public long opened(long request, long device, boolean inbound) {
        long ptr = nodePtr;
        return ptr == 0 ? 0 : LinkOpenedNative(ptr, request, device, inbound);
    }

    /**
     * The channel {@link DefraLinkHost#open} asked for could not be opened.
     *
     * @param request the open request
     * @return true when the node took the report
     */
    public boolean openFailed(long request) {
        long ptr = nodePtr;
        return ptr != 0 && LinkOpenFailedNative(ptr, request) != 0;
    }

    /**
     * {@code link} received bytes. The node copies them before it returns.
     *
     * @param link the link
     * @param bytes the buffer
     * @param offset where the bytes start
     * @param length how many bytes
     * @return {@link #RECEIVED_TAKEN}, {@link #RECEIVED_FULL} or {@link #RECEIVED_UNKNOWN}
     */
    public int received(long link, byte[] bytes, int offset, int length) {
        if (offset < 0 || length < 0 || offset > bytes.length - length) {
            throw new IndexOutOfBoundsException("offset " + offset + ", length " + length + ", buffer " + bytes.length);
        }
        long ptr = nodePtr;
        return ptr == 0 ? RECEIVED_UNKNOWN : LinkReceivedNative(ptr, link, bytes, offset, length);
    }

    /**
     * {@code link} closed, whoever closed it. Report every link
     * {@link #opened} named exactly once.
     *
     * @param link the link
     */
    public void closed(long link) {
        long ptr = nodePtr;
        if (ptr != 0) {
            LinkClosedNative(ptr, link);
        }
    }
}
