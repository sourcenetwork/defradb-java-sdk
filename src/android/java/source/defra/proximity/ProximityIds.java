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

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.UUID;

/**
 * What a phone puts on the air, shared with every other DefraDB phone:
 *
 * <ul>
 * <li>the service UUID, derived from the proximity network's name, so apps
 * using different networks never see each other;</li>
 * <li>a token in the scan response, derived from the node ID and a
 * 15-minute epoch, so a phone is not tracked by its permanent node ID and
 * a scanner can recognize a node it has read before without asking
 * again;</li>
 * <li>one readable GATT characteristic: the protocol version, the L2CAP PSM
 * the node accepts channels on, and the full 32-byte node ID.</li>
 * </ul>
 */
final class ProximityIds {

    /** The radio protocol's version, the first byte of the info characteristic. */
    static final int VERSION = 1;
    /** The info characteristic's length: version, PSM, node ID. */
    static final int INFO_LENGTH = 1 + 2 + 32;
    /** The token's length in the scan response. */
    static final int TOKEN_LENGTH = 8;
    /** How long a token stays the same. */
    static final long TOKEN_EPOCH_MS = 15 * 60 * 1000L;

    /** The info characteristic, the same in every network. */
    static final UUID INFO_CHARACTERISTIC = uuid("defradb-proximity-info");

    private ProximityIds() {
    }

    /** The service UUID of the proximity network {@code network}. */
    static UUID service(String network) {
        return uuid("defradb-proximity:" + network);
    }

    /** The token {@code peerID} advertises during the epoch holding {@code nowMs}. */
    static byte[] token(String peerID, long nowMs) {
        byte[] hash = sha256("defradb-proximity-token:" + peerID + ":" + (nowMs / TOKEN_EPOCH_MS));
        byte[] token = new byte[TOKEN_LENGTH];
        System.arraycopy(hash, 0, token, 0, TOKEN_LENGTH);
        return token;
    }

    /** The info characteristic's value for a node accepting channels on {@code psm}. */
    static byte[] info(int psm, String peerID) {
        byte[] id = hex(peerID);
        ByteBuffer info = ByteBuffer.allocate(INFO_LENGTH);
        info.put((byte) VERSION);
        info.putShort((short) psm);
        info.put(id);
        return info.array();
    }

    /** A peer's info as read: its PSM and node ID, or null for a version or length this phone does not speak. */
    static Info parse(byte[] value) {
        if (value == null || value.length < INFO_LENGTH || (value[0] & 0xff) != VERSION) {
            return null;
        }
        int psm = ((value[1] & 0xff) << 8) | (value[2] & 0xff);
        StringBuilder id = new StringBuilder(64);
        for (int i = 3; i < INFO_LENGTH; i++) {
            id.append(Character.forDigit((value[i] >> 4) & 0xf, 16)).append(Character.forDigit(value[i] & 0xf, 16));
        }
        return new Info(psm, id.toString());
    }

    /** A peer's PSM and node ID. */
    static final class Info {
        final int psm;
        final String peerID;

        Info(int psm, String peerID) {
            this.psm = psm;
            this.peerID = peerID;
        }
    }

    // A name-based UUID (RFC 9562 version 8) from SHA-256.
    private static UUID uuid(String name) {
        byte[] hash = sha256(name);
        hash[6] = (byte) ((hash[6] & 0x0f) | 0x80);
        hash[8] = (byte) ((hash[8] & 0x3f) | 0x80);
        ByteBuffer bytes = ByteBuffer.wrap(hash, 0, 16);
        return new UUID(bytes.getLong(), bytes.getLong());
    }

    private static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is part of every Android release", e);
        }
    }

    private static byte[] hex(String peerID) {
        if (peerID == null || peerID.length() != 64) {
            throw new IllegalArgumentException("a node ID is 64 hex characters, got " + peerID);
        }
        byte[] bytes = new byte[32];
        for (int i = 0; i < 32; i++) {
            int high = Character.digit(peerID.charAt(2 * i), 16);
            int low = Character.digit(peerID.charAt(2 * i + 1), 16);
            if (high < 0 || low < 0) {
                throw new IllegalArgumentException("a node ID is 64 hex characters, got " + peerID);
            }
            bytes[i] = (byte) ((high << 4) | low);
        }
        return bytes;
    }
}
