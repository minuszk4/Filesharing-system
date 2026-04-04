package bittorrent.protocol;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.BitSet;

/**
 * BitTorrent Wire Protocol Messages (BEP-52).
 * All messages have the format: <length prefix><message ID><payload>
 * Length prefix is 4 bytes (big-endian), message ID is 1 byte.
 */
public class BTMessage {

    // Message types
    public static final byte CHOKE = 0;
    public static final byte UNCHOKE = 1;
    public static final byte INTERESTED = 2;
    public static final byte NOT_INTERESTED = 3;
    public static final byte HAVE = 4;
    public static final byte BITFIELD = 5;
    public static final byte REQUEST = 6;
    public static final byte PIECE = 7;
    public static final byte CANCEL = 8;
    public static final byte PORT = 9;

    // Extension protocol (BEP-10)
    public static final byte EXT_HANDSHAKE = 20;
    public static final byte EXT_MESSAGE = 21;

    private final byte type;
    private final byte[] payload;

    private BTMessage(byte type, byte[] payload) {
        this.type = type;
        this.payload = payload != null ? payload : new byte[0];
    }

    public byte getType() {
        return type;
    }

    public byte[] getPayload() {
        return payload;
    }

    public int getLength() {
        return 1 + payload.length; // message ID + payload
    }

    public int getTotalLength() {
        return 4 + getLength(); // length prefix + message
    }

    public byte[] toBytes() {
        ByteBuffer buf = ByteBuffer.allocate(getTotalLength());
        buf.putInt(getLength()); // length prefix
        buf.put(type);
        if (payload.length > 0) {
            buf.put(payload);
        }
        return buf.array();
    }

    public static BTMessage parse(byte[] data) {
        ByteBuffer buf = ByteBuffer.wrap(data);
        int length = buf.getInt(); // length prefix (includes message ID + payload)
        byte type = buf.get();
        byte[] payload = new byte[length - 1];
        if (payload.length > 0) {
            buf.get(payload);
        }
        return new BTMessage(type, payload);
    }

    public static BTMessage parse(ByteBuffer buf) {
        int length = buf.getInt(); // length prefix
        byte type = buf.get();
        byte[] payload = new byte[length - 1];
        if (payload.length > 0) {
            buf.get(payload);
        }
        return new BTMessage(type, payload);
    }

    // ==================== Factory Methods ====================

    public static BTMessage choke() {
        return new BTMessage(CHOKE, null);
    }

    public static BTMessage unchoke() {
        return new BTMessage(UNCHOKE, null);
    }

    public static BTMessage interested() {
        return new BTMessage(INTERESTED, null);
    }

    public static BTMessage notInterested() {
        return new BTMessage(NOT_INTERESTED, null);
    }

    public static BTMessage have(int pieceIndex) {
        ByteBuffer buf = ByteBuffer.allocate(4);
        buf.putInt(pieceIndex);
        return new BTMessage(HAVE, buf.array());
    }

    public static BTMessage bitfield(BitSet bits, int bitCount) {
        byte[] data = new byte[(bitCount + 7) / 8];
        for (int i = 0; i < bitCount; i++) {
            if (bits.get(i)) {
                data[i / 8] |= (1 << (7 - (i % 8)));
            }
        }
        return new BTMessage(BITFIELD, data);
    }

    public static BTMessage request(int pieceIndex, int offset, int length) {
        ByteBuffer buf = ByteBuffer.allocate(12);
        buf.putInt(pieceIndex);
        buf.putInt(offset);
        buf.putInt(length);
        return new BTMessage(REQUEST, buf.array());
    }

    public static BTMessage piece(int pieceIndex, int offset, byte[] data) {
        ByteBuffer buf = ByteBuffer.allocate(8 + data.length);
        buf.putInt(pieceIndex);
        buf.putInt(offset);
        buf.put(data);
        return new BTMessage(PIECE, buf.array());
    }

    public static BTMessage cancel(int pieceIndex, int offset, int length) {
        ByteBuffer buf = ByteBuffer.allocate(12);
        buf.putInt(pieceIndex);
        buf.putInt(offset);
        buf.putInt(length);
        return new BTMessage(CANCEL, buf.array());
    }

    public static BTMessage port(int listenPort) {
        ByteBuffer buf = ByteBuffer.allocate(2);
        buf.putShort((short) listenPort);
        return new BTMessage(PORT, buf.array());
    }

    public static BTMessage extHandshake(byte[] handshakeData) {
        return new BTMessage(EXT_HANDSHAKE, handshakeData);
    }

    public static BTMessage extMessage(byte extId, byte[] data) {
        ByteBuffer buf = ByteBuffer.allocate(1 + data.length);
        buf.put(extId);
        buf.put(data);
        return new BTMessage(EXT_MESSAGE, buf.array());
    }

    // ==================== Payload Parsing ====================

    public int getPieceIndex() {
        if (payload.length >= 4) {
            return ByteBuffer.wrap(payload).getInt();
        }
        return -1;
    }

    public int getPieceOffset() {
        if (payload.length >= 8) {
            return ByteBuffer.wrap(payload).getInt(4);
        }
        return -1;
    }

    public byte[] getPieceData() {
        if (payload.length > 8) {
            byte[] data = new byte[payload.length - 8];
            System.arraycopy(payload, 8, data, 0, data.length);
            return data;
        }
        return null;
    }

    public BitSet getBitfield() {
        BitSet bits = new BitSet(payload.length * 8);
        for (int i = 0; i < payload.length * 8; i++) {
            if ((payload[i / 8] & (1 << (7 - (i % 8)))) != 0) {
                bits.set(i);
            }
        }
        return bits;
    }

    public int getRequestLength() {
        if (payload.length >= 12) {
            return ByteBuffer.wrap(payload).getInt(8);
        }
        return -1;
    }

    public int getPort() {
        if (payload.length >= 2) {
            return ByteBuffer.wrap(payload).getShort() & 0xFFFF;
        }
        return -1;
    }

    public static String getTypeName(byte type) {
        return switch (type) {
            case CHOKE -> "CHOKE";
            case UNCHOKE -> "UNCHOKE";
            case INTERESTED -> "INTERESTED";
            case NOT_INTERESTED -> "NOT_INTERESTED";
            case HAVE -> "HAVE";
            case BITFIELD -> "BITFIELD";
            case REQUEST -> "REQUEST";
            case PIECE -> "PIECE";
            case CANCEL -> "CANCEL";
            case PORT -> "PORT";
            case EXT_HANDSHAKE -> "EXT_HANDSHAKE";
            case EXT_MESSAGE -> "EXT_MESSAGE";
            default -> "UNKNOWN(" + type + ")";
        };
    }

    @Override
    public String toString() {
        return "BTMessage{" + getTypeName(type) + ", length=" + getLength() + "}";
    }
}
