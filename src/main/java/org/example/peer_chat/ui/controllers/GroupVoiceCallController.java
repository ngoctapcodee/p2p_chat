package org.example.peer_chat.ui.controllers;

import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.fxml.FXML;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.layout.HBox;
import javafx.stage.Stage;
import javafx.util.Duration;
import org.example.peer_chat.GroupVoiceEngine;
import org.example.peer_chat.PeerHandle;
import org.kordamp.ikonli.javafx.FontIcon;

public class GroupVoiceCallController {

    @FXML
    private Label groupNameLabel;
    @FXML
    private Label timerLabel;
    @FXML
    private ListView<String> membersListView;
    @FXML
    private Button micButton;
    @FXML
    private FontIcon micIcon;
    @FXML
    private Button speakerButton;
    @FXML
    private FontIcon speakerIcon;
    @FXML
    private Button leaveButton;

    private PeerHandle peer;
    private String groupId;
    private Stage stage;

    private final ObservableList<String> activeMembers = FXCollections.observableArrayList();
    private Timeline timerTimeline;
    private int elapsedSeconds = 0;

    private static GroupVoiceCallController activeInstance;

    public static GroupVoiceCallController getActiveInstance() {
        return activeInstance;
    }

    public void init(PeerHandle peer, String groupId, String groupName, Stage stage) {
        this.peer = peer;
        this.groupId = groupId;
        this.stage = stage;
        activeInstance = this;

        groupNameLabel.setText(groupName);
        activeMembers.setAll(peer.getName() + " (Bạn)");

        membersListView.setItems(activeMembers);
        membersListView.setCellFactory(lv -> new ListCell<String>() {
            private final HBox row = new HBox(10);
            private final FontIcon userIcon = new FontIcon("fas-user-circle");
            private final Label nameLbl = new Label();

            {
                row.setAlignment(Pos.CENTER_LEFT);
                userIcon.setIconSize(20);
                userIcon.setIconColor(javafx.scene.paint.Color.web("#38bdf8"));
                nameLbl.setStyle("-fx-text-fill: white; -fx-font-size: 14px;");
                row.getChildren().addAll(userIcon, nameLbl);
            }

            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setGraphic(null);
                } else {
                    nameLbl.setText(item);
                    setGraphic(row);
                }
            }
        });

        startTimer();

        if (stage != null) {
            stage.setOnCloseRequest(e -> onLeaveCall());
        }
    }

    public void addMember(String memberName) {
        Platform.runLater(() -> {
            if (!activeMembers.contains(memberName)) {
                activeMembers.add(memberName);
            }
        });
    }

    public void removeMember(String memberName) {
        Platform.runLater(() -> {
            activeMembers.remove(memberName);
            activeMembers.remove(memberName + " (Bạn)");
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
            peer.leaveGroupVoiceCall(groupId);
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
