package ru.miacomsoft.api.model;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class Session {
    private final String id;
    private String title;
    private final List<Message> messages;
    private final long createdAt;

    public Session() {
        this.id = UUID.randomUUID().toString();
        this.title = "New chat";
        this.messages = new ArrayList<>();
        this.createdAt = System.currentTimeMillis();
    }

    public String getId() { return id; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public List<Message> getMessages() { return messages; }
    public long getCreatedAt() { return createdAt; }

    public void addMessage(Message message) {
        messages.add(message);

        // Автоматически генерируем заголовок из первого сообщения пользователя
        if (title.equals("New chat") && message.getRole() == Message.Role.USER) {
            String content = message.getContent();
            if (content.length() > 30) {
                title = content.substring(0, 30) + "...";
            } else {
                title = content;
            }
        }
    }

    @Override
    public String toString() {
        return title; // Отображается в JList
    }
}