package model;

import util.HashUtil;

import java.io.Serializable;

/**
 * Torrent information for API responses.
 */
public class TorrentInfo implements Serializable {
    private static final long serialVersionUID = 1L;

    private String name;
    private String path;
    private String infoHash;
    private long fileSize;
    private int pieceLength;
    private int pieceCount;
    private int connectedPeers;
    private int downloadedPieces;
    private double progress;
    private long createdAt;
    private String status; // seeding, downloading, paused, completed

    public TorrentInfo() {}

    public TorrentInfo(String name, String path, String infoHash) {
        this.name = name;
        this.path = path;
        this.infoHash = infoHash;
        this.createdAt = System.currentTimeMillis();
        this.status = "unknown";
    }

    // Getters and Setters
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }

    public String getPath() { return path; }
    public void setPath(String path) { this.path = path; }

    public String getInfoHash() { return infoHash; }
    public void setInfoHash(String infoHash) { this.infoHash = infoHash; }

    public long getFileSize() { return fileSize; }
    public void setFileSize(long fileSize) { this.fileSize = fileSize; }

    public int getPieceLength() { return pieceLength; }
    public void setPieceLength(int pieceLength) { this.pieceLength = pieceLength; }

    public int getPieceCount() { return pieceCount; }
    public void setPieceCount(int pieceCount) { this.pieceCount = pieceCount; }

    public int getConnectedPeers() { return connectedPeers; }
    public void setConnectedPeers(int connectedPeers) { this.connectedPeers = connectedPeers; }

    public int getDownloadedPieces() { return downloadedPieces; }
    public void setDownloadedPieces(int downloadedPieces) { this.downloadedPieces = downloadedPieces; }

    public double getProgress() { return progress; }
    public void setProgress(double progress) { this.progress = progress; }

    public long getCreatedAt() { return createdAt; }
    public void setCreatedAt(long createdAt) { this.createdAt = createdAt; }

    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }

    @Override
    public String toString() {
        return "TorrentInfo{" +
                "name='" + name + '\'' +
                ", infoHash='" + infoHash + '\'' +
                ", size=" + fileSize +
                ", progress=" + progress + "%" +
                ", status='" + status + '\'' +
                '}';
    }
}
