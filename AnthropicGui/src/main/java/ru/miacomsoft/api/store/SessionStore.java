package ru.miacomsoft.api.store;

import org.json.JSONArray;
import org.json.JSONObject;
import ru.miacomsoft.api.model.Message;
import ru.miacomsoft.api.model.Session;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

public class SessionStore {
    private static SessionStore instance;
    private static final Path SESSIONS_PATH = Paths.get("sessions.json");

    private final List<Session> sessions = new ArrayList<>();
    private Session activeSession;

    private final List<Runnable> sessionListListeners = new ArrayList<>();
    private final List<Runnable> activeSessionListeners = new ArrayList<>();

    private SessionStore() {
        if (!loadFromDisk()) {
            // Если файла нет, создаем первую сессию
            activeSession = new Session();
            sessions.add(activeSession);
        }
    }

    public static synchronized SessionStore getInstance() {
        if (instance == null) {
            instance = new SessionStore();
        }
        return instance;
    }

    public List<Session> getSessions() { return sessions; }
    public Session getActiveSession() { return activeSession; }

    public void createNewSession() {
        Session session = new Session();
        sessions.add(0, session);
        activeSession = session;
        notifySessionList();
        notifyActiveSession();
        saveToDisk();
    }

    public void selectSession(Session session) {
        if (activeSession != session) {
            activeSession = session;
            notifyActiveSession();
        }
    }

    public void onSessionListChanged(Runnable listener) { sessionListListeners.add(listener); }
    public void onActiveSessionChanged(Runnable listener) { activeSessionListeners.add(listener); }

    private void notifySessionList() {
        for (Runnable l : sessionListListeners) l.run();
    }

    private void notifyActiveSession() {
        for (Runnable l : activeSessionListeners) l.run();
    }

    // ============================================================
    //  Сохранение и загрузка на диск
    // ============================================================

    public void saveToDisk() {
        try {
            JSONArray arr = new JSONArray();
            for (Session s : sessions) {
                JSONObject sessionObj = new JSONObject();
                sessionObj.put("id", s.getId());
                sessionObj.put("title", s.getTitle());

                JSONArray msgs = new JSONArray();
                for (Message m : s.getMessages()) {
                    msgs.put(new JSONObject()
                            .put("role", m.getRole().name())
                            .put("content", m.getContent()));
                }
                sessionObj.put("messages", msgs);
                arr.put(sessionObj);
            }
            Files.writeString(SESSIONS_PATH, arr.toString(2), StandardCharsets.UTF_8);
        } catch (Exception e) {
            System.err.println("Ошибка сохранения сессий: " + e.getMessage());
        }
    }

    private boolean loadFromDisk() {
        if (!Files.exists(SESSIONS_PATH)) return false;
        try {
            String raw = Files.readString(SESSIONS_PATH, StandardCharsets.UTF_8);
            JSONArray arr = new JSONArray(raw);
            if (arr.isEmpty()) return false;

            for (int i = 0; i < arr.length(); i++) {
                JSONObject obj = arr.getJSONObject(i);
                Session s = new Session();
                // В реальном приложении ID сессии тоже нужно восстанавливать

                JSONArray msgs = obj.optJSONArray("messages");
                if (msgs != null) {
                    for (int j = 0; j < msgs.length(); j++) {
                        JSONObject m = msgs.getJSONObject(j);
                        Message.Role role = Message.Role.valueOf(m.getString("role"));
                        s.addMessage(new Message(role, m.getString("content")));
                    }
                }
                sessions.add(s);
            }
            if (!sessions.isEmpty()) {
                activeSession = sessions.get(0);
            }
            return true;
        } catch (Exception e) {
            System.err.println("Ошибка загрузки сессий: " + e.getMessage());
            return false;
        }
    }
}