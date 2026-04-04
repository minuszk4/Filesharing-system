package app.service;

import model.Contact;
import model.NodeID;
import app.model.NodeInfo;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class NodeDiscoveryService {

    private RestTemplate rest;

    // Registry of nodes that have self-registered with the gateway.
    private final Map<String, NodeInfo> registeredNodes = new ConcurrentHashMap<>();

    public NodeDiscoveryService() {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(3000); // hoặc timeoutMs nếu muốn dynamic
        requestFactory.setReadTimeout(3000);
        this.rest = new RestTemplate(requestFactory);
    }

    public void registerNode(NodeInfo nodeInfo) {
        if (nodeInfo == null || nodeInfo.getNodeId() == null || nodeInfo.getNodeId().isBlank()) {
            return;
        }

        nodeInfo.setActive(true);
        nodeInfo.setLastSeen(System.currentTimeMillis());
        registeredNodes.put(nodeInfo.getNodeId(), nodeInfo);
        System.out.println("✅ Registered node: " + nodeInfo.getIp() + ":" + nodeInfo.getHttpPort());
    }

    public void unregisterNode(String nodeId) {
        if (nodeId != null) {
            registeredNodes.remove(nodeId);
        }
    }


    /**
     * Lấy danh sách tất cả node đã biết
     */
    public List<Contact> getKnownNodes() {
        return listNodes();
    }


    /**
     * Ping một node để kiểm tra trạng thái online/offline
     */
    public boolean ping(NodeInfo node) {
        try {
            String url = "http://" + node.getIp() + ":" + node.getHttpPort() + "/node/nodes";
            rest.getForObject(url, String.class);
            node.setActive(true);
            return true;
        } catch (Exception ex) {
            node.setActive(false);
            return false;
        }
    }

    public List<Contact> listNodes() {
        List<Contact> contacts = new ArrayList<>();
        for (NodeInfo nodeInfo : registeredNodes.values()) {
            try {
                NodeID nodeId = NodeID.fromHash(nodeInfo.getNodeId());
                contacts.add(new Contact(nodeId, InetAddress.getByName(nodeInfo.getIp()), nodeInfo.getPort(), nodeInfo.getHttpPort()));
            } catch (Exception e) {
                System.err.println("⚠️ Không chuyển được node registry thành Contact: " + nodeInfo + " -> " + e.getMessage());
            }
        }
        return contacts;
    }

    public List<NodeInfo> listNodeInfos() {
        return new ArrayList<>(registeredNodes.values());
    }
}
