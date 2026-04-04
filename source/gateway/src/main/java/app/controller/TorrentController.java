package app.controller;

import model.TorrentInfo;
import app.model.NodeInfo;
import app.service.GatewayService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * Torrent API Controller.
 * Provides endpoints for torrent metadata, peers, and download status.
 */
@RestController
@RequestMapping("/torrent")
public class TorrentController {

    private final GatewayService gatewayService;

    public TorrentController(GatewayService gatewayService) {
        this.gatewayService = gatewayService;
    }

    /**
     * Get torrent information by info hash.
     */
    @GetMapping("/{infoHash}")
    public ResponseEntity<TorrentInfo> getTorrentInfo(@PathVariable String infoHash) {
        try {
            TorrentInfo info = gatewayService.getTorrentInfo(infoHash);
            if (info != null) {
                return ResponseEntity.ok(info);
            }
            return ResponseEntity.notFound().build();
        } catch (Exception e) {
            System.err.println("Error getting torrent info: " + e.getMessage());
            return ResponseEntity.internalServerError().build();
        }
    }

    /**
     * Get peers for a specific torrent from DHT.
     */
    @GetMapping("/{infoHash}/peers")
    public ResponseEntity<List<NodeInfo>> getPeers(@PathVariable String infoHash) {
        try {
            List<NodeInfo> peers = gatewayService.findPeers(infoHash);
            return ResponseEntity.ok(peers);
        } catch (Exception e) {
            System.err.println("Error finding peers: " + e.getMessage());
            return ResponseEntity.internalServerError().build();
        }
    }

    /**
     * Announce this gateway as a peer for a torrent.
     */
    @PostMapping("/{infoHash}/announce")
    public ResponseEntity<Map<String, Object>> announceTorrent(@PathVariable String infoHash) {
        try {
            gatewayService.announceTorrent(infoHash);
            return ResponseEntity.ok(Map.of(
                    "success", true,
                    "infoHash", infoHash,
                    "message", "Torrent announced successfully"
            ));
        } catch (Exception e) {
            System.err.println("Error announcing torrent: " + e.getMessage());
            return ResponseEntity.internalServerError().body(Map.of(
                    "success", false,
                    "error", e.getMessage()
            ));
        }
    }

    /**
     * Get download status for a torrent.
     */
    @GetMapping("/{infoHash}/status")
    public ResponseEntity<Map<String, Object>> getDownloadStatus(@PathVariable String infoHash) {
        try {
            Map<String, Object> status = gatewayService.getDownloadStatus(infoHash);
            return ResponseEntity.ok(status);
        } catch (Exception e) {
            System.err.println("Error getting download status: " + e.getMessage());
            return ResponseEntity.internalServerError().build();
        }
    }

    /**
     * List all active torrents being shared.
     */
    @GetMapping("/list")
    public ResponseEntity<List<TorrentInfo>> listTorrents() {
        try {
            List<TorrentInfo> torrents = gatewayService.listActiveTorrents();
            return ResponseEntity.ok(torrents);
        } catch (Exception e) {
            System.err.println("Error listing torrents: " + e.getMessage());
            return ResponseEntity.internalServerError().build();
        }
    }

    /**
     * Get network statistics.
     */
    @GetMapping("/stats")
    public ResponseEntity<Map<String, Object>> getNetworkStats() {
        try {
            Map<String, Object> stats = gatewayService.getNetworkStats();
            return ResponseEntity.ok(stats);
        } catch (Exception e) {
            System.err.println("Error getting network stats: " + e.getMessage());
            return ResponseEntity.internalServerError().build();
        }
    }
}
