package ru.miacomsoft.api.ui;

import ru.miacomsoft.api.AppConfig;

import javax.swing.*;
import java.awt.*;

public class SettingsDialog extends JDialog {

    public SettingsDialog(Frame owner) {
        super(owner, "Settings", true);
        setSize(500, 450);
        setLocationRelativeTo(owner);

        AppConfig cfg = AppConfig.getInstance();

        JPanel panel = new JPanel(new GridBagLayout());
        panel.setBorder(BorderFactory.createEmptyBorder(20, 20, 20, 20));
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.fill = GridBagConstraints.HORIZONTAL;
        gbc.insets = new Insets(5, 5, 5, 5);

        // API URL
        gbc.gridx = 0; gbc.gridy = 0; gbc.weightx = 0;
        panel.add(new JLabel("API URL:"), gbc);
        gbc.gridx = 1; gbc.weightx = 1;
        JTextField apiOriginField = new JTextField(cfg.getApiOrigin());
        panel.add(apiOriginField, gbc);

        // API Key
        gbc.gridx = 0; gbc.gridy = 1; gbc.weightx = 0;
        panel.add(new JLabel("API Key:"), gbc);
        gbc.gridx = 1; gbc.weightx = 1;
        JPasswordField apiKeyField = new JPasswordField(cfg.getApiKey());
        panel.add(apiKeyField, gbc);

        // Model
        gbc.gridx = 0; gbc.gridy = 2; gbc.weightx = 0;
        panel.add(new JLabel("Model:"), gbc);
        gbc.gridx = 1; gbc.weightx = 1;
        JTextField modelField = new JTextField(cfg.getModel());
        panel.add(modelField, gbc);

        // Temperature
        gbc.gridx = 0; gbc.gridy = 3; gbc.weightx = 0;
        panel.add(new JLabel("Temperature:"), gbc);
        gbc.gridx = 1; gbc.weightx = 1;
        JSpinner tempSpinner = new JSpinner(new SpinnerNumberModel(cfg.getTemperature(), 0.0, 2.0, 0.1));
        panel.add(tempSpinner, gbc);

        // System Prompt
        gbc.gridx = 0; gbc.gridy = 4; gbc.weightx = 0; gbc.anchor = GridBagConstraints.NORTHWEST;
        panel.add(new JLabel("System Prompt:"), gbc);
        gbc.gridx = 1; gbc.weightx = 1; gbc.fill = GridBagConstraints.BOTH; gbc.weighty = 1;
        JTextArea promptArea = new JTextArea(cfg.getSystemPrompt());
        promptArea.setLineWrap(true);
        promptArea.setWrapStyleWord(true);
        panel.add(new JScrollPane(promptArea), gbc);

        // Кнопки
        JPanel btnPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        JButton saveBtn = new JButton("Save");
        JButton cancelBtn = new JButton("Cancel");

        saveBtn.addActionListener(e -> {
            cfg.setApiOrigin(apiOriginField.getText().trim());
            cfg.setApiKey(new String(apiKeyField.getPassword()).trim());
            cfg.setModel(modelField.getText().trim());
            cfg.setTemperature(((Number) tempSpinner.getValue()).doubleValue());
            cfg.setSystemPrompt(promptArea.getText().trim());
            cfg.save();
            dispose();
        });

        cancelBtn.addActionListener(e -> dispose());

        btnPanel.add(cancelBtn);
        btnPanel.add(saveBtn);

        add(panel, BorderLayout.CENTER);
        add(btnPanel, BorderLayout.SOUTH);
    }
}