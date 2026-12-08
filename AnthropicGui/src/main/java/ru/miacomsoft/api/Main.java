package ru.miacomsoft.api;

// import com.formdev.flatlaf.FlatDarkLaf;
import ru.miacomsoft.api.ui.MainFrame;

import javax.swing.*;

public class Main {
    public static void main(String[] args) {
        // 1. Загружаем настройки из app_config.json
        AppConfig.getInstance().load();

        // 2. Устанавливаем современную тему
        // FlatDarkLaf.setup();

        // 3. Запуск GUI в потоке событий Swing
        SwingUtilities.invokeLater(() -> {
            MainFrame frame = new MainFrame();
            frame.setVisible(true);
        });
    }
}