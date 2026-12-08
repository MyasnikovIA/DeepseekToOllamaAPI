package ru.miacomsoft.api.model;

public class Message {
    public enum Role { USER, ASSISTANT, SYSTEM }

    private final Role role;
    private final StringBuilder content;
    private final long timestamp;

    public Message(Role role, String content) {
        this.role = role;
        this.content = new StringBuilder(content);
        this.timestamp = System.currentTimeMillis();
    }

    public Role getRole() { return role; }

    public String getContent() { return content.toString(); }

    public void appendContent(String delta) { content.append(delta); }
}