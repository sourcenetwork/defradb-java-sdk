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
 * method does nothing and answers as for an unknown link.
 */
public final class DefraLinkEvents {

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

    private static native void LinkDiscoveredNative(long nodePtr, long device, String peerID);
    private static native void LinkLostNative(long nodePtr, long device);
    private static native boolean LinkOpenedNative(long nodePtr, long request, long link);
    private static native boolean LinkAcceptedNative(long nodePtr, long device, long link);
    private static native void LinkOpenFailedNative(long nodePtr, long request);
    private static native int LinkReceivedNative(long nodePtr, long link, byte[] bytes, int offset, int length);
    private static native void LinkClosedNative(long nodePtr, long link);

    private final DefraNode node;
    private volatile long nodePtr;

    DefraLinkEvents(DefraNode node, long nodePtr) {
        this.node = node;
        this.nodePtr = nodePtr;
    }

    /** Stops reporting, before the node's handle is freed. */
    void invalidate() {
        this.nodePtr = 0;
    }

    /**
     * The node these events go to, for calls outside DefraDB's callbacks,
     * such as {@link DefraNode#notifyNetworkChange}.
     *
     * @return the node
     */
    public DefraNode node() {
        return node;
    }

    /**
     * A device is in range, running the node {@code peerID}. Report every
     * sighting: the node keeps each device's latest report, and ignores one
     * whose {@code peerID} is not a peer ID. Report each device ({@code
     * discovered} and {@link #lost}) one call at a time, in the order the
     * radio learned them: different devices may be reported from different
     * threads at once, one device's reports may not overlap.
     *
     * @param device the host's own token for the device, the same for as long
     *     as it stays the same device
     * @param peerID the node ID the device advertises, 64 hex characters
     */
    public void discovered(long device, String peerID) {
        long ptr = nodePtr;
        if (ptr != 0 && peerID != null) {
            LinkDiscoveredNative(ptr, device, peerID);
        }
    }

    /**
     * {@code device} is out of range. The node never misses a loss, even one
     * a newer sighting follows before it looks. Report it for every device
     * reported discovered once it goes out of range: the node keeps each
     * device it was told of until then. Never at once with another report
     * of the same device, as for {@link #discovered}.
     *
     * @param device the device's token
     */
    public void lost(long device) {
        long ptr = nodePtr;
        if (ptr != 0) {
            LinkLostNative(ptr, device);
        }
    }

    /**
     * The channel {@link DefraLinkHost#open} asked for with {@code request}
     * is up, and the host names it {@code link}. Call this once the channel
     * can take bytes: {@link DefraLinkHost#send} may name {@code link} before
     * it returns.
     *
     * @param request the open request this answers
     * @param link the host's handle for the link, never used before
     * @return whether the node took the link; when not (it has no room, or
     *     {@code link} names a link already open), close the channel and
     *     report nothing more of it
     */
    public boolean opened(long request, long link) {
        long ptr = nodePtr;
        return ptr != 0 && LinkOpenedNative(ptr, request, link);
    }

    /**
     * {@code device} opened a channel to this node, and the host names it
     * {@code link}. As for {@link #opened}: call this once the channel can
     * take bytes, and close the channel when it answers false.
     *
     * @param device the device's token
     * @param link the host's handle for the link, never used before
     * @return whether the node took the link
     */
    public boolean accepted(long device, long link) {
        long ptr = nodePtr;
        return ptr != 0 && LinkAcceptedNative(ptr, device, link);
    }

    /**
     * The channel {@link DefraLinkHost#open} asked for could not be opened.
     *
     * @param request the open request
     */
    public void openFailed(long request) {
        long ptr = nodePtr;
        if (ptr != 0) {
            LinkOpenFailedNative(ptr, request);
        }
    }

    /**
     * {@code link} received {@code bytes}. The node copies them before it
     * returns. Report bytes only once the call that opened {@code link}
     * ({@link #opened} or {@link #accepted}) returned true: hold what
     * arrives before then and report it after, in order, since the far end
     * may send the moment its own node takes the link.
     *
     * @param link the link's handle
     * @param bytes the bytes
     * @return {@link #RECEIVED_TAKEN}, {@link #RECEIVED_FULL} or {@link #RECEIVED_UNKNOWN}
     */
    public int received(long link, byte[] bytes) {
        return received(link, bytes, 0, bytes.length);
    }

    /**
     * {@code link} received bytes. The node copies them before it returns.
     *
     * @param link the link's handle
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
     * {@code link} closed, whoever closed it. Report every link the node took
     * exactly once, and only once the call that reported it open returned
     * true: hold a close that comes while that call is still running until
     * it returns, then report it (or, when it returned false, report
     * nothing).
     *
     * @param link the link's handle
     */
    public void closed(long link) {
        long ptr = nodePtr;
        if (ptr != 0) {
            LinkClosedNative(ptr, link);
        }
    }
}
