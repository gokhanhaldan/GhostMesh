package com.example.ghostmesh;

public class ChatMessage {
    public static final int TYPE_SENT = 0;
    public static final int TYPE_RECEIVED = 1;
    public static final int TYPE_SYSTEM = 2;

    public String content;
    public String sender;
    public String timestamp;
    public int type;
    public int rssi;

    public ChatMessage(String content, String sender, String timestamp, int type, int rssi) {
        this.content = content;
        this.sender = sender;
        this.timestamp = timestamp;
        this.type = type;
        this.rssi = rssi;
    }
}