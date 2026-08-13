package org.example.peer_chat;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.SourceDataLine;
import javax.sound.sampled.TargetDataLine;

public class GroupVoiceEngine {
    private final int localPort;
    private DatagramSocket socket;
    private TargetDataLine mic;
    private SourceDataLine speaker;
    private volatile boolean running = false;
    private volatile boolean micMuted = false;
    private volatile boolean speakerMuted = false;

    private final Set<InetSocketAddress> targets = ConcurrentHashMap.newKeySet();

    public GroupVoiceEngine(int localPort) throws LineUnavailableException, SocketException {
        this.localPort = localPort;
        socket = new DatagramSocket(localPort);
        AudioFormat fmt = new AudioFormat(16000.0f, 16, 1, true, false);
        DataLine.Info micInfo = new DataLine.Info(TargetDataLine.class, fmt);
        DataLine.Info spkInfo = new DataLine.Info(SourceDataLine.class, fmt);
        mic = (TargetDataLine) AudioSystem.getLine(micInfo);
        mic.open(fmt);
        speaker = (SourceDataLine) AudioSystem.getLine(spkInfo);
        speaker.open(fmt);
    }

    public int getLocalPort() {
        return localPort;
    }

    public void addParticipant(String ip, int port) {
        try {
            InetAddress addr = InetAddress.getByName(ip);
            targets.add(new InetSocketAddress(addr, port));
            System.out.println("[GroupVoiceEngine] Added participant: " + ip + ":" + port);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public void removeParticipant(String ip, int port) {
        try {
            InetAddress addr = InetAddress.getByName(ip);
            targets.remove(new InetSocketAddress(addr, port));
            System.out.println("[GroupVoiceEngine] Removed participant: " + ip + ":" + port);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public void clearParticipants() {
        targets.clear();
    }

    public void setMicMuted(boolean muted) {
        this.micMuted = muted;
    }

    public boolean isMicMuted() {
        return micMuted;
    }

    public void setSpeakerMuted(boolean muted) {
        this.speakerMuted = muted;
    }

    public boolean isSpeakerMuted() {
        return speakerMuted;
    }

    public synchronized void start() {
        if (running) {
            stop();
        }

        if (socket == null || socket.isClosed()) {
            try {
                socket = new DatagramSocket(localPort);
            } catch (SocketException e) {
                e.printStackTrace();
                return;
            }
        }

        try {
            AudioFormat fmt = new AudioFormat(16000.0f, 16, 1, true, false);
            if (mic == null || !mic.isOpen()) {
                DataLine.Info micInfo = new DataLine.Info(TargetDataLine.class, fmt);
                mic = (TargetDataLine) AudioSystem.getLine(micInfo);
                mic.open(fmt);
            }
            if (speaker == null || !speaker.isOpen()) {
                DataLine.Info spkInfo = new DataLine.Info(SourceDataLine.class, fmt);
                speaker = (SourceDataLine) AudioSystem.getLine(spkInfo);
                speaker.open(fmt);
            }
        } catch (LineUnavailableException e) {
            e.printStackTrace();
            return;
        }

        running = true;
        mic.start();
        speaker.start();

        // Sender thread: phát âm thanh từ micro tới tất cả các target trong group
        new Thread(() -> {
            byte[] buf = new byte[2048];
            try {
                while (running) {
                    int r = mic.read(buf, 0, buf.length);
                    if (r > 0 && !micMuted && !targets.isEmpty()) {
                        for (InetSocketAddress target : targets) {
                            try {
                                DatagramPacket p = new DatagramPacket(buf, r, target.getAddress(), target.getPort());
                                socket.send(p);
                            } catch (Exception ignored) {
                            }
                        }
                    }
                }
            } catch (Exception e) {
                if (running) e.printStackTrace();
            }
        }, "group-voice-send").start();

        // Receiver thread: nhận âm thanh từ bất kỳ máy nào và phát ra loa
        new Thread(() -> {
            byte[] buf = new byte[2048];
            DatagramPacket p = new DatagramPacket(buf, buf.length);
            try {
                while (running) {
                    socket.receive(p);
                    if (!speakerMuted) {
                        speaker.write(p.getData(), 0, p.getLength());
                    }
                }
            } catch (Exception e) {
                if (running) {
                    // Socket closed or error
                }
            }
        }, "group-voice-recv").start();
    }

    public synchronized void stop() {
        running = false;

        if (mic != null) {
            try {
                mic.stop();
                mic.close();
            } catch (Exception ignored) {}
        }
        if (speaker != null) {
            try {
                speaker.stop();
                speaker.close();
            } catch (Exception ignored) {}
        }
        if (socket != null && !socket.isClosed()) {
            socket.close();
        }
        targets.clear();
        System.out.println("[GroupVoiceEngine] Stopped");
    }
}
