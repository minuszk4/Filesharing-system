package bittorrent;

import util.HashUtil;

import java.io.IOException;
import java.io.Serializable;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * BitTorrent TorrentFile implementation following BEP-52 specification.
 * The infoHash is computed from the bencoded info dictionary.
 */
public class TorrentFile implements Serializable {
    private static final long serialVersionUID = 1L;

    private String name;
    private long length;
    private int pieceLength;
    private byte[] piecesHash; // Concatenated SHA-1 hashes (20 bytes each)
    private byte[] infoHash;  // SHA-1 of bencoded info dict
    private int pieceCount;

    public TorrentFile() {}

    public TorrentFile(String name, long length, int pieceLength) {
        this.name = name;
        this.length = length;
        this.pieceLength = pieceLength;
        this.pieceCount = (int) Math.ceil((double) length / pieceLength);
        this.piecesHash = new byte[pieceCount * 20];
    }

    public void addPieceHash(int index, byte[] sha1Hash) {
        if (sha1Hash.length != 20) {
            throw new IllegalArgumentException("Piece hash must be 20 bytes (SHA-1)");
        }
        System.arraycopy(sha1Hash, 0, piecesHash, index * 20, 20);
    }

    public void generateInfoHash() {
        byte[] bencodedInfo = toBencodeInfo();
        this.infoHash = HashUtil.sha1Bytes(bencodedInfo);
    }

    public byte[] getInfoHash() {
        return infoHash;
    }

    public String getInfoHashHex() {
        return infoHash == null ? null : bytesToHex(infoHash);
    }

    public void setInfoHash(byte[] infoHash) {
        this.infoHash = infoHash;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public long getLength() {
        return length;
    }

    public void setLength(long length) {
        this.length = length;
        this.pieceCount = (int) Math.ceil((double) length / pieceLength);
    }

    public int getPieceLength() {
        return pieceLength;
    }

    public void setPieceLength(int pieceLength) {
        this.pieceLength = pieceLength;
        if (length > 0) {
            this.pieceCount = (int) Math.ceil((double) length / pieceLength);
        }
    }

    public byte[] getPiecesHash() {
        return piecesHash;
    }

    public void setPiecesHash(byte[] piecesHash) {
        this.piecesHash = piecesHash;
        if (piecesHash != null) {
            this.pieceCount = piecesHash.length / 20;
        }
    }

    public int getPieceCount() {
        return pieceCount;
    }

    public byte[] getPieceHash(int index) {
        if (piecesHash == null || index < 0 || index >= pieceCount) {
            return null;
        }
        byte[] hash = new byte[20];
        System.arraycopy(piecesHash, index * 20, hash, 0, 20);
        return hash;
    }

    public String getPieceHashHex(int index) {
        byte[] hash = getPieceHash(index);
        return hash == null ? null : bytesToHex(hash);
    }

    public List<byte[]> getAllPieceHashes() {
        List<byte[]> hashes = new ArrayList<>();
        for (int i = 0; i < pieceCount; i++) {
            hashes.add(getPieceHash(i));
        }
        return hashes;
    }

    /**
     * Creates the bencoded info dictionary per BEP-52.
     * This is used to compute the infoHash.
     */
    public byte[] toBencodeInfo() {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("name", name);
        info.put("length", length);
        info.put("piece length", pieceLength);

        // pieces: concatenation of 20-byte SHA1 hashes, stored as bytes
        info.put("pieces", piecesHash);

        return Bencode.encode(info);
    }

    /**
     * Creates a full bencoded torrent file for .torrent file creation.
     */
    public byte[] toBencode() {
        Map<String, Object> torrent = new LinkedHashMap<>();
        torrent.put("info", toBencodeInfo());
        return Bencode.encode(torrent);
    }

    /**
     * Creates TorrentFile from bencoded info dictionary.
     */
    @SuppressWarnings("unchecked")
    public static TorrentFile fromBencodeInfo(byte[] bencodedInfo) throws IOException {
        Map<String, Object> info = Bencode.decodeDict(bencodedInfo);

        TorrentFile torrent = new TorrentFile();

        // name
        Object nameObj = info.get("name");
        if (nameObj instanceof byte[] nameBytes) {
            torrent.setName(Bencode.decodeString(nameBytes));
        }

        // length
        Object lengthObj = info.get("length");
        if (lengthObj instanceof Number lengthNum) {
            torrent.setLength(lengthNum.longValue());
        }

        // piece length
        Object pieceLengthObj = info.get("piece length");
        if (pieceLengthObj instanceof Number plNum) {
            torrent.setPieceLength(plNum.intValue());
        }

        // pieces - concatenated SHA1 hashes as bytes
        Object piecesObj = info.get("pieces");
        if (piecesObj instanceof byte[] piecesBytes) {
            torrent.setPiecesHash(piecesBytes);
        }

        // Compute infoHash
        torrent.generateInfoHash();

        return torrent;
    }

    private static String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    public String getFileName() {
        return name;
    }

    public long getFileSize() {
        return length;
    }

    public List<String> getPieces() {
        List<String> hexPieces = new ArrayList<>();
        for (int i = 0; i < pieceCount; i++) {
            hexPieces.add(getPieceHashHex(i));
        }
        return hexPieces;
    }

    @Override
    public String toString() {
        return "TorrentFile{" +
                "name='" + name + '\'' +
                ", length=" + length +
                ", pieceLength=" + pieceLength +
                ", pieceCount=" + pieceCount +
                ", infoHash='" + getInfoHashHex() + '\'' +
                '}';
    }
}
