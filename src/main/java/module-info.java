module org.example.peer_chat {
    requires javafx.controls;
    requires javafx.fxml;
    requires javafx.media;
    requires javafx.graphics;
    requires javafx.swing;

    requires org.controlsfx.controls;
    requires com.dlsc.formsfx;
    requires org.kordamp.bootstrapfx.core;

    requires org.kordamp.ikonli.javafx;
    requires org.kordamp.ikonli.fontawesome5;

    requires java.sql;
    requires java.desktop;
    requires java.net.http;

    requires testfx.core;

    requires webcam.capture;
    requires org.json;

    opens org.example.peer_chat to javafx.fxml, testfx.core;
    opens org.example.peer_chat.ui.controllers to javafx.fxml, webcam.capture;

    exports org.example.peer_chat;
}
