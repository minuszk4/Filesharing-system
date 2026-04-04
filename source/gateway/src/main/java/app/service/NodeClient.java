package app.service;

import app.model.NodeInfo;
import model.Contact;
import model.MultipartInputStreamFileResource;
import model.TorrentInfo;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.multipart.MultipartFile;
import model.FileInfo;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

@Component
public class NodeClient {

    private static final Logger logger = Logger.getLogger(NodeClient.class.getName());
    private final RestTemplate rest;
    private final RestTemplate findRest;

    public NodeClient(RestTemplate rest) {
        this.rest = rest;

        // Keep find requests responsive even when a node is slow or unreachable.
        SimpleClientHttpRequestFactory findFactory = new SimpleClientHttpRequestFactory();
        findFactory.setConnectTimeout(1500);
        findFactory.setReadTimeout(1500);
        this.findRest = new RestTemplate(findFactory);
    }

    public String uploadFile(Contact node, MultipartFile file) throws IOException {
        String url = "http://" + node.getIp() + ":" + node.getHttpPort() + "/node/upload";

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.MULTIPART_FORM_DATA);

        MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
        body.add("file", new MultipartInputStreamFileResource(
                file.getInputStream(),
                file.getOriginalFilename(),
                file.getSize()
        ));

        HttpEntity<MultiValueMap<String, Object>> requestEntity = new HttpEntity<>(body, headers);

        ResponseEntity<String> response = rest.postForEntity(url, requestEntity, String.class);

        System.out.println("Upload response: " + response.getBody());
        return response.getBody();
    }

    public FileInfo findFile(Contact node, String hash) {
        String url = "http://" + node.getIp() + ":" + node.getHttpPort() + "/node/find?hash=" + hash;

        try {
            ResponseEntity<FileInfo> response = findRest.getForEntity(url, FileInfo.class);
            return response.getBody();
        } catch (HttpClientErrorException.NotFound e) {
            // 404 is expected when a node does not have the hash; keep logs concise.
            logger.log(Level.INFO, "Node {0}:{1} does not have hash {2}",
                    new Object[]{node.getIp(), node.getHttpPort(), hash});
            return null;
        } catch (IllegalArgumentException | org.springframework.web.client.RestClientException e) {
            logger.log(Level.WARNING, "Loi khi tim file tu node " + node.getIp() + ":" + node.getHttpPort(), e);
            return null;
        }
    }

    public TorrentInfo getTorrentMetadata(Contact node, String infoHash) {
        String url = "http://" + node.getIp() + ":" + node.getHttpPort() + "/node/torrent/" + infoHash;
        try {
            ResponseEntity<TorrentInfo> response = rest.getForEntity(url, TorrentInfo.class);
            return response.getBody();
        } catch (IllegalArgumentException | org.springframework.web.client.RestClientException e) {
            logger.log(Level.WARNING, "Loi khi lay torrent metadata: " + e.getMessage(), e);
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    public List<NodeInfo> findPeers(Contact node, String infoHash) {
        String url = "http://" + node.getIp() + ":" + node.getHttpPort() + "/node/peers/" + infoHash;
        try {
            ResponseEntity<List<Map<String, Object>>> response = rest.getForEntity(url, 
                (Class<List<Map<String, Object>>>) (Class<?>) List.class);
            List<Map<String, Object>> body = response.getBody();
            if (body != null) {
                List<NodeInfo> result = new ArrayList<>();
                for (Map<String, Object> map : body) {
                    if (map == null) continue;
                    NodeInfo ni = new NodeInfo();
                    ni.setNodeId(String.valueOf(map.get("nodeId")));
                    ni.setIp(String.valueOf(map.get("ip")));
                    ni.setPort(((Number) map.get("port")).intValue());
                    ni.setHttpPort(((Number) map.get("httpPort")).intValue());
                    result.add(ni);
                }
                return result;
            }
            return new ArrayList<>();
        } catch (IllegalArgumentException | org.springframework.web.client.RestClientException e) {
            logger.log(Level.WARNING, "Loi khi tim peers: " + e.getMessage(), e);
            return new ArrayList<>();
        }
    }

    public void announcePeer(Contact node, String infoHash) {
        String url = "http://" + node.getIp() + ":" + node.getHttpPort() + "/node/announce/" + infoHash;
        try {
            rest.postForEntity(url, null, String.class);
        } catch (IllegalArgumentException | org.springframework.web.client.RestClientException e) {
            logger.log(Level.WARNING, "Loi khi announce peer: " + e.getMessage(), e);
        }
    }
}