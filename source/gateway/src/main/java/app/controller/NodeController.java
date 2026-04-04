package app.controller;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import app.service.NodeDiscoveryService;
import app.model.NodeInfo;

@RestController
@RequestMapping("/nodes")
public class NodeController {

    private final NodeDiscoveryService nodeDiscoveryService;

    @Autowired
    public NodeController(NodeDiscoveryService nodeDiscoveryService) {
        this.nodeDiscoveryService = nodeDiscoveryService;
    }


    @GetMapping("/node/all")
    public List<Map<String, Object>> getAllNodes() {
        return nodeDiscoveryService.listNodeInfos().stream().map(this::toNodeResponse).toList();
    }

    @PostMapping("/node/register")
    public Map<String, Object> registerNode(@RequestBody NodeInfo nodeInfo) {
        nodeDiscoveryService.registerNode(nodeInfo);

        Map<String, Object> response = new HashMap<>();
        response.put("success", true);
        response.put("totalNodes", nodeDiscoveryService.listNodeInfos().size());
        response.put("nodeId", nodeInfo.getNodeId());
        return response;
    }

    private Map<String, Object> toNodeResponse(NodeInfo nodeInfo) {
        Map<String, Object> node = new HashMap<>();
        node.put("ip", nodeInfo.getIp());
        node.put("port", nodeInfo.getPort());
        node.put("httpPort", nodeInfo.getHttpPort());
        node.put("nodeId", nodeInfo.getNodeId());
        node.put("active", nodeInfo.isActive());
        node.put("lastSeen", nodeInfo.getLastSeen());
        return node;
    }
}
