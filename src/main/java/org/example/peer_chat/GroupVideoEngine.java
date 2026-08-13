package org.example.peer_chat;

import com.github.sarxos.webcam.Webcam;
import com.github.sarxos.webcam.WebcamResolution;
import javafx.application.Platform;
import javafx.embed.swing.SwingFXUtils;
import javafx.scene.image.Image;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

public class GroupVideoEngine {
    private final int localPort;
    private final String localUsername;
    private DatagramSocket socket;
    private Webcam webcam;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile boolean cameraEnabled = true;

    private final Set<InetSocketAddress> targets = ConcurrentHashMap.newKeySet();

    public interface GroupFrameListener {
        void onFrameReceived(String senderName, Image frame);
    }

    private volatile GroupFrameListener frameListener;

    public GroupVideoEngine(String localUsername, int localPort) {
        this.localUsername = localUsername;
        this.localPort = localPort;
    }

    public int getLocalPort() {
        return localPort;
    }

    public void setFrameListener(GroupFrameListener listener) {
        this.frameListener = listener;
    }

    public void addParticipant(String ip, int port) {
        try {
            InetAddress addr = InetAddress.getByName(ip);
            targets.add(new InetSocketAddress(addr, port));
            System.out.println("[GroupVideoEngine] Added video participant: " + ip + ":" + port);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public void removeParticipant(String ip, int port) {
        try {
            InetAddress addr = InetAddress.getByName(ip);
            targets.remove(new InetSocketAddress(addr, port));
            System.out.println("[GroupVideoEngine] Removed video participant: " + ip + ":" + port);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public void clearParticipants() {
        targets.clear();
    }

    public void setCameraEnabled(boolean enabled) {
        this.cameraEnabled = enabled;
    }

    public boolean isCameraEnabled() {
        return cameraEnabled;
    }

    public synchronized void start() throws SocketException {
        if (running.get()) return;

        if (socket == null || socket.isClosed()) {
            socket = new DatagramSocket(localPort);
            socket.setReuseAddress(true);
        }

        running.set(true);

        // Webcam Capture & Send Thread
        Thread sendThread = new Thread(this::webcamSendLoop, "group-video-send-" + localPort);
        sendThread.setDaemon(true);
        sendThread.start();

        // Frame Receive Thread
        Thread recvThread = new Thread(this::receiveLoop, "group-video-recv-" + localPort);
        recvThread.setDaemon(true);
        recvThread.start();

        System.out.println("[GroupVideoEngine] Started on port " + localPort);
    }

    private void webcamSendLoop() {
        try {
            webcam = Webcam.getDefault();
            if (webcam != null) {
                webcam.setViewSize(WebcamResolution.QVGA.getSize()); // 320x240 for P2P performance
                if (!webcam.isOpen()) {
                    webcam.open();
                }
            }
        } catch (Exception e) {
            System.err.println("[GroupVideoEngine] Webcam init error: " + e.getMessage());
        }

        while (running.get()) {
            try {
                if (webcam != null && webcam.isOpen() && cameraEnabled) {
                    BufferedImage img = webcam.getImage();
                    if (img != null) {
                        // Deliver local frame to UI listener for self-preview
                        if (frameListener != null) {
                            Image fxImg = SwingFXUtils.toFXImage(img, null);
                            Platform.runLater(() -> {
                                if (frameListener != null) {
                                    frameListener.onFrameReceived(localUsername, fxImg);
                                }
                            });
                        }

                        // Encode frame into byte payload: [senderNameLen(int)][senderNameBytes][jpegBytes]
                        ByteArrayOutputStream baos = new ByteArrayOutputStream();
                        DataOutputStream dos = new DataOutputStream(baos);
                        byte[] nameBytes = localUsername.getBytes(StandardCharsets.UTF_8);
                        dos.writeInt(nameBytes.length);
                        dos.write(nameBytes);

                        ImageIO.write(img, "JPG", dos);
                        dos.flush();
                        byte[] payload = baos.toByteArray();

                        if (!targets.isEmpty() && socket != null && !socket.isClosed()) {
                            for (InetSocketAddress target : targets) {
                                try {
                                    DatagramPacket packet = new DatagramPacket(payload, payload.length, target.getAddress(), target.getPort());
                                    socket.send(packet);
                                } catch (Exception ignored) {
                                }
                            }
                        }
                    }
                }
                Thread.sleep(66); // ~15 FPS
            } catch (Exception e) {
                if (!running.get()) break;
            }
        }
    }

    private void receiveLoop() {
        byte[] buffer = new byte[65535];
        while (running.get()) {
            try {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                socket.receive(packet);

                ByteArrayInputStream bais = new ByteArrayInputStream(packet.getData(), 0, packet.getLength());
                DataInputStream dis = new DataInputStream(bais);

                int nameLen = dis.readInt();
                if (nameLen > 0 && nameLen < 256) {
                    byte[] nameBytes = new byte[nameLen];
                    dis.readFully(nameBytes);
                    String senderName = new String(nameBytes, StandardCharsets.UTF_8);

                    BufferedImage img = ImageIO.read(dis);
                    if (img != null && frameListener != null) {
                        Image fxImg = SwingFXUtils.toFXImage(img, null);
                        Platform.runLater(() -> {
                            if (frameListener != null) {
                                frameListener.onFrameReceived(senderName, fxImg);
                            }
                        });
                    }
                }
            } catch (Exception e) {
                if (!running.get()) break;
            }
        }
    }

    public synchronized void stop() {
        running.set(false);
        if (webcam != null && webcam.isOpen()) {
            try {
                webcam.close();
            } catch (Exception ignored) {}
        }
        if (socket != null && !socket.isClosed()) {
            socket.close();
        }
        targets.clear();
        System.out.println("[GroupVideoEngine] Stopped");
    }
}
