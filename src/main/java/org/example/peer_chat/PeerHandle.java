package org.example.peer_chat;

import javax.sound.sampled.LineUnavailableException;
import java.io.IOException;
import java.net.*;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

public class PeerHandle {
    private final String name;
    private final ServerSocket serverSocket;
    private final int listenPort;
    private final ChatDb db;
    private final MessageHandler messageHandler;
    private final PeerDiscovery discovery;
    private VoiceEngine voiceEngine;
    private VideoEngine videoEngine;
    private GroupVoiceEngine groupVoiceEngine;
    private GroupVideoEngine groupVideoEngine;

    // cache: peerName -> "ip:tcpPort"
    private final Map<String, String> cachedPeers = new ConcurrentHashMap<>();

    // pending group invites owned by this peer (keyed by groupId)
    private final Map<String, PendingGroupInvite> pendingGroupInvites = new HashMap<>();

    private MessageListener listener;
    private volatile boolean inCall = false;
    private volatile String currentCallPeer = null;
    int localVoicePort;
    int localVideoPort;
    // lưu tạm videoPort của caller khi nhận CALL_REQUEST_VIDEO, dùng cho
    // acceptVideoCall()
    private volatile int pendingCallerVideoPort = -1;
    private final java.util.concurrent.ConcurrentHashMap<String, String> expectedGroupFiles = new java.util.concurrent.ConcurrentHashMap<>();

    // simple structure to track group invite state on the owner side
    private static class PendingGroupInvite {
        String groupId;
        String groupName;
        String owner;
        List<String> candidates;
        Set<String> accepted = new HashSet<>();
        Set<String> rejected = new HashSet<>();
    }

    public PeerHandle(String name, ChatDb db) throws IOException {
        this.name = name;
        this.db = db;

        this.serverSocket = new ServerSocket(0);
        this.listenPort = serverSocket.getLocalPort();

        localVoicePort = chooseRandomPort();
        localVideoPort = chooseRandomPort();

        this.messageHandler = new MessageHandler(this.name, serverSocket, this::onIncomingMessage,
                this::onIncomingFile);

        this.discovery = new PeerDiscovery(this.name, this.listenPort, (peerName, addr) -> {

            String old = cachedPeers.get(peerName);

            // Nếu chưa có entry cho peer này -> lưu lại và thông báo online
            if (old == null) {
                cachedPeers.put(peerName, addr);
                System.out.println("[Discovered peer] " + peerName + " -> " + addr);
                if (listener != null)
                    listener.onMessage("SYSTEM", "Peer online: " + peerName);
                return;
            }

            // Nếu đã biết peerName nhưng với địa chỉ khác, bỏ qua để tránh
            // bị nhảy qua lại giữa nhiều instance trùng tên (ổn định hơn).
            if (!old.equals(addr)) {
                // System.out.println("[Discovered peer] duplicate name " + peerName +
                // " at " + addr + ", keeping existing " + old);
            }
        });

        System.out.printf("[PeerHandle] %s TCP:%d VOICE:%d VIDEO:%d%n", name, listenPort, localVoicePort,
                localVideoPort);
    }

    private VoiceEngine getVoiceEngine() throws LineUnavailableException, SocketException {
        if (voiceEngine == null) {
            voiceEngine = new VoiceEngine(localVoicePort);
        }
        return voiceEngine;
    }

    private VideoEngine getVideoEngine() {
        if (videoEngine == null) {
            videoEngine = new VideoEngine(localVideoPort);
        }
        return videoEngine;
    }

    // Expose video engine for UI controllers (e.g. VideoCallModalController)
    public VideoEngine getVideoEngineForUi() {
        return getVideoEngine();
    }

    public GroupVoiceEngine getGroupVoiceEngine() {
        if (groupVoiceEngine == null) {
            try {
                int port = chooseRandomPort();
                groupVoiceEngine = new GroupVoiceEngine(port);
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
        return groupVoiceEngine;
    }

    // ===== GROUP VOICE CALL API =====
    public void startGroupVoiceCall(String groupId, String groupName) {
        try {
            GroupVoiceEngine engine = getGroupVoiceEngine();
            engine.start();
            List<String> members = db.getGroupMembers(groupId);
            String myIp = getLocalAddress();
            String payload = "GROUP_CALL_INVITE|" + groupId + "|" + groupName + "|" + name + "|" + myIp + "|" + engine.getLocalPort();
            for (String member : members) {
                if (!member.equals(name)) {
                    sendToByName(member, payload);
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public void acceptGroupVoiceCall(String groupId, String callerIp, int callerVoicePort) {
        try {
            GroupVoiceEngine engine = getGroupVoiceEngine();
            engine.start();
            engine.addParticipant(callerIp, callerVoicePort);

            List<String> members = db.getGroupMembers(groupId);
            String myIp = getLocalAddress();
            String payload = "GROUP_CALL_JOIN|" + groupId + "|" + name + "|" + myIp + "|" + engine.getLocalPort();
            for (String member : members) {
                if (!member.equals(name)) {
                    sendToByName(member, payload);
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public void leaveGroupVoiceCall(String groupId) {
        try {
            List<String> members = db.getGroupMembers(groupId);
            String payload = "GROUP_CALL_LEAVE|" + groupId + "|" + name;
            for (String member : members) {
                if (!member.equals(name)) {
                    sendToByName(member, payload);
                }
            }
            if (groupVoiceEngine != null) {
                groupVoiceEngine.stop();
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public GroupVideoEngine getGroupVideoEngine() {
        if (groupVideoEngine == null) {
            try {
                int port = chooseRandomPort();
                groupVideoEngine = new GroupVideoEngine(name, port);
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
        return groupVideoEngine;
    }

    // ===== GROUP VIDEO CALL API =====
    public void startGroupVideoCall(String groupId, String groupName) {
        try {
            GroupVoiceEngine vEngine = getGroupVoiceEngine();
            vEngine.start();
            GroupVideoEngine vidEngine = getGroupVideoEngine();
            vidEngine.start();

            List<String> members = db.getGroupMembers(groupId);
            String myIp = getLocalAddress();
            String payload = "GROUP_VIDEO_CALL_INVITE|" + groupId + "|" + groupName + "|" + name + "|" + myIp + "|" + vEngine.getLocalPort() + "|" + vidEngine.getLocalPort();
            for (String member : members) {
                if (!member.equals(name)) {
                    sendToByName(member, payload);
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public void acceptGroupVideoCall(String groupId, String callerIp, int callerVoicePort, int callerVideoPort) {
        try {
            GroupVoiceEngine vEngine = getGroupVoiceEngine();
            vEngine.start();
            vEngine.addParticipant(callerIp, callerVoicePort);

            GroupVideoEngine vidEngine = getGroupVideoEngine();
            vidEngine.start();
            vidEngine.addParticipant(callerIp, callerVideoPort);

            List<String> members = db.getGroupMembers(groupId);
            String myIp = getLocalAddress();
            String payload = "GROUP_VIDEO_CALL_JOIN|" + groupId + "|" + name + "|" + myIp + "|" + vEngine.getLocalPort() + "|" + vidEngine.getLocalPort();
            for (String member : members) {
                if (!member.equals(name)) {
                    sendToByName(member, payload);
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public void leaveGroupVideoCall(String groupId) {
        try {
            List<String> members = db.getGroupMembers(groupId);
            String payload = "GROUP_VIDEO_CALL_LEAVE|" + groupId + "|" + name;
            for (String member : members) {
                if (!member.equals(name)) {
                    sendToByName(member, payload);
                }
            }
            if (groupVoiceEngine != null) {
                groupVoiceEngine.stop();
            }
            if (groupVideoEngine != null) {
                groupVideoEngine.stop();
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private int chooseRandomPort() {
        try (java.net.ServerSocket s = new java.net.ServerSocket(0)) {
            return s.getLocalPort();
        } catch (IOException e) {
            return 7000 + new Random().nextInt(2000);
        }
    }

    public String getName() {
        return name;
    }

    public void setListener(MessageListener listener) {
        this.listener = listener;
    }

    public List<String> getPeerList() {
        return cachedPeers.keySet().stream().sorted().collect(Collectors.toList());
    }

    public void removePeer(String peerName) {
        cachedPeers.remove(peerName);
        if (listener != null) {
            listener.onMessage("SYSTEM", "Peer offline: " + peerName);
            System.out.println("[removePeer] Peer offline: " + peerName);
        }
    }

    public void broadcastOffline() {
        for (String peerName : cachedPeers.keySet()) {
            sendToByName(peerName, "SYSTEM|OFFLINE|" + name);
        }
    }

    public void logout() {
        broadcastOffline(); // gửi tới các peer khác trước
        removePeer(name); // xóa khỏi cachedPeers của chính mình
    }

    public String lookup(String peerName) {
        return cachedPeers.get(peerName);
    }

    public void sendToByName(String peerName, String message) {
        String addr = lookup(peerName);
        if (addr == null) {
            System.out.println("[sendToByName] Peer not found: " + peerName);
            return;
        }
        messageHandler.sendText(addr, message);
    }

    public void sendFileByName(String peerName, String filePath) {
        String addr = lookup(peerName);
        if (addr == null) {
            System.out.println("[sendFile] Peer not found: " + peerName);
            return;
        }
        try {
            messageHandler.sendFile(addr, filePath);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public void sendGroupFileByName(String peerName, String filePath, String groupId) {
        String addr = lookup(peerName);
        if (addr == null) {
            System.out.println("[sendGroupFile] Peer not found: " + peerName);
            return;
        }
        try {
            messageHandler.sendGroupFile(addr, filePath, groupId);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    // ===== GROUP CHAT HIGH-LEVEL API (owner side) =====

    /**
     * Owner gọi hàm này sau khi chọn danh sách bạn bè online để mời vào group.
     * Yêu cầu: members.size() >= 2 để tổng thành viên (kể cả owner) >= 3.
     */
    public String createGroupWithInvites(String groupName, List<String> members) {
        if (members == null || members.isEmpty()) {
            System.out.println("[Group] Need at least 1 member besides owner to create group");
            return null;
        }

        String groupId = UUID.randomUUID().toString();
        PendingGroupInvite inv = new PendingGroupInvite();
        inv.groupId = groupId;
        inv.groupName = groupName;
        inv.owner = name;
        inv.candidates = new ArrayList<>(members);
        pendingGroupInvites.put(groupId, inv);

        String membersCsv = String.join(",", members);
        String payload = "GROUP_INVITE|" + groupId + "|" + groupName + "|" + name + "|" + membersCsv;

        for (String m : members) {
            sendToByName(m, payload);
        }

        // Tạo group local ngay lập tức cho owner để có thể bắt đầu chat/lưu lịch sử
        db.insertGroup(groupId, groupName, name);
        java.util.List<String> initialMembers = new java.util.ArrayList<>();
        initialMembers.add(name); // owner
        db.insertGroupMembers(groupId, initialMembers);
        if (listener != null) {
            listener.onGroupCreated(groupId, groupName, name, initialMembers);
        }

        System.out.println("[Group] Sent invite for group " + groupName + " to " + membersCsv);
        return groupId;
    }

    /**
     * Gửi tin nhắn trong group: broadcast tới tất cả thành viên (trừ chính mình).
     */
    public void sendGroupMessage(String groupId, String content) {
        // Lấy danh sách thành viên từ DB
        List<String> members = db.getGroupMembers(groupId);
        // Lưu tin nhắn local cho chính mình
        db.insertGroupMessage(groupId, name, content);
        for (String member : members) {
            if (member.equals(name))
                continue; // không gửi lại cho chính mình
            sendToByName(member, "GROUP_MSG|" + groupId + "|" + name + "|" + content);
        }
    }

    public void notifyLocalGroupRenamed(String groupId, String newName) {
        if (listener != null) {
            listener.onGroupRenamed(groupId, newName);
        }
    }

    public void notifyLocalGroupLeft(String groupId, String member) {
        if (listener != null) {
            listener.onGroupMemberLeft(groupId, member);
        }
    }

    // start a call: send request to target; when accept received, both sides will
    // start voiceEngine
    public void startVoiceCall(String peerName) throws SocketException, LineUnavailableException {
        if (inCall) {
            System.out.println("[Call] Already in call");
            return;
        }

        String addr = lookup(peerName);
        if (addr == null) {
            System.out.println("[Call] Peer not found");
            return;
        }

        // Đánh dấu đang trong quá trình gọi (chưa được accept)
        // KHÔNG set inCall = true và KHÔNG gọi onCallStarted() ở đây
        // onCallStarted() chỉ được gọi khi nhận CALL_ACCEPT
        currentCallPeer = peerName;

        // addr = ip:tcpPort
        // send CALL_REQUEST|callerName|callerIp|callerVoicePort
        String myIp = getLocalAddress();
        String msg = "CALL_REQUEST|" + name + "|" + myIp + "|" + getVoiceEngine().getLocalPort();

        messageHandler.sendText(addr, msg);
        System.out.println("[Call] requested call to " + peerName + " via " + addr);
    }

    // start a video call: similar to voice call but with VIDEO signaling
    public void startVideoCall(String peerName) throws SocketException, LineUnavailableException {
        if (inCall) {
            System.out.println("[VideoCall] Already in call");
            return;
        }

        String addr = lookup(peerName);
        if (addr == null) {
            System.out.println("[VideoCall] Peer not found");
            return;
        }

        // Đánh dấu đang trong quá trình gọi video (chưa được accept)
        currentCallPeer = peerName;

        // send CALL_REQUEST_VIDEO|callerName|callerIp|callerVoicePort|callerVideoPort
        String myIp = getLocalAddress();
        String msg = "CALL_REQUEST_VIDEO|" + name + "|" + myIp + "|" + getVoiceEngine().getLocalPort() + "|"
                + getVideoEngine().getLocalPort();
        messageHandler.sendText(addr, msg);
        System.out.println("[VideoCall] requested video call to " + peerName + " via " + addr);
    }

    // called when user accepts an incoming CALL_REQUEST
    public void acceptCall(String callerName, String callerIp, int callerVoicePort)
            throws SocketException, LineUnavailableException {

        if (inCall)
            return;
        currentCallPeer = callerName;
        inCall = true;

        String addr = lookup(callerName);

        if (addr != null) {
            String myIp = getLocalAddress();
            String resp = "CALL_ACCEPT|" + name + "|" + myIp + "|" + getVoiceEngine().getLocalPort();
            messageHandler.sendText(addr, resp);
        }
        // start local voice engine to send/receive to caller
        getVoiceEngine().start(callerIp, callerVoicePort);
        System.out.println("[Call] accepted and started voice with " + callerName);

        // Notify UI that call has started (for side B - the accepter)
        if (listener != null) {
            listener.onVoiceCallStarted(callerName);
        }
    }

    // called when user accepts an incoming CALL_REQUEST_VIDEO
    public void acceptVideoCall(String callerName, String callerIp, int callerVoicePort)
            throws SocketException, LineUnavailableException {
        if (inCall)
            return;

        currentCallPeer = callerName;
        inCall = true;

        String addr = lookup(callerName);

        if (addr != null) {
            String myIp = getLocalAddress();
            String resp = "CALL_ACCEPT_VIDEO|" + name + "|" + myIp + "|" + getVoiceEngine().getLocalPort() + "|"
                    + getVideoEngine().getLocalPort();
            messageHandler.sendText(addr, resp);
        }

        // callerVoicePort là cổng voice của caller, pendingCallerVideoPort là cổng
        // video
        int callerVideoPort = pendingCallerVideoPort;
        pendingCallerVideoPort = -1;

        getVoiceEngine().start(callerIp, callerVoicePort);
        if (callerVideoPort > 0) {
            getVideoEngine().start(callerIp, callerVideoPort);
        }
        System.out.println("[VideoCall] accepted and started video call with " + callerName);

        // Notify UI that video call has started (for side B - the accepter)
        if (listener != null) {
            listener.onVideoCallStarted(callerName);
        }
    }

    public void stopVoiceCall() throws SocketException, LineUnavailableException {
        System.out.println("[Peer] stopVoiceCall()");
        System.out.println("[Peer] inCall=" + inCall);
        System.out.println("[Peer] currentCallPeer=" + currentCallPeer);
        String peer = currentCallPeer;

        getVoiceEngine().stop();

        if (peer != null) {
            String addr = lookup(peer);
            if (addr != null) {
                System.out.println("[Peer] sending CALL_END to " + peer);
                messageHandler.sendText(addr, "CALL_END|" + name);
            }
        }
        inCall = false;
        currentCallPeer = null;

        // Notify listener that call has ended
        if (listener != null) {
            listener.onCallEnded(peer);
        }
    }

    public void sendVideoOn(String peerName) {
        String addr = lookup(peerName);
        if (addr != null) {
            messageHandler.sendText(addr, "CALL_VIDEO_ON|" + name);
        }
    }

    public void sendVideoOff(String peerName) {
        String addr = lookup(peerName);
        if (addr != null) {
            messageHandler.sendText(addr, "CALL_VIDEO_OFF|" + name);
        }
    }

    private void onIncomingMessage(String sender, String message) throws SocketException, LineUnavailableException {
        // signaling: CALL_REQUEST|caller|ip|voicePort
        if (message != null && message.startsWith("SYSTEM|OFFLINE|")) {
            String offlineUser = message.split("\\|")[2];
            cachedPeers.remove(offlineUser);

            if (listener != null) {
                listener.onMessage("SYSTEM", "Peer offline:" + offlineUser);
            }
            return;
        }

        // 5) Tin nhắn trong group
        if (message != null && message.startsWith("GROUP_MSG|")) {
            String[] p = message.split("\\|", 4);
            if (p.length >= 4 && listener != null) {
                String groupId = p[1];
                String from = p[2];
                String content = p[3];

                // Lưu lịch sử group
                db.insertGroupMessage(groupId, from, content);

                listener.onGroupMessage(groupId, from, content);
            }
            return;
        }
        // ==== GROUP MANAGEMENT ====
        if (message != null && message.startsWith("GROUP_FILE|")) {
            String[] p = message.split("\\|", 3);
            if (p.length >= 3) {
                String groupId = p[1];
                String filename = p[2];
                expectedGroupFiles.put(sender + "|" + filename, groupId);
            }
            return;
        }
        if (message != null && message.startsWith("GROUP_LEAVE|")) {
            String[] p = message.split("\\|", 3);
            if (p.length >= 3) {
                String groupId = p[1];
                String member = p[2];
                db.removeGroupMember(groupId, member);
                db.deleteGroupIfEmpty(groupId);
                if (listener != null) {
                    listener.onGroupMemberLeft(groupId, member);
                }
            }
            return;
        }
        if (message != null && message.startsWith("GROUP_RENAME|")) {
            String[] p = message.split("\\|", 3);
            if (p.length >= 3) {
                String groupId = p[1];
                String newName = p[2];
                db.renameGroup(groupId, newName);
                if (listener != null) {
                    listener.onGroupRenamed(groupId, newName);
                }
            }
            return;
        }
        if (message != null && message.startsWith("GROUP_ADD_MEMBER|")) {
            String[] p = message.split("\\|", 3);
            if (p.length >= 3) {
                String groupId = p[1];
                String membersCsv = p[2];
                java.util.List<String> members = java.util.Arrays.asList(membersCsv.split(","));
                db.insertGroupMembers(groupId, members);
                if (listener != null)
                    listener.onGroupMembersChanged(groupId);
            }
            return;
        }
        if (message != null && message.startsWith("GROUP_REMOVE_MEMBER|")) {
            String[] p = message.split("\\|", 3);
            if (p.length >= 3) {
                String groupId = p[1];
                String membersCsv = p[2];
                for (String m : membersCsv.split(",")) {
                    db.removeGroupMember(groupId, m);
                }
                db.deleteGroupIfEmpty(groupId);
                if (listener != null)
                    listener.onGroupMembersChanged(groupId);
            }
            return;
        }
        if (message != null && message.startsWith("CALL_REQUEST|")) {
            String[] p = message.split("\\|");
            if (p.length == 4) {
                String caller = p[1];
                String ip = p[2];
                int voicePort = Integer.parseInt(p[3]);

                // notify UI
                if (listener != null)
                    listener.onIncomingCall(caller, ip, voicePort);
                return;
            }
        }

        // signaling: CALL_REQUEST_VIDEO|caller|ip|voicePort|videoPort
        if (message != null && message.startsWith("CALL_REQUEST_VIDEO|")) {
            String[] p = message.split("\\|");
            if (p.length == 5) {
                String caller = p[1];
                String ip = p[2];
                int voicePort = Integer.parseInt(p[3]);
                int videoPort = Integer.parseInt(p[4]);

                // Lưu lại cổng video của caller để acceptVideoCall() dùng khi start VideoEngine
                pendingCallerVideoPort = videoPort;

                System.out.println("[VideoCall] incoming request from " + caller + " voicePort=" + voicePort
                        + " videoPort=" + videoPort);

                if (listener != null)
                    listener.onIncomingVideoCall(caller, ip, voicePort);
                return;
            }
        }

        if (message != null && message.startsWith("CALL_ACCEPT|")) {
            String[] p = message.split("\\|");
            if (p.length == 4) {
                String accepter = p[1];
                String ip = p[2];
                int voicePort = Integer.parseInt(p[3]);
                // other side accepted — start voice engine towards accepter
                currentCallPeer = accepter;
                inCall = true;
                getVoiceEngine().start(ip, voicePort);
                System.out
                        .println("[Call] remote accepted. starting voice to " + accepter + "@" + ip + ":" + voicePort);

                // notify UI so caller side can transition from Calling.fxml to VoiceCall UI
                if (listener != null)
                    listener.onVoiceCallStarted(accepter);
                return;
            }
        }

        if (message != null && message.startsWith("CALL_ACCEPT_VIDEO|")) {
            String[] p = message.split("\\|");
            if (p.length == 5) {
                String accepter = p[1];
                String ip = p[2];
                int voicePort = Integer.parseInt(p[3]);
                int videoPort = Integer.parseInt(p[4]);
                // other side accepted video call — start engines towards accepter
                currentCallPeer = accepter;
                inCall = true;
                getVoiceEngine().start(ip, voicePort);
                getVideoEngine().start(ip, videoPort);
                System.out.println("[VideoCall] remote accepted. starting video call to " + accepter + "@" + ip + ":"
                        + voicePort + " videoPort=" + videoPort);

                // notify UI so caller side can transition from "Đang gọi..." to VideoCallModal
                // UI
                if (listener != null)
                    listener.onVideoCallStarted(accepter);
                return;
            }
        }

        if (message != null && message.startsWith("CALL_END|")) {
            String[] p = message.split("\\|");
            if (p.length >= 2) { // Add length check for safety
                String ender = p[1];
                System.out.println("[Peer] Received CALL_END from " + ender);

                // Stop voice/video engines and clean up
                getVoiceEngine().stop();
                if (videoEngine != null) {
                    videoEngine.stop();
                }

                inCall = false;
                currentCallPeer = null;

                // Notify UI
                if (listener != null) {
                    listener.onCallEnded(ender);
                }
            }
            return; // Important: return after handling CALL_END
        }

        if (message != null && message.startsWith("CALL_REJECT|")) {
            String[] p = message.split("\\|");
            String rejecter = p[1];

            System.out.println("[Call] rejected by " + rejecter);

            inCall = false;
            currentCallPeer = null;

            if (listener != null) {
                listener.onCallRejected(rejecter);
            }
            return;
        }

        if (message != null && message.startsWith("CALL_VIDEO_ON|")) {
            String[] p = message.split("\\|", 2);
            if (p.length >= 2 && listener != null) {
                String peerName = p[1];
                listener.onRemoteVideoOn(peerName);
            }
            return;
        }

        if (message != null && message.startsWith("CALL_VIDEO_OFF|")) {
            String[] p = message.split("\\|", 2);
            if (p.length >= 2 && listener != null) {
                String peerName = p[1];
                listener.onRemoteVideoOff(peerName);
            }
            return;
        }

        // ==== GROUP VOICE CALL SIGNALING ====
        if (message != null && message.startsWith("GROUP_CALL_INVITE|")) {
            String[] p = message.split("\\|", 6);
            if (p.length >= 6 && listener != null) {
                String groupId = p[1];
                String groupName = p[2];
                String callerName = p[3];
                String callerIp = p[4];
                int callerVoicePort = Integer.parseInt(p[5]);
                listener.onIncomingGroupCall(groupId, groupName, callerName, callerIp, callerVoicePort);
            }
            return;
        }

        if (message != null && message.startsWith("GROUP_CALL_JOIN|")) {
            String[] p = message.split("\\|", 5);
            if (p.length >= 5) {
                String groupId = p[1];
                String memberName = p[2];
                String memberIp = p[3];
                int memberVoicePort = Integer.parseInt(p[4]);
                if (!memberName.equals(name) && groupVoiceEngine != null) {
                    groupVoiceEngine.addParticipant(memberIp, memberVoicePort);
                }
                if (listener != null) {
                    listener.onGroupCallMemberJoined(groupId, memberName, memberIp, memberVoicePort);
                }
            }
            return;
        }

        if (message != null && message.startsWith("GROUP_CALL_LEAVE|")) {
            String[] p = message.split("\\|", 3);
            if (p.length >= 3) {
                String groupId = p[1];
                String memberName = p[2];
                if (groupVoiceEngine != null) {
                    // Participant leave
                }
                if (listener != null) {
                    listener.onGroupCallMemberLeft(groupId, memberName);
                }
            }
            return;
        }

        // ==== GROUP VIDEO CALL SIGNALING ====
        if (message != null && message.startsWith("GROUP_VIDEO_CALL_INVITE|")) {
            String[] p = message.split("\\|", 7);
            if (p.length >= 7 && listener != null) {
                String groupId = p[1];
                String groupName = p[2];
                String callerName = p[3];
                String callerIp = p[4];
                int callerVoicePort = Integer.parseInt(p[5]);
                int callerVideoPort = Integer.parseInt(p[6]);
                listener.onIncomingGroupVideoCall(groupId, groupName, callerName, callerIp, callerVoicePort, callerVideoPort);
            }
            return;
        }

        if (message != null && message.startsWith("GROUP_VIDEO_CALL_JOIN|")) {
            String[] p = message.split("\\|", 6);
            if (p.length >= 6) {
                String groupId = p[1];
                String memberName = p[2];
                String memberIp = p[3];
                int memberVoicePort = Integer.parseInt(p[4]);
                int memberVideoPort = Integer.parseInt(p[5]);
                if (!memberName.equals(name)) {
                    if (groupVoiceEngine != null) groupVoiceEngine.addParticipant(memberIp, memberVoicePort);
                    if (groupVideoEngine != null) groupVideoEngine.addParticipant(memberIp, memberVideoPort);
                }
                if (listener != null) {
                    listener.onGroupVideoCallMemberJoined(groupId, memberName, memberIp, memberVoicePort, memberVideoPort);
                }
            }
            return;
        }

        if (message != null && message.startsWith("GROUP_VIDEO_CALL_LEAVE|")) {
            String[] p = message.split("\\|", 3);
            if (p.length >= 3) {
                String groupId = p[1];
                String memberName = p[2];
                if (listener != null) {
                    listener.onGroupVideoCallMemberLeft(groupId, memberName);
                }
            }
            return;
        }

        // ==== GROUP CHAT SIGNALING ====

        // 1) Mình nhận lời mời tham gia group
        if (message != null && message.startsWith("GROUP_INVITE|")) {
            String[] p = message.split("\\|", 5);
            if (p.length >= 5 && listener != null) {
                String groupId = p[1];
                String groupName = p[2];
                String owner = p[3];
                String membersCsv = p[4];
                List<String> members = java.util.Arrays.asList(membersCsv.split(","));

                listener.onGroupInviteReceived(groupId, groupName, owner, members);
            }
            return;
        }

        // 2) Owner nhận ACCEPT
        if (message != null && message.startsWith("GROUP_INVITE_ACCEPT|")) {
            String[] p = message.split("\\|", 3);
            if (p.length >= 3) {
                String groupId = p[1];
                String member = p[2];
                PendingGroupInvite inv = pendingGroupInvites.get(groupId);
                if (inv != null) {
                    inv.accepted.add(member);
                    maybeFinalizeGroup(inv);
                }
            }
            return;
        }

        // 3) Owner nhận REJECT
        if (message != null && message.startsWith("GROUP_INVITE_REJECT|")) {
            String[] p = message.split("\\|", 3);
            if (p.length >= 3) {
                String groupId = p[1];
                String member = p[2];
                PendingGroupInvite inv = pendingGroupInvites.get(groupId);
                if (inv != null) {
                    inv.rejected.add(member);
                    maybeFinalizeGroup(inv);
                }
            }
            return;
        }

        // 4) Group đã được tạo xong (mọi máy tạo bản copy local)
        if (message != null && message.startsWith("GROUP_CREATE|")) {
            String[] p = message.split("\\|", 5);
            if (p.length >= 5) {
                String groupId = p[1];
                String groupName = p[2];
                String owner = p[3];
                String membersCsv = p[4];
                List<String> members = java.util.Arrays.asList(membersCsv.split(","));

                db.insertGroup(groupId, groupName, owner);
                db.insertGroupMembers(groupId, members);

                if (listener != null) {
                    listener.onGroupCreated(groupId, groupName, owner, members);
                }
            }
            return;
        }

        // normal chat message
        Message msg = new Message(sender, name, message, false, null);
        msg.setTimestamp(System.currentTimeMillis()); // Set timestamp
        db.insertMessage(msg);
        if (listener != null)
            listener.onMessage(sender, message);
    }

    // Owner side: sau khi nhận đủ ACCEPT/REJECT cho một groupId, quyết định có tạo
    // group hay huỷ.
    private void maybeFinalizeGroup(PendingGroupInvite inv) {
        int totalResponses = inv.accepted.size() + inv.rejected.size();
        if (totalResponses < inv.candidates.size()) {
            return; // còn người chưa trả lời
        }

        // Bổ sung các thành viên đã đồng ý vào group đã tạo sẵn của owner
        List<String> finalMembers = new ArrayList<>(inv.accepted);
        finalMembers.add(name); // owner
        db.insertGroupMembers(inv.groupId,
                finalMembers.stream().filter(m -> !m.equals(name)).collect(Collectors.toList()));

        String membersCsv = String.join(",", finalMembers);
        String payload = "GROUP_CREATE|" + inv.groupId + "|" + inv.groupName + "|" + inv.owner + "|" + membersCsv;
        for (String m : inv.accepted) {
            sendToByName(m, payload);
        }

        if (listener != null) {
            listener.onGroupCreated(inv.groupId, inv.groupName, inv.owner, finalMembers);
        }

        System.out.println("[Group] Finalized group " + inv.groupName + " with members " + membersCsv);

        pendingGroupInvites.remove(inv.groupId);
    }

    private void onIncomingFile(String sender, String filename, String absPath, long size) {
        String key = sender + "|" + filename;
        String groupId = expectedGroupFiles.remove(key);
        if (groupId != null) {
            db.insertGroupFile(groupId, sender, filename, absPath);
            if (listener != null) {
                listener.onGroupFileReceived(groupId, sender, filename, absPath, size);
            }
            return;
        }
        Message fileMsg = new Message(sender, name, filename, true, absPath);
        fileMsg.setTimestamp(System.currentTimeMillis()); // Set timestamp
        db.insertMessage(fileMsg);
        if (listener != null) {
            listener.onFileReceived(sender, filename, absPath, size);
        }
    }

    public void rejectCall(String callerName) {
        String addr = lookup(callerName);
        if (addr != null) {
            messageHandler.sendText(addr, "CALL_REJECT|" + name);
        }
    }

    public void shutdown() throws SocketException, LineUnavailableException {
        discovery.stop();
        messageHandler.stop();
        try {
            serverSocket.close();
        } catch (IOException ignored) {
        }

        if (voiceEngine != null) {
            voiceEngine.shutdown();

            voiceEngine = null;
        }
    }

    // helper to get local IP (best-effort)
    private String getLocalAddress() {
        try {
            Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            while (nis.hasMoreElements()) {
                NetworkInterface ni = nis.nextElement();
                if (!ni.isUp() || ni.isLoopback() || ni.isVirtual())
                    continue;

                Enumeration<InetAddress> adds = ni.getInetAddresses();
                while (adds.hasMoreElements()) {
                    InetAddress a = adds.nextElement();
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
                        return a.getHostAddress();
                    }
                }
            }
            return InetAddress.getLocalHost().getHostAddress();
        } catch (Exception e) {
            return "127.0.0.1";
        }
    }

}
