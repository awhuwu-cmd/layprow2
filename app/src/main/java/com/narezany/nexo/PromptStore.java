package com.narezany.nexo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;

public final class PromptStore {
    private static File file;
    private static JSONArray items = new JSONArray();
    private static final Object LOCK = new Object();

    private PromptStore() {}

    public static void init(android.content.Context ctx) {
        synchronized (LOCK) {
            file = new File(Storage.privateDir("data"), "prompts.json");
            try {
                if (file.exists()) items = new JSONArray(Storage.readText(file));
            } catch (Exception e) {
                items = new JSONArray();
            }
        }
    }

    private static JSONArray snapshot() {
        try { return new JSONArray(items.toString()); } catch (Exception e) { return new JSONArray(); }
    }

    private static void persist() {
        try { Storage.writeText(file, items.toString(2)); } catch (Exception e) { LogBus.w("Prompts", "não consegui salvar: " + Fmt.humanError(e)); }
    }

    public static JSONArray list() {
        synchronized (LOCK) { return snapshot(); }
    }

    public static JSONArray save(String name, String text) {
        name = name == null ? "" : name.trim();
        text = text == null ? "" : text;
        if (name.isEmpty()) name = "Prompt " + Fmt.stamp();
        synchronized (LOCK) {
            String now = Fmt.iso().replace('T', ' ');
            boolean found = false;
            for (int i = 0; i < items.length(); i++) {
                JSONObject o = items.optJSONObject(i);
                if (o != null && name.equals(o.optString("name"))) {
                    try { o.put("text", text); o.put("updated", now); } catch (Exception ignored) { }
                    found = true;
                    break;
                }
            }
            if (!found) {
                try {
                    JSONObject o = new JSONObject();
                    o.put("name", name); o.put("text", text); o.put("created", now); o.put("updated", now);
                    items.put(o);
                } catch (Exception ignored) { }
            }
            persist();
            return snapshot();
        }
    }

    public static JSONArray delete(String name) {
        synchronized (LOCK) {
            for (int i = 0; i < items.length(); i++) {
                JSONObject o = items.optJSONObject(i);
                if (o != null && name.equals(o.optString("name"))) { items.remove(i); break; }
            }
            persist();
            return snapshot();
        }
    }

    public static JSONArray rename(String oldName, String newName) {
        newName = newName == null ? "" : newName.trim();
        if (newName.isEmpty()) return list();
        synchronized (LOCK) {
            boolean duplicate = false;
            for (int i = 0; i < items.length(); i++) {
                JSONObject o = items.optJSONObject(i);
                if (o != null && newName.equals(o.optString("name"))) duplicate = true;
            }
            if (duplicate) return list();
            for (int i = 0; i < items.length(); i++) {
                JSONObject o = items.optJSONObject(i);
                if (o != null && oldName.equals(o.optString("name"))) {
                    try { o.put("name", newName); o.put("updated", Fmt.iso().replace('T', ' ')); } catch (Exception ignored) { }
                    break;
                }
            }
            persist();
            return snapshot();
        }
    }
}
