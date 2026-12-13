package com.handmade.vault;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

import javax.crypto.SecretKey;

/**
 * 整个库就是一个加密字符串存在 SharedPreferences 里：
 *   {"v":1,"iter":150000,"salt":"…","iv":"…","ct":"…"}
 * ct 解开才是条目数组。salt 只在建库和改主密码时换，iv 每次保存都换。
 */
public class VaultStore {

    public static class Entry {
        public long id;
        public String name = "";
        public String acct = "";
        public String pwd = "";
        public String note = "";

        Entry copy() {
            Entry e = new Entry();
            e.id = id;
            e.name = name;
            e.acct = acct;
            e.pwd = pwd;
            e.note = note;
            return e;
        }
    }

    private static final String PREF = "vault";
    private static final String KEY_BLOB = "blob";

    private final SharedPreferences sp;
    private final List<Entry> items = new ArrayList<>();

    private SecretKey key;
    private byte[] salt;
    private int iterations = Crypto.ITER;
    private boolean unlocked;

    public VaultStore(Context ctx) {
        sp = ctx.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
        reloadMeta();
    }

    public boolean exists() {
        return sp.contains(KEY_BLOB);
    }

    public boolean isUnlocked() {
        return unlocked;
    }

    public int iterations() {
        return iterations;
    }

    /** 只读 salt / 迭代次数，不解密 */
    private void reloadMeta() {
        try {
            String raw = sp.getString(KEY_BLOB, null);
            if (raw == null) return;
            JSONObject o = new JSONObject(raw);
            salt = Crypto.unb64(o.getString("salt"));
            iterations = o.optInt("iter", Crypto.ITER);
        } catch (Exception ignored) {
        }
    }

    // ---------------- 建库 / 解锁 / 保存 ----------------

    public void create(String password) throws Exception {
        salt = Crypto.random(16);
        iterations = Crypto.ITER;
        key = Crypto.derive(password, salt, iterations);
        items.clear();
        unlocked = true;
        save();
    }

    /** 解开成功返回 true；主密码不对返回 false */
    public boolean unlock(String password) {
        try {
            reloadMeta();
            JSONObject o = new JSONObject(sp.getString(KEY_BLOB, "{}"));
            byte[] iv = Crypto.unb64(o.getString("iv"));
            SecretKey k = Crypto.derive(password, salt, iterations);
            String plain = Crypto.decrypt(k, o.getString("ct"), iv);
            List<Entry> parsed = parseItems(new JSONArray(plain));
            items.clear();
            items.addAll(parsed);
            key = k;
            unlocked = true;
            return true;
        } catch (Exception e) {
            key = null;
            unlocked = false;
            items.clear();
            return false;
        }
    }

    public void lock() {
        key = null;
        unlocked = false;
        items.clear();
    }

    public void save() throws Exception {
        if (!unlocked || key == null) return;
        JSONArray arr = new JSONArray();
        for (Entry e : items) {
            JSONObject o = new JSONObject();
            o.put("id", e.id);
            o.put("name", e.name);
            o.put("acct", e.acct);
            o.put("pwd", e.pwd);
            o.put("note", e.note);
            arr.put(o);
        }
        byte[] iv = Crypto.random(12);
        String ct = Crypto.encrypt(key, arr.toString(), iv);
        JSONObject blob = new JSONObject();
        blob.put("v", 1);
        blob.put("iter", iterations);
        blob.put("salt", Crypto.b64(salt));
        blob.put("iv", Crypto.b64(iv));
        blob.put("ct", ct);
        sp.edit().putString(KEY_BLOB, blob.toString()).apply();
    }

    /** 改主密码：换盐、重新派生，再用新密钥把现在的数据重加密一遍 */
    public void changePassword(String newPassword) throws Exception {
        if (!unlocked) throw new IllegalStateException("还没解锁");
        salt = Crypto.random(16);
        iterations = Crypto.ITER;
        key = Crypto.derive(newPassword, salt, iterations);
        save();
    }

    // ---------------- 条目 ----------------

    public List<Entry> items() {
        return items;
    }

    public List<Entry> search(String q) {
        if (q == null || q.trim().isEmpty()) return new ArrayList<>(items);
        String k = q.trim().toLowerCase();
        List<Entry> out = new ArrayList<>();
        for (Entry e : items) {
            if ((e.name != null && e.name.toLowerCase().contains(k))
                    || (e.acct != null && e.acct.toLowerCase().contains(k))
                    || (e.note != null && e.note.toLowerCase().contains(k))) {
                out.add(e);
            }
        }
        return out;
    }

    public void sortByName() {
        Collections.sort(items, new Comparator<Entry>() {
            @Override
            public int compare(Entry a, Entry b) {
                String x = a.name == null ? "" : a.name;
                String y = b.name == null ? "" : b.name;
                return x.compareToIgnoreCase(y);
            }
        });
    }

    public Entry find(long id) {
        for (Entry e : items) if (e.id == id) return e;
        return null;
    }

    public void put(Entry e) {
        if (e.id == 0) {
            long id = System.currentTimeMillis();
            while (find(id) != null) id++;   // 同一毫秒加两条也不会撞
            e.id = id;
        }
        Entry old = find(e.id);
        if (old == null) items.add(e);
        else {
            old.name = e.name;
            old.acct = e.acct;
            old.pwd = e.pwd;
            old.note = e.note;
        }
    }

    public void remove(long id) {
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).id == id) {
                items.remove(i);
                return;
            }
        }
    }

    private List<Entry> parseItems(JSONArray arr) {
        List<Entry> out = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            try {
                JSONObject o = arr.getJSONObject(i);
                Entry e = new Entry();
                e.id = o.optLong("id", System.currentTimeMillis() + i);
                e.name = o.optString("name", "");
                e.acct = o.optString("acct", "");
                e.pwd = o.optString("pwd", "");
                e.note = o.optString("note", "");
                out.add(e);
            } catch (Exception ignored) {
            }
        }
        return out;
    }

}
