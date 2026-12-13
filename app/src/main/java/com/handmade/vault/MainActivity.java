package com.handmade.vault;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.method.HideReturnsTransformationMethod;
import android.text.method.PasswordTransformationMethod;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

public class MainActivity extends Activity {

    private VaultStore store;

    private View lockPanel;
    private View listPanel;
    private EditText pw1;
    private EditText pw2;
    private TextView lockErr;
    private TextView lockSub;
    private View lockBtn;
    private TextView lockHint;

    private LinearLayout list;
    private EditText search;
    private TextView empty;
    private TextView count;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private Runnable clipboardWipe;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 截图、录屏、最近任务缩略图都别把密码漏出去
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_SECURE,
                WindowManager.LayoutParams.FLAG_SECURE);
        setContentView(R.layout.activity_main);

        store = new VaultStore(this);

        lockPanel = findViewById(R.id.lock_panel);
        listPanel = findViewById(R.id.list_panel);
        pw1 = findViewById(R.id.pw1);
        pw2 = findViewById(R.id.pw2);
        lockErr = findViewById(R.id.lock_err);
        lockSub = findViewById(R.id.lock_sub);
        lockBtn = findViewById(R.id.lock_btn);
        lockHint = findViewById(R.id.lock_hint);

        list = findViewById(R.id.list);
        search = findViewById(R.id.search);
        empty = findViewById(R.id.empty);
        count = findViewById(R.id.count);

        ((TextView) findViewById(R.id.ver)).setText(getString(R.string.build_version));

        findViewById(R.id.btn_add).setOnClickListener(v -> guard(() -> editEntry(null)));
        findViewById(R.id.btn_more).setOnClickListener(v -> guard(this::showMore));
        lockBtn.setOnClickListener(v -> onLockButton());

        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                render();
            }
        });

        setupGate();
    }

    // ---------------- 锁屏 ----------------

    private void setupGate() {
        listPanel.setVisibility(View.GONE);
        lockPanel.setVisibility(View.VISIBLE);
        boolean first = !store.exists();
        pw2.setVisibility(first ? View.VISIBLE : View.GONE);
        ((TextView) lockBtn).setText(first ? "创建密码库" : "解锁");
        lockBtn.setEnabled(true);   // 上一次可能停在「正在…」的禁用态
        lockSub.setText(first ? "第一次用，先设一个只有你知道的主密码" : "本地加密 · 不联网 · 不上传");
        pw1.setText("");
        pw2.setText("");
        lockErr.setText("");
        applyFailDelay();
    }

    private void onLockButton() {
        hideKeyboard();
        final String p1 = pw1.getText().toString();
        final String p2 = pw2.getText().toString();
        final boolean first = !store.exists();
        if (first) {
            if (p1.length() < 6) {
                lockErr.setText("主密码至少 6 位");
                return;
            }
            if (!p1.equals(p2)) {
                lockErr.setText("两次输入不一致");
                return;
            }
        } else {
            if (p1.isEmpty()) {
                lockErr.setText("输入主密码");
                return;
            }
        }
        // PBKDF2 要算十几万次，先让「正在…」画出来，不然点下去像卡死
        ((TextView) lockBtn).setText(first ? "正在创建…" : "正在解锁…");
        lockBtn.setEnabled(false);
        pw1.postDelayed(() -> doUnlock(p1, first), 40);
    }

    private void doUnlock(String p1, boolean first) {

        if (first) {
            try {
                store.create(p1);
                pw1.setText("");
                pw2.setText("");
                enterList();
                toast("密码库已创建，主密码别忘了");
            } catch (Exception e) {
                lockErr.setText("创建失败：" + e.getMessage());
                restoreLockButton(first);
            }
            return;
        }

        long until = prefs().getLong("fail_until", 0);
        if (until > System.currentTimeMillis()) {
            applyFailDelay();
            return;
        }

        if (store.unlock(p1)) {
            if (failTick != null) ui.removeCallbacks(failTick);
            prefs().edit().putInt("fail_count", 0).putLong("fail_until", 0).apply();
            pw1.setText("");
            enterList();
        } else {
            int n = prefs().getInt("fail_count", 0) + 1;
            long wait = n >= 10 ? 300_000L : n >= 5 ? 30_000L : 0L;
            prefs().edit().putInt("fail_count", n)
                    .putLong("fail_until", wait > 0 ? System.currentTimeMillis() + wait : 0)
                    .apply();
            pw1.setText("");
            if (wait > 0) applyFailDelay();
            else {
                lockErr.setText("主密码不对（第 " + n + " 次）");
                restoreLockButton(false);
            }
        }
    }

    /** 按钮文案只看密码库在不在，避免第一次用却显示「解锁」 */
    private String lockLabel() {
        return store.exists() ? "解锁" : "创建密码库";
    }

    private void restoreLockButton(boolean first) {
        if (lockBtn.isEnabled()) return;
        ((TextView) lockBtn).setText(lockLabel());
        lockBtn.setEnabled(true);
    }

    private Runnable failTick;

    private void applyFailDelay() {
        if (failTick != null) ui.removeCallbacks(failTick);
        long left = prefs().getLong("fail_until", 0) - System.currentTimeMillis();
        if (left <= 0) {
            lockBtn.setEnabled(true);
            ((TextView) lockBtn).setText(lockLabel());
            if (lockErr.getText().toString().startsWith("错太多次")) lockErr.setText("");
            return;
        }
        lockBtn.setEnabled(false);
        final long[] ms = {left};
        failTick = new Runnable() {
            @Override
            public void run() {
                if (ms[0] <= 0) {
                    lockBtn.setEnabled(true);
                    ((TextView) lockBtn).setText(lockLabel());
                    lockErr.setText("");
                    return;
                }
                lockErr.setText("错太多次，等 " + (ms[0] / 1000 + 1) + " 秒再试");
                ms[0] -= 1000;
                ui.postDelayed(this, 1000);
            }
        };
        ui.post(failTick);
    }

    private void enterList() {
        lockPanel.setVisibility(View.GONE);
        listPanel.setVisibility(View.VISIBLE);
        render();
    }

    // ---------------- 列表 ----------------

    private void render() {
        if (!store.isUnlocked()) return;
        list.removeAllViews();
        String q = search.getText().toString();
        List<VaultStore.Entry> show = store.search(q);

        boolean none = show.isEmpty();
        empty.setVisibility(none ? View.VISIBLE : View.GONE);
        empty.setText(q.trim().isEmpty()
                ? "还没有任何条目\n点右上角「＋」加第一个"
                : "没搜到「" + q.trim() + "」");
        count.setText(q.trim().isEmpty()
                ? "共 " + show.size() + " 条 · 切到别的应用会自动锁定"
                : "搜索到 " + show.size() + " 条");

        for (VaultStore.Entry e : show) {
            list.addView(buildRow(e));
        }
    }

    private View buildRow(final VaultStore.Entry e) {
        View row = LayoutInflater.from(this).inflate(R.layout.item_entry, list, false);
        TextView name = row.findViewById(R.id.e_name);
        TextView acct = row.findViewById(R.id.e_acct);
        final TextView pwd = row.findViewById(R.id.e_pwd);
        TextView eye = row.findViewById(R.id.e_eye);
        TextView copy = row.findViewById(R.id.e_copy);
        TextView edit = row.findViewById(R.id.e_edit);
        TextView note = row.findViewById(R.id.e_note);

        name.setText(e.name.isEmpty() ? "（没名字）" : e.name);
        acct.setText(e.acct);
        acct.setVisibility(e.acct.isEmpty() ? View.GONE : View.VISIBLE);
        if (e.note != null && !e.note.trim().isEmpty()) {
            note.setText(e.note.trim());
            note.setVisibility(View.VISIBLE);
        }

        final boolean[] shown = {false};
        eye.setOnClickListener(v -> {
            shown[0] = !shown[0];
            pwd.setText(shown[0] ? e.pwd : "••••••••");
            eye.setText(shown[0] ? "🙈" : "👁");
        });
        copy.setOnClickListener(v -> {
            if (e.pwd == null || e.pwd.isEmpty()) {
                toast("这条没填密码");
                return;
            }
            copySecret(e.pwd);
        });
        edit.setOnClickListener(v -> editEntry(e));
        row.setOnLongClickListener(v -> {
            confirmDelete(e);
            return true;
        });
        return row;
    }

    // ---------------- 自绘底部面板 ----------------

    /** 所有弹层都走这里：底部弹出、圆角卡片、背景压暗，不用系统 Dialog 的默认长相 */
    private Dialog activeSheet;

    private Dialog sheet(int layoutId) {
        Dialog d = new Dialog(this, R.style.SheetDialog);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        d.setContentView(layoutId);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setGravity(Gravity.BOTTOM);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.6f);
            w.setLayout(WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.WRAP_CONTENT);
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            // 让卡片离屏幕底边（含手势条/导航栏）留出距离，不要贴着最下面
            final View decor = w.getDecorView();
            decor.setOnApplyWindowInsetsListener((v, insets) -> {
                int b = 0;
                if (Build.VERSION.SDK_INT >= 30) {
                    b = insets.getInsets(WindowInsets.Type.navigationBars()).bottom;
                } else {
                    b = insets.getSystemWindowInsetBottom();
                }
                v.setPadding(0, 0, 0, b + dp(14));
                return insets;
            });
        }
        d.setCanceledOnTouchOutside(true);
        d.setOnDismissListener(x -> {
            if (activeSheet == d) activeSheet = null;
        });
        activeSheet = d;
        return d;
    }

    // ---------------- 增删改 ----------------

    private void editEntry(final VaultStore.Entry src) {
        if (!store.isUnlocked()) return;
        final Dialog d = sheet(R.layout.sheet_edit);
        final TextView title = d.findViewById(R.id.s_title);
        final EditText dName = d.findViewById(R.id.d_name);
        final EditText dAcct = d.findViewById(R.id.d_acct);
        final EditText dPwd = d.findViewById(R.id.d_pwd);
        final EditText dNote = d.findViewById(R.id.d_note);
        final TextView eye = d.findViewById(R.id.d_eye);

        title.setText(src == null ? "新条目" : "编辑条目");
        if (src != null) {
            dName.setText(src.name);
            dAcct.setText(src.acct);
            dPwd.setText(src.pwd);
            dNote.setText(src.note);
        }

        // 编辑时默认看得见密码，点眼睛切成圆点
        final boolean[] visible = {true};
        eye.setOnClickListener(v -> {
            visible[0] = !visible[0];
            dPwd.setTransformationMethod(visible[0]
                    ? HideReturnsTransformationMethod.getInstance()
                    : PasswordTransformationMethod.getInstance());
            eye.setText(visible[0] ? "👁" : "🙈");
            dPwd.setSelection(dPwd.getText().length());
        });

        d.findViewById(R.id.d_cancel).setOnClickListener(v -> d.dismiss());
        d.findViewById(R.id.d_save).setOnClickListener(v -> {
            String nm = dName.getText().toString().trim();
            String ac = dAcct.getText().toString().trim();
            String pw = dPwd.getText().toString();
            String nt = dNote.getText().toString().trim();
            if (nm.isEmpty() && ac.isEmpty()) {
                toast("名称和账号至少填一个");
                return;
            }
            if (nm.isEmpty()) nm = ac;
            // 改的时候先把值写进副本，落盘成功才让它进入列表：
            // 直接改原对象的话，保存失败会留下「界面已改、磁盘没改」的假象
            VaultStore.Entry e = src == null ? new VaultStore.Entry() : src.copy();
            e.name = nm;
            e.acct = ac;
            e.pwd = pw;
            e.note = nt;
            try {
                store.putAndSave(e);
                d.dismiss();
                render();
                toast("已保存");
            } catch (Exception ex) {
                toast("保存失败：" + ex.getMessage());
            }
        });

        d.show();
        // 面板太高就限到屏幕的 78%，里面自己滚
        final Window w = d.getWindow();
        final View card = d.findViewById(R.id.s_card);
        if (w != null && card != null) {
            card.post(() -> {
                int maxH = Math.round(getResources().getDisplayMetrics().heightPixels * 0.72f);
                if (card.getHeight() > maxH) {
                    w.setLayout(WindowManager.LayoutParams.MATCH_PARENT, maxH);
                }
            });
        }
        dName.requestFocus();
    }

    private void confirmDelete(final VaultStore.Entry e) {
        final Dialog d = sheet(R.layout.sheet_confirm);
        ((TextView) d.findViewById(R.id.c_title)).setText("删除条目");
        ((TextView) d.findViewById(R.id.c_body)).setText("「" + e.name + "」删掉就找不回来了。");
        Button yes = d.findViewById(R.id.c_yes);
        yes.setText("删除");
        yes.setTextColor(0xFFFF7B7B);
        yes.setBackgroundResource(R.drawable.btn_danger);
        d.findViewById(R.id.c_no).setOnClickListener(v -> d.dismiss());
        yes.setOnClickListener(v -> {
            try {
                store.removeAndSave(e.id);
                d.dismiss();
                render();
                toast("已删除");
            } catch (Exception ex) {
                toast("删除失败：" + ex.getMessage());
            }
        });
        d.show();
    }

    // ---------------- 更多 ----------------

    /** 界面构建出错时给一句提示，不要整个应用直接闪退 */
    private void guard(Runnable r) {
        try {
            r.run();
        } catch (Throwable t) {
            toast("界面出错：" + t.getClass().getSimpleName() + " " + t.getMessage());
        }
    }

    /** 锁屏/退到后台时把所有弹层收掉，免得回来时锁屏界面顶着一张面板 */
    private void dismissSheets() {
        Dialog d = activeSheet;
        activeSheet = null;
        if (d != null && d.isShowing()) {
            try {
                d.dismiss();
            } catch (Exception ignored) {
            }
        }
    }

    private void showMore() {
        final Dialog d = sheet(R.layout.sheet_menu);
        LinearLayout rows = d.findViewById(R.id.m_rows);

        String[][] items = {{"🔑", "修改主密码"}, {"🔒", "立即锁定"}};
        for (int i = 0; i < items.length; i++) {
            final int idx = i;
            View r = LayoutInflater.from(this).inflate(R.layout.item_menu_row, rows, false);
            ((TextView) r.findViewById(R.id.r_icon)).setText(items[i][0]);
            ((TextView) r.findViewById(R.id.r_text)).setText(items[i][1]);
            r.setOnClickListener(v -> {
                d.dismiss();
                if (idx == 0) doChangePassword();
                else lockNow();
            });
            rows.addView(r);
            if (i != items.length - 1) {
                View line = new View(this);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, 1);
                lp.leftMargin = dp(10);
                lp.rightMargin = dp(10);
                line.setLayoutParams(lp);
                line.setBackgroundColor(0xFF1B2740);
                rows.addView(line);
            }
        }

        d.findViewById(R.id.m_cancel).setOnClickListener(v -> d.dismiss());
        d.show();
    }

    private void doChangePassword() {
        final Dialog d = sheet(R.layout.sheet_password);
        final EditText a = d.findViewById(R.id.p_new1);
        final EditText b = d.findViewById(R.id.p_new2);
        final TextView err = d.findViewById(R.id.p_err);

        d.findViewById(R.id.p_cancel).setOnClickListener(v -> d.dismiss());
        d.findViewById(R.id.p_ok).setOnClickListener(v -> {
            String p1 = a.getText().toString();
            String p2 = b.getText().toString();
            if (p1.length() < 6) {
                err.setText("至少 6 位");
                return;
            }
            if (!p1.equals(p2)) {
                err.setText("两次输入不一致");
                return;
            }
            try {
                store.changePassword(p1);
                d.dismiss();
                toast("主密码已改，数据已用新密钥重新加密");
            } catch (Exception e) {
                err.setText("修改失败：" + e.getMessage());
            }
        });
        d.show();
        a.requestFocus();
    }

    private void lockNow() {
        dismissSheets();
        store.lock();
        search.setText("");
        list.removeAllViews();
        setupGate();
    }

    // ---------------- 剪贴板：60 秒后自动清 ----------------

    private void copySecret(final String text) {
        final ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null) return;
        cm.setPrimaryClip(ClipData.newPlainText("密码", text));
        toast("已复制，1 小时后自动清掉");
        if (clipboardWipe != null) ui.removeCallbacks(clipboardWipe);
        final Context app = getApplicationContext();
        clipboardWipe = () -> {
            try {
                ClipData cur = cm.getPrimaryClip();
                if (cur != null && cur.getItemCount() > 0) {
                    CharSequence now = cur.getItemAt(0).coerceToText(app);
                    // 只清自己放进去的那一条，别把用户后来复制的别的东西删了
                    if (now != null && text.contentEquals(now)) {
                        if (Build.VERSION.SDK_INT >= 28) {
                            cm.clearPrimaryClip();
                        } else {
                            cm.setPrimaryClip(ClipData.newPlainText("", ""));
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        };
        ui.postDelayed(clipboardWipe, 60L * 60L * 1000L);
    }

    // ---------------- 生命周期 ----------------

    @Override
    protected void onPause() {
        super.onPause();
        // 切走就锁：省得开着后台被别人翻
        dismissSheets();
        if (store != null && store.isUnlocked()) {
            store.lock();
            search.setText("");
            list.removeAllViews();
            setupGate();
        }
    }

    @Override
    protected void onDestroy() {
        dismissSheets();
        super.onDestroy();
        // 只收掉失败倒计时；剪贴板那条 1 小时的定时留着，退出应用也得把它清掉
        if (failTick != null) ui.removeCallbacks(failTick);
    }

    private android.content.SharedPreferences prefs() {
        return getSharedPreferences("gate", Context.MODE_PRIVATE);
    }

    private void hideKeyboard() {
        try {
            InputMethodManager im = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (im != null) im.hideSoftInputFromWindow(pw1.getWindowToken(), 0);
        } catch (Exception ignored) {
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}