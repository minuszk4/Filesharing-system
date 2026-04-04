package bittorrent;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import file.FileManager;

public class PieceManager {

    private final FileManager fileManager;
    private final Map<String, List<byte[]>> pieces; // infoHash -> piece data list
    private final Map<Integer, byte[]> blockBuffer; // pieceIndex -> data (for assembling)
    private final String storageDir;

    public PieceManager(FileManager fileManager) {
        this.fileManager = fileManager;
        this.pieces = new ConcurrentHashMap<>();
        this.blockBuffer = new ConcurrentHashMap<>();
        
        // Use DATA_PATH from environment (set by docker-compose), fallback to ./data/pieces
        String dataPath = System.getenv("DATA_PATH");
        this.storageDir = (dataPath != null ? dataPath + "/pieces" : "./data/pieces");
        System.out.println("[PieceManager] Storage directory: " + storageDir);
    }

    public List<byte[]> loadFile(File file) throws IOException {
        System.out.println("[loadFile] Start loading file: " + file.getAbsolutePath());
        List<byte[]> chunkHashes = fileManager.splitFile(file);
        return chunkHashes;
    }

    public byte[] loadPieceData(String pieceKey) throws IOException {
        String safeKey = pieceKey.replace(":", "_");
        File file = new File(storageDir, safeKey);

        if (!file.exists()) {
            return null;
        }

        return Files.readAllBytes(file.toPath());
    }

    public byte[] loadPieceData(int pieceIndex) {
        File dir = new File(storageDir);
        File file = new File(dir, "piece_" + pieceIndex);

        if (!file.exists()) {
            return null;
        }

        try {
            return Files.readAllBytes(file.toPath());
        } catch (IOException e) {
            return null;
        }
    }

    public byte[] getPiece(String infoHash, int index) {
        List<byte[]> list = pieces.get(infoHash);
        if (list == null || index >= list.size()) return null;
        return list.get(index);
    }

    public void savePiece(String infoHash, int index, byte[] data) {
        pieces.computeIfAbsent(infoHash, k -> new ArrayList<>());
        List<byte[]> list = pieces.get(infoHash);
        while (list.size() <= index) list.add(null);
        list.set(index, data);
        System.out.println("Saved piece " + index + " for torrent " + infoHash);
    }

    public void savePieceData(String pieceKey, byte[] data) throws IOException {
        File dir = new File(storageDir);
        if (!dir.exists()) {
            dir.mkdirs();
        }

        String safeKey = pieceKey.replace(":", "_");
        File file = new File(dir, safeKey);

        try (FileOutputStream fos = new FileOutputStream(file)) {
            fos.write(data);
        }

        System.out.println("Saved: " + pieceKey + " (" + data.length + " bytes)");
    }

    public void savePieceData(int pieceIndex, byte[] data) throws IOException {
        File dir = new File(storageDir);
        if (!dir.exists()) {
            dir.mkdirs();
        }

        File file = new File(dir, "piece_" + pieceIndex);

        try (FileOutputStream fos = new FileOutputStream(file)) {
            fos.write(data);
        }
    }

    public void saveBlock(int pieceIndex, int offset, byte[] data) {
        // Store block temporarily
        String key = pieceIndex + "_" + offset + "_" + data.length;
        blockBuffer.put(key.hashCode(), data);

        // If we have all blocks for this piece, assemble it
        // This is simplified - in production would track all blocks
    }

    public byte[] getBlock(int pieceIndex, int offset, int length) throws IOException {
        // First check if full piece exists
        byte[] piece = loadPieceData(pieceIndex);
        if (piece != null && offset + length <= piece.length) {
            return Arrays.copyOfRange(piece, offset, offset + length);
        }

        // Try to assemble from blocks
        byte[] fullPiece = assemblePiece(pieceIndex);
        if (fullPiece != null && offset + length <= fullPiece.length) {
            return Arrays.copyOfRange(fullPiece, offset, offset + length);
        }

        return null;
    }

    @SuppressWarnings("unused")
    private byte[] assemblePiece(int pieceIndex) {
        // Simplified - in production would track all block offsets
        return null;
    }

    public int getTotalPieces(String infoHash) {
        List<byte[]> list = pieces.get(infoHash);
        return list == null ? 0 : list.size();
    }

    public byte[] computeSha1(byte[] data) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            return digest.digest(data);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new RuntimeException("SHA-1 error", e);
        }
    }

    public boolean verifyPieceHash(byte[] pieceData, byte[] expectedHash) {
        byte[] actualHash = computeSha1(pieceData);
        return Arrays.equals(actualHash, expectedHash);
    }
}
