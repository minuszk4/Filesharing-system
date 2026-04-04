package app.service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import app.model.NodeInfo;
import model.Contact;
import model.FileInfo;
import model.TorrentInfo;

@Service
public class GatewayService {

    private final NodeDiscoveryService nodeDiscoveryService;
    private final NodeClient nodeClient;

    // Local cache of torrent information
    private final Map<String, TorrentInfo> torrentCache = new ConcurrentHashMap<>();

    public GatewayService(NodeDiscoveryService nodeDiscoveryService, NodeClient nodeClient) {
        this.nodeDiscoveryService = nodeDiscoveryService;
        this.nodeClient = nodeClient;
    }

    public FileInfo store(MultipartFile file) throws Exception {
        List<Contact> nodes = nodeDiscoveryService.listNodes();
        if (nodes.isEmpty()) {
            throw new RuntimeException("Khong co node nao kha dung trong mang DHT!");
        }

        // Shuffle to spread load, then failover across nodes to avoid hanging on one bad node.
        List<Contact> candidates = new ArrayList<>(nodes);
        Collections.shuffle(candidates);

        String hash = null;
        Exception lastError = null;

        for (Contact chosenNode : candidates) {
            try {
                System.out.println("Gui file den node: " + chosenNode.getIp() + ":" + chosenNode.getHttpPort());
                hash = nodeClient.uploadFile(chosenNode, file);
                if (hash != null && !hash.isBlank()) {
                    break;
                }
            } catch (Exception e) {
                lastError = e;
                System.err.println("Upload fail tai node " + chosenNode.getIp() + ":" + chosenNode.getHttpPort() + " -> " + e.getMessage());
            }
        }

        if (hash == null || hash.isBlank()) {
            if (lastError != null) {
                throw new RuntimeException("Upload that bai tren tat ca node", lastError);
            }
            throw new RuntimeException("Upload that bai tren tat ca node");
        }

        // Cache torrent info
        TorrentInfo torrentInfo = new TorrentInfo();
        torrentInfo.setName(file.getOriginalFilename());
        torrentInfo.setInfoHash(hash);
        torrentInfo.setFileSize(file.getSize());
        torrentInfo.setStatus("seeding");
        torrentCache.put(hash, torrentInfo);

        return new FileInfo(file.getOriginalFilename(), file.getSize(), file.getName(), hash);
    }

    public FileInfo findFileByHash(String hash) throws Exception {
        List<Contact> nodes = nodeDiscoveryService.listNodes();
        if (nodes.isEmpty()) {
            throw new RuntimeException("Khong co node nao kha dung trong mang DHT!");
        }

        List<Contact> candidates = new ArrayList<>(nodes);
        Collections.shuffle(candidates);
        long deadlineMs = System.currentTimeMillis() + 8000;

        for (Contact candidate : candidates) {
            if (System.currentTimeMillis() > deadlineMs) {
                System.out.println("Find timeout budget reached, stop probing more nodes");
                break;
            }
            System.out.println("Gui yeu cau find toi node: " + candidate.getIp() + ":" + candidate.getHttpPort());
            FileInfo info = nodeClient.findFile(candidate, hash);
            if (info != null) {
                System.out.println("File tim thay: " + info.getName());
                return info;
            }
        }

        return null;
    }

    public List<Contact> listNodes() {
        return nodeDiscoveryService.listNodes();
    }

    /**
     * Get torrent information from the cache or fetch from network.
     */
    public TorrentInfo getTorrentInfo(String infoHash) {
        // Check cache first
        TorrentInfo cached = torrentCache.get(infoHash);
        if (cached != null) {
            return cached;
        }

        // Fetch from a random node
        List<Contact> nodes = nodeDiscoveryService.listNodes();
        if (nodes.isEmpty()) {
            return null;
        }

        Contact chosenNode = nodes.get(new Random().nextInt(nodes.size()));
        try {
            TorrentInfo info = nodeClient.getTorrentMetadata(chosenNode, infoHash);
            if (info != null) {
                torrentCache.put(infoHash, info);
            }
            return info;
        } catch (Exception e) {
            System.err.println("Error fetching torrent info: " + e.getMessage());
            return null;
        }
    }

    /**
     * Find peers for a torrent from DHT.
     */
    public List<NodeInfo> findPeers(String infoHash) {
        List<NodeInfo> peers = new ArrayList<>();

        List<Contact> nodes = nodeDiscoveryService.listNodes();
        for (Contact node : nodes) {
            try {
                List<NodeInfo> nodePeers = nodeClient.findPeers(node, infoHash);
                peers.addAll(nodePeers);
            } catch (Exception e) {
                System.err.println("Error finding peers from " + node.getIp() + ": " + e.getMessage());
            }
        }

        return peers;
    }

    /**
     * Announce this gateway as a peer for a torrent.
     */
    public void announceTorrent(String infoHash) {
        List<Contact> nodes = nodeDiscoveryService.listNodes();
        for (Contact node : nodes) {
            try {
                nodeClient.announcePeer(node, infoHash);
            } catch (Exception e) {
                System.err.println("Error announcing to " + node.getIp() + ": " + e.getMessage());
            }
        }
    }

    /**
     * Get download status for a torrent.
     */
    public Map<String, Object> getDownloadStatus(String infoHash) {
        Map<String, Object> status = new HashMap<>();
        status.put("infoHash", infoHash);

        TorrentInfo torrent = torrentCache.get(infoHash);
        if (torrent != null) {
            status.put("name", torrent.getName());
            status.put("progress", torrent.getProgress());
            status.put("status", torrent.getStatus());
            status.put("peers", torrent.getConnectedPeers());
            status.put("downloadedPieces", torrent.getDownloadedPieces());
            status.put("totalPieces", torrent.getPieceCount());
        } else {
            status.put("status", "not_found");
        }

        return status;
    }

    /**
     * List all active torrents being shared.
     */
    public List<TorrentInfo> listActiveTorrents() {
        return new ArrayList<>(torrentCache.values());
    }

    /**
     * Get network statistics.
     */
    public Map<String, Object> getNetworkStats() {
        Map<String, Object> stats = new HashMap<>();

        List<Contact> nodes = nodeDiscoveryService.listNodes();
        stats.put("totalNodes", nodes.size());
        stats.put("activeTorrents", torrentCache.size());

        long totalSeeding = torrentCache.values().stream()
                .filter(t -> "seeding".equals(t.getStatus()))
                .count();
        long totalDownloading = torrentCache.values().stream()
                .filter(t -> "downloading".equals(t.getStatus()))
                .count();

        stats.put("seeding", totalSeeding);
        stats.put("downloading", totalDownloading);

        return stats;
    }
}
