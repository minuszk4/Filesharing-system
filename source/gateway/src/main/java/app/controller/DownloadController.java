package app.controller;

import app.service.NodeDiscoveryService;
import model.TorrentFile;
import model.Contact;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import java.io.IOException;
import java.io.InputStream;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

@RestController
@RequestMapping("download")
public class DownloadController {

    private RestTemplate restTemplate = new RestTemplate();
    private final NodeDiscoveryService nodeDiscoveryService;

    public DownloadController(NodeDiscoveryService nodeDiscoveryService) {
        this.nodeDiscoveryService = nodeDiscoveryService;
    }

    /**
     * Gateway forward request đến node và stream response về client
     */
    @GetMapping(value = "/magnet", produces = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    public ResponseEntity<StreamingResponseBody> downloadMagnet(
            @RequestParam("hash") String infoHash) {

        System.out.println("[Gateway] Starting download for hash: " + infoHash);

        // 1. Tìm node có metadata
        String nodeUrl = findNodeWithMetadata(infoHash);
        if (nodeUrl == null) {
            System.err.println("[Gateway] No node found with metadata for: " + infoHash);
            return ResponseEntity.notFound().build();
        }

        // 2. Lấy metadata để biết file size
        TorrentFile metadata = getMetadataFromNode(nodeUrl, infoHash);
        if (metadata == null) {
            System.err.println("[Gateway] Failed to fetch metadata from node");
            return ResponseEntity.notFound().build();
        }

        String filename = metadata.getFileName();
        long fileSize = metadata.getFileSize();

        System.out.println("[Gateway] Proxying to node: " + nodeUrl);
        System.out.println("[Gateway] File: " + filename + ", Size: " + fileSize + " bytes");

        // 3. Tạo streaming response
        StreamingResponseBody stream = outputStream -> {
            String url = nodeUrl + "/node/download/stream?hash=" + infoHash;
            AtomicLong totalBytesStreamed = new AtomicLong(0);

            try {
                restTemplate.execute(url, HttpMethod.GET, null, clientHttpResponse -> {

                    System.out.println("[Gateway] Connected to node, starting stream...");

                    InputStream inputStream = clientHttpResponse.getBody();
                    byte[] buffer = new byte[65536]; // 64KB buffer
                    int bytesRead;
                    long lastLog = System.currentTimeMillis();

                    while ((bytesRead = inputStream.read(buffer)) != -1) {
                        outputStream.write(buffer, 0, bytesRead);
                        outputStream.flush();

                        long streamed = totalBytesStreamed.addAndGet(bytesRead);

                        // Log mỗi 5 giây
                        long now = System.currentTimeMillis();
                        if (now - lastLog > 5000) {
                            double progress = (streamed * 100.0) / fileSize;
                            System.out.println(String.format("[Gateway] Progress: %.2f%% (%d/%d bytes)",
                                    progress, streamed, fileSize));
                            lastLog = now;
                        }
                    }

                    outputStream.flush();

                    System.out.println("[Gateway] ✅ Streaming completed");
                    System.out.println("[Gateway] Total bytes streamed: " + totalBytesStreamed.get());
                    System.out.println("[Gateway] Expected file size: " + fileSize);

                    if (totalBytesStreamed.get() != fileSize) {
                        System.err.println("[Gateway] ⚠️ WARNING: Size mismatch!");
                    }

                    return null;
                });

            } catch (Exception e) {
                System.err.println("[Gateway] ❌ Proxy failed: " + e.getMessage());
                e.printStackTrace();
                throw new IOException("Download failed: " + e.getMessage(), e);
            }
        };



        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_OCTET_STREAM_VALUE)
                .header(HttpHeaders.CONTENT_LENGTH, String.valueOf(fileSize)) // ✅ QUAN TRỌNG!
                .header(HttpHeaders.CACHE_CONTROL, "no-cache, no-store, must-revalidate")
                .header(HttpHeaders.PRAGMA, "no-cache")
                .header(HttpHeaders.EXPIRES, "0")
                .body(stream);
    }

    private String findNodeWithMetadata(String infoHash) {
        System.out.println("[Gateway] Searching for node with metadata...");
        List<String> metadataNodes = new ArrayList<>();

        for (Contact contact : nodeDiscoveryService.listNodes()) {
            String nodeUrl = "http://" + contact.getIp() + ":" + contact.getHttpPort();
            try {
                ResponseEntity<TorrentFile> response = restTemplate.getForEntity(
                        nodeUrl + "/node/metadata?hash=" + infoHash,
                        TorrentFile.class
                );
                if (response.getStatusCode().is2xxSuccessful() && response.getBody() != null) {
                    System.out.println("[Gateway] Found metadata at: " + nodeUrl);
                    metadataNodes.add(nodeUrl);
                }
            } catch (Exception e) {
                System.err.println("[Gateway] Node " + nodeUrl + " failed: " + e.getMessage());
            }
        }

        if (metadataNodes.isEmpty()) {
            return null;
        }

        // Prefer node that has first piece locally to avoid slow DHT piece lookup for big files.
        for (String nodeUrl : metadataNodes) {
            if (hasPiece(nodeUrl, infoHash, 0)) {
                System.out.println("[Gateway] Selected node with local piece: " + nodeUrl);
                return nodeUrl;
            }
        }

        System.out.println("[Gateway] No node confirmed local piece; fallback to first metadata node");
        return metadataNodes.get(0);
    }

    private boolean hasPiece(String nodeUrl, String infoHash, int pieceIndex) {
        try {
            ResponseEntity<Map> response = restTemplate.getForEntity(
                    nodeUrl + "/node/has-piece?hash=" + infoHash + "&index=" + pieceIndex,
                    Map.class
            );
            Object exists = response.getBody() != null ? response.getBody().get("exists") : null;
            return Boolean.TRUE.equals(exists);
        } catch (Exception e) {
            return false;
        }
    }

    private TorrentFile getMetadataFromNode(String nodeUrl, String infoHash) {
        try {
            ResponseEntity<TorrentFile> response = restTemplate.getForEntity(
                    nodeUrl + "/node/metadata?hash=" + infoHash,
                    TorrentFile.class
            );
            return response.getBody();
        } catch (Exception e) {
            System.err.println("[Gateway] Failed to get metadata: " + e.getMessage());
            return null;
        }
    }
}