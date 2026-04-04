package bittorrent.protocol;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * BitTorrent Wire Protocol Handshake (BEP-52).
 * Handshake format:
 * - protocol: 19 bytes ("BitTorrent protocol")
 * - reserved: 8 bytes (extension support flags)
 * - info_hash: 20 bytes
 * - peer_id: 20 bytes
 * Total: 68 bytes
 */
public class Handshake {

    public static final byte[] PROTOCOL = "BitTorrent protocol".getBytes();
    public static final int PROTOCOL_LENGTH = 19;
    public static final int HANDSHAKE_LENGTH = 68;
    public static final int RESERVED_LENGTH = 8;
    public static final int INFO_HASH_LENGTH = 20;
    public static final int PEER_ID_LENGTH = 20;

    // Extension protocol support (BEP-10)
    public static final byte[] RESERVED_DEFAULT = new byte[RESERVED_LENGTH];
    static {
        RESERVED_DEFAULT[5] = 0x10; // Enable extension protocol (BEP-10)
    }

    private final byte[] reserved;
    private final byte[] infoHash;
    private final byte[] peerId;

    public Handshake(byte[] infoHash, byte[] peerId) {
        this(RESERVED_DEFAULT, infoHash, peerId);
    }

    public Handshake(byte[] reserved, byte[] infoHash, byte[] peerId) {
        if (reserved.length != RESERVED_LENGTH) {
            throw new IllegalArgumentException("Reserved must be " + RESERVED_LENGTH + " bytes");
        }
        if (infoHash.length != INFO_HASH_LENGTH) {
            throw new IllegalArgumentException("Info hash must be " + INFO_HASH_LENGTH + " bytes");
        }
        if (peerId.length != PEER_ID_LENGTH) {
            throw new IllegalArgumentException("Peer ID must be " + PEER_ID_LENGTH + " bytes");
        }
        this.reserved = Arrays.copyOf(reserved, RESERVED_LENGTH);
        this.infoHash = Arrays.copyOf(infoHash, INFO_HASH_LENGTH);
        this.peerId = Arrays.copyOf(peerId, PEER_ID_LENGTH);
    }

    public byte[] toBytes() {
        ByteBuffer buf = ByteBuffer.allocate(HANDSHAKE_LENGTH);
        buf.put((byte) PROTOCOL_LENGTH);
        buf.put(PROTOCOL);
        buf.put(reserved);
        buf.put(infoHash);
        buf.put(peerId);
        return buf.array();
    }

    public static Handshake parse(byte[] data) {
        if (data.length < HANDSHAKE_LENGTH) {
            throw new IllegalArgumentException("Handshake data too short: " + data.length);
        }

        ByteBuffer buf = ByteBuffer.wrap(data);

        // Read protocol length (should be 19)
        byte protoLen = buf.get();
        if (protoLen != PROTOCOL_LENGTH) {
            throw new IllegalArgumentException("Invalid protocol length: " + protoLen);
        }

        // Read and verify protocol string
        byte[] proto = new byte[PROTOCOL_LENGTH];
        buf.get(proto);
        if (!Arrays.equals(proto, PROTOCOL)) {
            throw new IllegalArgumentException("Invalid protocol string");
        }

        // Read reserved, info hash, peer id
        byte[] reserved = new byte[RESERVED_LENGTH];
        byte[] infoHash = new byte[INFO_HASH_LENGTH];
        byte[] peerId = new byte[PEER_ID_LENGTH];

        buf.get(reserved);
        buf.get(infoHash);
        buf.get(peerId);

        return new Handshake(reserved, infoHash, peerId);
    }

    public boolean supportsExtensionProtocol() {
        return (reserved[5] & 0x10) != 0;
    }

    public byte[] getReserved() {
        return Arrays.copyOf(reserved, RESERVED_LENGTH);
    }

    public byte[] getInfoHash() {
        return Arrays.copyOf(infoHash, INFO_HASH_LENGTH);
    }

    public byte[] getPeerId() {
        return Arrays.copyOf(peerId, PEER_ID_LENGTH);
    }

    public String getPeerIdAsString() {
        return new String(peerId);
    }

    @Override
    public String toString() {
        return "Handshake{infoHash=" + bytesToHex(infoHash) + ", peerId=" + new String(peerId) + "}";
    }

    private static String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }
}
