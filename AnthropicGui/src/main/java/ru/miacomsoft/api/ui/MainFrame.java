package ru.miacomsoft.api.ui;

import ru.miacomsoft.api.model.Session;
import ru.miacomsoft.api.store.SessionStore;

import javax.swing.*;
import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;

public class MainFrame extends JFrame {

    private JList<Session> sessionList;
    private DefaultListModel<Session> listModel;
    private ChatPanel chatPanel;
    private final SessionStore store = SessionStore.getInstance();

    public MainFrame() {
        setTitle("API usage demo - Desktop");
        setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        setSize(1200, 800);
        setLocationRelativeTo(null);

        // Сохраняем историю при закрытии
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                store.saveToDisk();
                dispose();
                System.exit(0);
            }
        });

        initUI();
    }

    private void initUI() {
        JSplitPane splitPane = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT);
        splitPane.setDividerLocation(260);
        splitPane.setDividerSize(1);
        splitPane.setBorder(null);

        splitPane.setLeftComponent(createSidebar());

        chatPanel = new ChatPanel();
        splitPane.setRightComponent(chatPanel);

        add(splitPane, BorderLayout.CENTER);
    }

    private JPanel createSidebar() {
        JPanel panel = new JPanel(new BorderLayout());
        panel.setBackground(new Color(40, 40, 40));

        // --- Верхняя часть ---
        JLabel title = new JLabel("  API usage demo");
        title.setFont(new Font("SansSerif", Font.BOLD, 18));
        title.setForeground(new Color(120, 180, 255));
        title.setBorder(BorderFactory.createEmptyBorder(16, 12, 16, 12));
        panel.add(title, BorderLayout.NORTH);

        // --- Центральная часть ---
        JButton newChatBtn = new JButton("+ New chat");
        newChatBtn.setFocusPainted(false);
        newChatBtn.setFont(new Font("SansSerif", Font.PLAIN, 14));
        newChatBtn.addActionListener(e -> store.createNewSession());

        JPanel btnWrapper = new JPanel(new BorderLayout());
        btnWrapper.setOpaque(false);
        btnWrapper.setBorder(BorderFactory.createEmptyBorder(0, 12, 16, 12));
        btnWrapper.add(newChatBtn, BorderLayout.CENTER);

        listModel = new DefaultListModel<>();
        for (Session s : store.getSessions()) listModel.addElement(s);

        sessionList = new JList<>(listModel);
        sessionList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        sessionList.setFont(new Font("SansSerif", Font.PLAIN, 14));
        sessionList.setBackground(new Color(40, 40, 40));
        sessionList.setForeground(Color.WHITE);
        sessionList.setSelectionBackground(new Color(60, 80, 110));
        sessionList.setSelectedValue(store.getActiveSession(), true);

        sessionList.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                Session selected = sessionList.getSelectedValue();
                if (selected != null) store.selectSession(selected);
            }
        });

        JScrollPane listScroll = new JScrollPane(sessionList);
        listScroll.setBorder(BorderFactory.createEmptyBorder());
        listScroll.setOpaque(false);
        listScroll.getViewport().setOpaque(false);

        JPanel centerPanel = new JPanel(new BorderLayout());
        centerPanel.setOpaque(false);
        centerPanel.add(btnWrapper, BorderLayout.NORTH);
        centerPanel.add(listScroll, BorderLayout.CENTER);

        panel.add(centerPanel, BorderLayout.CENTER);

        // --- Нижняя часть (Настройки) ---
        JButton settingsBtn = new JButton("⚙ Settings");
        settingsBtn.setFocusPainted(false);
        settingsBtn.setFont(new Font("SansSerif", Font.PLAIN, 14));
        settingsBtn.setForeground(Color.LIGHT_GRAY);
        settingsBtn.setContentAreaFilled(false);
        settingsBtn.setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));
        settingsBtn.addActionListener(e -> {
            new SettingsDialog(this).setVisible(true);
        });

        JPanel bottomPanel = new JPanel(new BorderLayout());
        bottomPanel.setOpaque(false);
        bottomPanel.add(settingsBtn, BorderLayout.WEST);
        panel.add(bottomPanel, BorderLayout.SOUTH);

        // --- Подписки ---
        store.onSessionListChanged(() -> {
            SwingUtilities.invokeLater(() -> {
                listModel.clear();
                for (Session s : store.getSessions()) listModel.addElement(s);
                sessionList.setSelectedValue(store.getActiveSession(), true);
            });
        });

        return panel;
    }
}