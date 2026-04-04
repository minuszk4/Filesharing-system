package app.model;

import java.io.Serializable;

/**
 * Node information for display and tracking.
 */
public class NodeInfo implements Serializable {
    private static final long serialVersionUID = 1L;

    private String nodeId;
    private String ip;
    private int port;
    private int httpPort;
    private boolean isActive;
    private long lastSeen;

    public NodeInfo() {}

    public NodeInfo(String nodeId, String ip, int port, int httpPort) {
        this.nodeId = nodeId;
        this.ip = ip;
        this.port = port;
        this.httpPort = httpPort;
        this.isActive = true;
        this.lastSeen = System.currentTimeMillis();
    }

    public String getNodeId() {
        return nodeId;
    }

    public void setNodeId(String nodeId) {
        this.nodeId = nodeId;
    }

    public String getIp() {
        return ip;
    }

    public void setIp(String ip) {
        this.ip = ip;
    }

    public int getPort() {
        return port;
    }

    public void setPort(int port) {
        this.port = port;
    }

    public int getHttpPort() {
        return httpPort;
    }

    public void setHttpPort(int httpPort) {
        this.httpPort = httpPort;
    }

    public boolean isActive() {
        return isActive;
    }

    public void setActive(boolean active) {
        isActive = active;
    }

    public long getLastSeen() {
        return lastSeen;
    }

    public void setLastSeen(long lastSeen) {
        this.lastSeen = lastSeen;
    }

    @Override
    public String toString() {
        return "NodeInfo{" +
                "nodeId='" + nodeId + '\'' +
                ", ip='" + ip + '\'' +
                ", port=" + port +
                ", httpPort=" + httpPort +
                '}';
    }
}
