package ru.miacomsoft.api.ui;

import ru.miacomsoft.api.api.AnthropicClient;
import ru.miacomsoft.api.model.Attachment;
import ru.miacomsoft.api.model.Message;
import ru.miacomsoft.api.model.Session;
import ru.miacomsoft.api.store.SessionStore;
import ru.miacomsoft.api.util.MarkdownRenderer;

import javax.swing.*;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.text.html.HTMLEditorKit;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.io.File;
import java.util.ArrayList;
import java.util.List;

public class ChatPanel extends JPanel {

    private JTextPane chatArea;
    private JTextArea inputArea;
    private JButton sendBtn;
    private JButton attachBtn;

    private JPanel attachmentsPanel; // Панель для отображения прикрепленных файлов
    private List<Attachment> pendingAttachments = new ArrayList<>();

    private AnthropicClient client;
    private final SessionStore store = SessionStore.getInstance();
    private Message currentAssistantMessage = null;

    public ChatPanel() {
        this.client = new AnthropicClient();
        setLayout(new BorderLayout());
        initUI();

        store.onActiveSessionChanged(this::renderCurrentSession);
        renderCurrentSession();
    }

    private void initUI() {
        chatArea = new JTextPane();
        chatArea.setEditable(false);
        chatArea.setContentType("text/html");
        chatArea.setEditorKit(new HTMLEditorKit());

        JScrollPane scrollPane = new JScrollPane(chatArea);
        scrollPane.setBorder(BorderFactory.createEmptyBorder());
        add(scrollPane, BorderLayout.CENTER);

        // --- Нижняя панель ---
        JPanel inputWrapper = new JPanel(new BorderLayout());
        inputWrapper.setBorder(BorderFactory.createEmptyBorder(16, 16, 16, 16));

        // Панель с прикрепленными файлами (скрыта, если пусто)
        attachmentsPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 5));
        attachmentsPanel.setVisible(false);
        inputWrapper.add(attachmentsPanel, BorderLayout.NORTH);

        // Поле ввода
        inputArea = new JTextArea(3, 20);
        inputArea.setLineWrap(true);
        inputArea.setWrapStyleWord(true);
        inputArea.setFont(new Font("SansSerif", Font.PLAIN, 15));
        inputArea.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(80, 80, 80), 1, true),
                BorderFactory.createEmptyBorder(10, 10, 10, 10)
        ));

        inputArea.addKeyListener(new java.awt.event.KeyAdapter() {
            public void keyPressed(java.awt.event.KeyEvent evt) {
                if (evt.getKeyCode() == java.awt.event.KeyEvent.VK_ENTER && !evt.isShiftDown()) {
                    evt.consume();
                    sendMessage();
                }
            }
        });

        // Кнопка прикрепления файла
        attachBtn = new JButton("📎");
        attachBtn.setFont(new Font("SansSerif", Font.PLAIN, 18));
        attachBtn.setFocusPainted(false);
        attachBtn.setContentAreaFilled(false);
        attachBtn.setToolTipText("Attach file");
        attachBtn.addActionListener(this::chooseFile);

        // Кнопка отправки
        sendBtn = new JButton("Send");
        sendBtn.setFont(new Font("SansSerif", Font.BOLD, 14));
        sendBtn.setForeground(Color.WHITE);
        sendBtn.setBackground(new Color(57, 100, 254));
        sendBtn.setFocusPainted(false);
        sendBtn.addActionListener(e -> sendMessage());

        JPanel buttonPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 5, 0));
        buttonPanel.setOpaque(false);
        buttonPanel.add(attachBtn);
        buttonPanel.add(sendBtn);

        JPanel textAreaBox = new JPanel(new BorderLayout());
        textAreaBox.add(new JScrollPane(inputArea), BorderLayout.CENTER);
        textAreaBox.add(buttonPanel, BorderLayout.EAST);

        inputWrapper.add(textAreaBox, BorderLayout.CENTER);
        add(inputWrapper, BorderLayout.SOUTH);
    }

    private void chooseFile(ActionEvent e) {
        JFileChooser chooser = new JFileChooser();
        chooser.setMultiSelectionEnabled(true);
        chooser.setFileFilter(new FileNameExtensionFilter("Images & Documents",
                "jpg", "jpeg", "png", "gif", "webp", "pdf", "txt", "md", "json", "csv"));

        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            for (File file : chooser.getSelectedFiles()) {
                String name = file.getName().toLowerCase();
                boolean isImage = name.endsWith(".jpg") || name.endsWith(".jpeg") ||
                        name.endsWith(".png") || name.endsWith(".gif") || name.endsWith(".webp");

                Attachment att = new Attachment(file, isImage);
                att.setUploading(true);
                pendingAttachments.add(att);
                updateAttachmentsUI();

                // Загружаем на сервер
                client.uploadFile(att,
                        serverId -> {
                            att.setServerId(serverId);
                            att.setUploading(false);
                            SwingUtilities.invokeLater(this::updateAttachmentsUI);
                        },
                        error -> {
                            att.setUploading(false);
                            att.setError(error.getMessage());
                            SwingUtilities.invokeLater(this::updateAttachmentsUI);
                        }
                );
            }
        }
    }

    private void updateAttachmentsUI() {
        attachmentsPanel.removeAll();
        if (pendingAttachments.isEmpty()) {
            attachmentsPanel.setVisible(false);
            return;
        }
        attachmentsPanel.setVisible(true);

        for (Attachment att : pendingAttachments) {
            JPanel chip = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 2));
            chip.setBackground(new Color(60, 60, 60));
            chip.setBorder(BorderFactory.createEmptyBorder(2, 6, 2, 6));

            String status = att.isUploading() ? "⏳ " : (att.getError() != null ? "❌ " : "📄 ");
            JLabel label = new JLabel(status + att.getFile().getName());
            label.setForeground(Color.LIGHT_GRAY);
            chip.add(label);

            // Кнопка удаления
            JButton removeBtn = new JButton("x");
            removeBtn.setMargin(new Insets(0, 2, 0, 2));
            removeBtn.setFocusPainted(false);
            removeBtn.setContentAreaFilled(false);
            removeBtn.setForeground(Color.GRAY);
            removeBtn.addActionListener(e -> {
                pendingAttachments.remove(att);
                updateAttachmentsUI();
            });
            chip.add(removeBtn);

            attachmentsPanel.add(chip);
        }
        attachmentsPanel.revalidate();
        attachmentsPanel.repaint();
    }

    private void sendMessage() {
        String text = inputArea.getText().trim();
        if (text.isEmpty() && pendingAttachments.isEmpty()) return;

        // Проверяем, загрузились ли все файлы
        boolean anyUploading = pendingAttachments.stream().anyMatch(Attachment::isUploading);
        if (anyUploading) {
            JOptionPane.showMessageDialog(this, "Please wait for files to finish uploading.");
            return;
        }

        inputArea.setText("");
        setInputEnabled(false);

        // Фильтруем только успешно загруженные файлы
        List<Attachment> toSend = new ArrayList<>();
        for (Attachment att : pendingAttachments) {
            if (att.getServerId() != null) toSend.add(att);
        }

        // Формируем отображаемый текст с учетом файлов
        StringBuilder displayText = new StringBuilder();
        for (Attachment a : toSend) {
            displayText.append(a.isImage() ? "🖼️ " : "📎 ").append(a.getFile().getName()).append("\n");
        }
        if (!text.isEmpty()) {
            if (displayText.length() > 0) displayText.append("\n");
            displayText.append(text);
        }

        Session session = store.getActiveSession();
        Message userMsg = new Message(Message.Role.USER, displayText.toString());
        session.addMessage(userMsg);

        currentAssistantMessage = new Message(Message.Role.ASSISTANT, "");
        session.addMessage(currentAssistantMessage);

        pendingAttachments.clear();
        updateAttachmentsUI();
        renderCurrentSession();

        // Отправка
        client.sendMessageStream(
                text,
                toSend,
                delta -> {
                    currentAssistantMessage.appendContent(delta);
                    SwingUtilities.invokeLater(this::renderCurrentSession);
                },
                () -> {
                    SwingUtilities.invokeLater(() -> {
                        setInputEnabled(true);
                        inputArea.requestFocus();
                        store.saveToDisk(); // Сохраняем после каждого ответа
                    });
                },
                error -> {
                    SwingUtilities.invokeLater(() -> {
                        currentAssistantMessage.appendContent("\n\n**Error:** " + error.getMessage());
                        renderCurrentSession();
                        setInputEnabled(true);
                    });
                }
        );
    }

    private void setInputEnabled(boolean enabled) {
        inputArea.setEnabled(enabled);
        sendBtn.setEnabled(enabled);
        attachBtn.setEnabled(enabled);
    }

    private void renderCurrentSession() {
        Session session = store.getActiveSession();

        if (session.getMessages().isEmpty()) {
            String emptyHtml = "<html><body style='font-family: sans-serif; padding: 20px;'>"
                    + "<h2 style='text-align: center; color: #888;'>How can I help you?</h2>"
                    + "</body></html>";
            chatArea.setText(emptyHtml);
            return;
        }

        StringBuilder html = new StringBuilder("<html><head><style>")
                .append("body { font-family: sans-serif; padding: 10px; color: #e0e0e0; background-color: #1e1e1e; }")
                .append(".user { background-color: #2b3a4a; padding: 10px; margin-bottom: 10px; border-radius: 8px; text-align: right; display: inline-block; float: right; clear: both; }")
                .append(".assistant { background-color: #2a2a2a; padding: 10px; margin-bottom: 10px; border-radius: 8px; text-align: left; display: inline-block; float: left; clear: both; }")
                .append(".sender { font-weight: bold; color: #7cb3ff; margin-bottom: 5px; font-size: 12px; }")
                .append("pre { background-color: #111; padding: 10px; border-radius: 5px; font-family: monospace; color: #a5d6ff; }")
                .append("code { font-family: monospace; background-color: #111; padding: 2px 4px; border-radius: 3px; }")
                .append("</style></head><body>");

        for (Message msg : session.getMessages()) {
            String cssClass = msg.getRole() == Message.Role.USER ? "user" : "assistant";
            String sender = msg.getRole() == Message.Role.USER ? "You" : "Assistant";

            String msgHtml = MarkdownRenderer.toHtml(msg.getContent());

            html.append("<div class='").append(cssClass).append("'>")
                    .append("<div class='sender'>").append(sender).append("</div>")
                    .append(msgHtml)
                    .append("</div>");
        }

        html.append("</body></html>");
        chatArea.setText(html.toString());
        chatArea.setCaretPosition(chatArea.getDocument().getLength());
    }
}