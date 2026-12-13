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
    /** 建库时实际用的 KDF 算法名，必须和 salt/iter 一起存盘 */
    private String kdf = Crypto.KDF_SHA256;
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

    /** 只读 salt / 迭代次数 / KDF 名，不解密 */
    private void reloadMeta() {
        try {
            String raw = sp.getString(KEY_BLOB, null);
            if (raw == null) return;
            JSONObject o = new JSONObject(raw);
            salt = Crypto.unb64(o.getString("salt"));
            iterations = o.optInt("iter", Crypto.ITER);
            // 老版本库没写 kdf，留空表示「两种都试一遍」
            kdf = o.optString("kdf", "");
        } catch (Exception ignored) {
        }
    }

    // ---------------- 建库 / 解锁 / 保存 ----------------

    public void create(String password) throws Exception {
        salt = Crypto.random(16);
        iterations = Crypto.ITER;
        kdf = Crypto.preferredKdf();
        key = Crypto.derive(password, salt, iterations, kdf);
        items.clear();
        unlocked = true;
        save();
    }

    /** 解开成功返回 true；主密码不对返回 false */
    public boolean unlock(String password) {
        JSONObject o;
        byte[] iv;
        String ct;
        try {
            reloadMeta();
            o = new JSONObject(sp.getString(KEY_BLOB, "{}"));
            iv = Crypto.unb64(o.getString("iv"));
            ct = o.getString("ct");
        } catch (Exception e) {
            key = null;
            unlocked = false;
            items.clear();
            return false;
        }
        // 先按库里记录的算法解；老库没记录（或换了设备/系统后算法名不认）就把两种都试一遍
        String[] order = candidates();
        for (String name : order) {
            try {
                SecretKey k = Crypto.derive(password, salt, iterations, name);
                String plain = Crypto.decrypt(k, ct, iv);
                List<Entry> parsed = parseItems(new JSONArray(plain));
                items.clear();
                items.addAll(parsed);
                key = k;
                unlocked = true;
                if (!name.equals(kdf)) {
                    // 顺便把算法名补进库里，以后换设备就不用再猜了
                    kdf = name;
                    try {
                        save();
                    } catch (Exception ignored) {
                    }
                }
                return true;
            } catch (Exception ignored) {
            }
        }
        key = null;
        unlocked = false;
        items.clear();
        return false;
    }

    /** 待尝试的算法顺序：记录优先，其次另一种 */
    private String[] candidates() {
        if (Crypto.KDF_SHA1.equals(kdf)) {
            return new String[]{Crypto.KDF_SHA1, Crypto.KDF_SHA256};
        }
        if (Crypto.KDF_SHA256.equals(kdf)) {
            return new String[]{Crypto.KDF_SHA256, Crypto.KDF_SHA1};
        }
        return new String[]{Crypto.KDF_SHA256, Crypto.KDF_SHA1};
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
        blob.put("kdf", kdf);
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
        kdf = Crypto.preferredKdf();
        key = Crypto.derive(newPassword, salt, iterations, kdf);
        save();
    }

    /**
     * 加/改一条并落盘。落盘失败就把内存整体回滚再抛出，
     * 否则界面显示「已改」而磁盘还是旧值，下次解锁会看到改之前的样子。
     */
    public void putAndSave(Entry e) throws Exception {
        List<Entry> backup = snapshot();
        put(e);
        try {
            save();
        } catch (Exception ex) {
            restore(backup);
            throw ex;
        }
    }

    /** 删一条并落盘，失败同样回滚 */
    public void removeAndSave(long id) throws Exception {
        List<Entry> backup = snapshot();
        remove(id);
        try {
            save();
        } catch (Exception ex) {
            restore(backup);
            throw ex;
        }
    }

    private List<Entry> snapshot() {
        List<Entry> out = new ArrayList<>(items.size());
        for (Entry e : items) out.add(e.copy());
        return out;
    }

    private void restore(List<Entry> snap) {
        items.clear();
        items.addAll(snap);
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
