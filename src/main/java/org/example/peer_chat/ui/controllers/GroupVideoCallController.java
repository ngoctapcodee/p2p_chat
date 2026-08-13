package org.example.peer_chat.ui.controllers;

import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.fxml.FXML;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.util.Duration;
import org.example.peer_chat.GroupVideoEngine;
import org.example.peer_chat.GroupVoiceEngine;
import org.example.peer_chat.PeerHandle;
import org.kordamp.ikonli.javafx.FontIcon;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class GroupVideoCallController {

    @FXML
    private Label groupNameLabel;
    @FXML
    private Label timerLabel;
    @FXML
    private FlowPane videoGridPane;
    @FXML
    private Button micButton;
    @FXML
    private FontIcon micIcon;
    @FXML
    private Button camButton;
    @FXML
    private FontIcon camIcon;
    @FXML
    private Button speakerButton;
    @FXML
    private FontIcon speakerIcon;
    @FXML
    private Button leaveButton;

    private PeerHandle peer;
    private String groupId;
    private Stage stage;

    private final Map<String, ImageView> participantVideoViews = new ConcurrentHashMap<>();
    private Timeline timerTimeline;
    private int elapsedSeconds = 0;

    private static GroupVideoCallController activeInstance;

    public static GroupVideoCallController getActiveInstance() {
        return activeInstance;
    }

    public void init(PeerHandle peer, String groupId, String groupName, Stage stage) {
        this.peer = peer;
        this.groupId = groupId;
        this.stage = stage;
        activeInstance = this;

        groupNameLabel.setText(groupName);

        // Add self video tile
        getOrCreateVideoTile(peer.getName() + " (Bạn)");

        // Set frame listener on VideoEngine
        if (peer.getGroupVideoEngine() != null) {
            peer.getGroupVideoEngine().setFrameListener(this::onFrameReceived);
        }

        startTimer();

        if (stage != null) {
            stage.setOnCloseRequest(e -> onLeaveCall());
        }
    }

    private void onFrameReceived(String senderName, Image frame) {
        Platform.runLater(() -> {
            ImageView iv = getOrCreateVideoTile(senderName);
            if (iv != null) {
                iv.setImage(frame);
            }
        });
    }

    private ImageView getOrCreateVideoTile(String username) {
        if (participantVideoViews.containsKey(username)) {
            return participantVideoViews.get(username);
        }

        VBox card = new VBox(6);
        card.setAlignment(Pos.CENTER);
        card.setStyle("-fx-background-color: #1e293b; -fx-background-radius: 12px; -fx-padding: 8px;");

        ImageView imageView = new ImageView();
        imageView.setFitWidth(300);
        imageView.setFitHeight(225);
        imageView.setPreserveRatio(true);
        imageView.setStyle("-fx-background-color: #0f172a; -fx-background-radius: 8px;");

        Label nameLabel = new Label(username);
        nameLabel.setStyle("-fx-text-fill: white; -fx-font-size: 13px; -fx-font-weight: 600;");

        card.getChildren().addAll(imageView, nameLabel);
        videoGridPane.getChildren().add(card);

        participantVideoViews.put(username, imageView);
        return imageView;
    }

    public void removeMember(String memberName) {
        Platform.runLater(() -> {
            participantVideoViews.remove(memberName);
            videoGridPane.getChildren().removeIf(node -> {
                if (node instanceof VBox card) {
                    for (var child : card.getChildren()) {
                        if (child instanceof Label lbl && lbl.getText().equals(memberName)) {
                            return true;
                        }
                    }
                }
                return false;
            });
        });
    }

    @FXML
    private void onToggleMic() {
        if (peer == null) return;
        GroupVoiceEngine engine = peer.getGroupVoiceEngine();
        boolean newMute = !engine.isMicMuted();
        engine.setMicMuted(newMute);

        if (newMute) {
            micIcon.setIconLiteral("fas-microphone-slash");
            micButton.setStyle("-fx-background-color: #64748b; -fx-background-radius: 50%; -fx-min-width: 48px; -fx-min-height: 48px; -fx-cursor: hand;");
        } else {
            micIcon.setIconLiteral("fas-microphone");
            micButton.setStyle("-fx-background-color: #3b82f6; -fx-background-radius: 50%; -fx-min-width: 48px; -fx-min-height: 48px; -fx-cursor: hand;");
        }
    }

    @FXML
    private void onToggleCam() {
        if (peer == null) return;
        GroupVideoEngine engine = peer.getGroupVideoEngine();
        boolean newCamState = !engine.isCameraEnabled();
        engine.setCameraEnabled(newCamState);

        if (!newCamState) {
            camIcon.setIconLiteral("fas-video-slash");
            camButton.setStyle("-fx-background-color: #64748b; -fx-background-radius: 50%; -fx-min-width: 48px; -fx-min-height: 48px; -fx-cursor: hand;");
        } else {
            camIcon.setIconLiteral("fas-video");
            camButton.setStyle("-fx-background-color: #3b82f6; -fx-background-radius: 50%; -fx-min-width: 48px; -fx-min-height: 48px; -fx-cursor: hand;");
        }
    }

    @FXML
    private void onToggleSpeaker() {
        if (peer == null) return;
        GroupVoiceEngine engine = peer.getGroupVoiceEngine();
        boolean newMute = !engine.isSpeakerMuted();
        engine.setSpeakerMuted(newMute);

        if (newMute) {
            speakerIcon.setIconLiteral("fas-volume-mute");
            speakerButton.setStyle("-fx-background-color: #64748b; -fx-background-radius: 50%; -fx-min-width: 48px; -fx-min-height: 48px; -fx-cursor: hand;");
        } else {
            speakerIcon.setIconLiteral("fas-volume-up");
            speakerButton.setStyle("-fx-background-color: #3b82f6; -fx-background-radius: 50%; -fx-min-width: 48px; -fx-min-height: 48px; -fx-cursor: hand;");
        }
    }

    @FXML
    private void onLeaveCall() {
        stopTimer();
        if (peer != null && groupId != null) {
            peer.leaveGroupVideoCall(groupId);
        }
        if (stage != null) {
            stage.close();
        }
        if (activeInstance == this) {
            activeInstance = null;
        }
    }

    private void startTimer() {
        elapsedSeconds = 0;
        timerTimeline = new Timeline(new KeyFrame(Duration.seconds(1), e -> {
            elapsedSeconds++;
            int m = elapsedSeconds / 60;
            int s = elapsedSeconds % 60;
            timerLabel.setText(String.format("%02d:%02d", m, s));
        }));
        timerTimeline.setCycleCount(Timeline.INDEFINITE);
        timerTimeline.play();
    }

    private void stopTimer() {
        if (timerTimeline != null) {
            timerTimeline.stop();
        }
    }
}
