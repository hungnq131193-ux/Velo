package com.velo.browser;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PersistableBundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.List;
import java.util.Locale;

/**
 * Settings → Mật khẩu. Creates the vault, unlocks it (fingerprint / master password / recovery code) and
 * lists, edits, copies, generates and imports passwords. FLAG_SECURE blocks screenshots and the
 * recent-apps preview.
 */
public final class VeloVaultActivity extends Activity {

    private static final String TAG = "VeloVaultUi";
    private static final int REQ_IMPORT_CSV = 41;
    private static final long CLIP_CLEAR_MS = 30_000L;
    private static final int MIN_MASTER_LEN = 10;

    /** Login captured on a page before the vault existed: saved right after the vault is created. */
    private static String pendingOrigin;
    private static String pendingUser;
    private static char[] pendingPass;

    private final Handler main = new Handler(Looper.getMainLooper());
    private LinearLayout body;
    private LinearLayout appBar;
    private String query = "";
    private boolean autoBiometricTried = false;

    public static void launch(Context ctx) {
        Intent i = new Intent(ctx, VeloVaultActivity.class);
        if (!(ctx instanceof Activity)) {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        VeloMotion.startActivity(ctx, i);
    }

    static void launchSetupWithPending(Activity act, String origin, String user, char[] pass) {
        setPending(origin, user, pass);
        Toast.makeText(act, "Tạo Kho mật khẩu để lưu mật khẩu này", Toast.LENGTH_SHORT).show();
        launch(act);
    }

    /** Keeps one captured login (in memory only) until the vault is opened with the master password. */
    static void setPending(String origin, String user, char[] pass) {
        VeloVaultCrypto.wipe(pendingPass);
        pendingOrigin = origin;
        pendingUser = user;
        pendingPass = pass;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        VeloMotion.onScreenCreated(this);
        Window w = getWindow();
        w.addFlags(WindowManager.LayoutParams.FLAG_SECURE | WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        int bg = VeloTheme.bg(this, false);
        w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(bg));
        VeloTheme.applySystemBars(w, bg, bg, VeloTheme.isDark(this, false));
        if (Build.VERSION.SDK_INT >= 33) {
            setRecentsScreenshotEnabled(false);
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        VeloGlass.room(root, false).meets(bg);
        appBar = new LinearLayout(this);
        appBar.setOrientation(LinearLayout.HORIZONTAL);
        appBar.setGravity(Gravity.CENTER_VERTICAL);
        appBar.setPadding(dp(6), dp(8), dp(10), dp(8));
        appBar.setMinimumHeight(dp(56));
        root.addView(appBar);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(8), dp(16), dp(32));
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
        WindowInsetsApplier.applyHeaderAndBodyInsets(root, appBar, body);
        render();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!VeloVault.isUnlocked() && body != null && VeloVault.isSetUp(this) && "list".equals(body.getTag())) {
            render();
        }
    }

    @Override
    public void finish() {
        super.finish();
        VeloMotion.onScreenFinished(this);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (VeloVaultKeystore.onActivityResult(requestCode, resultCode)) {
            return;
        }
        if (requestCode == REQ_IMPORT_CSV && resultCode == RESULT_OK && data != null && data.getData() != null) {
            importCsv(data.getData());
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    private void render() {
        if (!VeloVault.isSetUp(this)) {
            renderSetup();
        } else if (!VeloVault.isUnlocked()) {
            renderUnlock();
        } else {
            renderList();
        }
    }

    // ------------------------------------------------------------------ chrome

    private void header(String title, boolean withActions) {
        appBar.removeAllViews();
        ImageView back = iconButton(VeloIcons.BACK, "Quay lại", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        appBar.addView(back, new LinearLayout.LayoutParams(dp(44), dp(44)));
        TextView t = VeloTheme.text(this, title, 19f, pri(), true);
        t.setPadding(dp(8), 0, 0, 0);
        appBar.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (withActions) {
            appBar.addView(iconButton(VeloIcons.PLUS, "Thêm mật khẩu", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    editEntry(null);
                }
            }), new LinearLayout.LayoutParams(dp(44), dp(44)));
            appBar.addView(iconButton(VeloIcons.MORE_VERT, "Tùy chọn", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    showMoreSheet();
                }
            }), new LinearLayout.LayoutParams(dp(44), dp(44)));
        }
    }

    private ImageView iconButton(String icon, String desc, View.OnClickListener l) {
        ImageView iv = new ImageView(this);
        iv.setImageDrawable(VeloIcons.stroke(this, icon, 22, pri()));
        int p = dp(11);
        iv.setPadding(p, p, p, p);
        iv.setContentDescription(desc);
        iv.setBackground(VeloTheme.ripple(this, VeloTheme.lit(this, VeloTheme.omniboxBg(this, false)), 22f, dark()));
        iv.setOnClickListener(l);
        return iv;
    }

    private TextView para(String s, float sp, int color) {
        TextView t = VeloTheme.text(this, s, sp, color, false);
        t.setPadding(0, dp(6), 0, dp(6));
        t.setLineSpacing(0f, 1.15f);
        body.addView(t);
        return t;
    }

    private EditText field(String hint, boolean password, String value) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setSingleLine(true);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        e.setTextColor(pri());
        e.setHintTextColor(sec());
        e.setBackground(VeloTheme.panel(this, VeloTheme.surface(this, false), 14f, 1, VeloTheme.divider(this, false)));
        e.setPadding(dp(14), dp(12), dp(14), dp(12));
        if (password) {
            e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        } else {
            e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        }
        if (Build.VERSION.SDK_INT >= 26) {
            e.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        }
        if (value != null) {
            e.setText(value);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        body.addView(e, lp);
        return e;
    }

    private TextView button(String label, boolean primary, View.OnClickListener l) {
        TextView b = VeloTheme.text(this, label, 15f, primary ? 0xFFFFFFFF : VeloTheme.accent(this, false), true);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(48));
        b.setBackground(primary ? VeloTheme.ripple(this, VeloTheme.accent(this, false), 24f, dark())
                : VeloTheme.ripple(this, VeloTheme.lit(this, VeloTheme.omniboxBg(this, false)), 24f, dark()));
        b.setOnClickListener(l);
        VeloMotion.pressFeedback(b);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(primary ? 16 : 6);
        body.addView(b, lp);
        return b;
    }

    private ProgressBar spinner() {
        ProgressBar pb = new ProgressBar(this);
        pb.setIndeterminate(true);
        pb.setVisibility(View.GONE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(36), dp(36));
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        lp.topMargin = dp(14);
        body.addView(pb, lp);
        return pb;
    }

    private static String text(EditText e) {
        return e.getText() != null ? e.getText().toString() : "";
    }

    private static char[] chars(EditText e) {
        Editable ed = e.getText();
        if (ed == null) {
            return new char[0];
        }
        char[] c = new char[ed.length()];
        ed.getChars(0, ed.length(), c, 0);
        return c;
    }

    private void clearBody(String tag) {
        body.removeAllViews();
        body.setTag(tag);
        VeloMotion.show(body, VeloMotion.SMALL_MS, 1f, 8f, null);
    }

    // ------------------------------------------------------------------ setup

    private void renderSetup() {
        header("Tạo Kho mật khẩu", false);
        clearBody("setup");
        para("Kho mật khẩu mã hoá mọi mật khẩu bằng AES-256 ngay trên máy. Khoá giải mã được tạo từ "
                + "mật khẩu chính của bạn (Argon2id) và gắn với email — phải đúng cả hai mới mở được. "
                + "Hằng ngày bạn mở kho bằng vân tay.", 14f, sec());
        String suggested = VeloGoogleSyncManager.getAccountEmail(this);
        final EditText email = field("Email", false, suggested);
        email.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        final EditText pw1 = field("Mật khẩu chính (tối thiểu " + MIN_MASTER_LEN + " ký tự)", true, null);
        final EditText pw2 = field("Nhập lại mật khẩu chính", true, null);
        TextView warn = para("Quên cả mật khẩu chính lẫn mã khôi phục thì dữ liệu trong kho mất vĩnh viễn — "
                + "Velo không thể lấy lại.", 13f, 0xFFD93025);
        warn.setPadding(0, dp(12), 0, 0);
        final ProgressBar pb = spinner();
        final TextView create = button("Tạo kho", true, null);
        create.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final String em = VeloVaultCrypto.normalizeEmail(text(email));
                final char[] a = chars(pw1);
                char[] b = chars(pw2);
                String err = null;
                if (!em.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")) {
                    err = "Email không hợp lệ";
                } else if (a.length < MIN_MASTER_LEN) {
                    err = "Mật khẩu chính cần ít nhất " + MIN_MASTER_LEN + " ký tự";
                } else if (!java.util.Arrays.equals(a, b)) {
                    err = "Hai lần nhập mật khẩu chính không khớp";
                }
                VeloVaultCrypto.wipe(b);
                if (err != null) {
                    VeloVaultCrypto.wipe(a);
                    Toast.makeText(VeloVaultActivity.this, err, Toast.LENGTH_SHORT).show();
                    return;
                }
                create.setEnabled(false);
                pb.setVisibility(View.VISIBLE);
                pw1.setText("");
                pw2.setText("");
                VeloVault.runInBackground(new Runnable() {
                    @Override
                    public void run() {
                        VeloVaultStore.Created c = null;
                        String e2 = null;
                        try {
                            c = VeloVaultStore.create(getFilesDir(), em, a);
                            VeloVault.openSession(VeloVaultActivity.this, c.dek);
                        } catch (IOException | GeneralSecurityException ex) {
                            VeloLog.w(TAG, "vault create failed", ex);
                            e2 = "Không tạo được kho";
                        } finally {
                            VeloVaultCrypto.wipe(a);
                        }
                        final VeloVaultStore.Created fc = c;
                        final String fe = e2;
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                if (isFinishing()) {
                                    return;
                                }
                                pb.setVisibility(View.GONE);
                                create.setEnabled(true);
                                if (fe != null || fc == null) {
                                    Toast.makeText(VeloVaultActivity.this, fe, Toast.LENGTH_SHORT).show();
                                    return;
                                }
                                renderRecoveryCode(fc.recoveryCode);
                            }
                        });
                    }
                });
            }
        });
    }

    private void renderRecoveryCode(final String code) {
        header("Mã khôi phục", false);
        clearBody("recovery");
        para("Chép mã này ra giấy hoặc nơi an toàn. Đây là cách duy nhất mở kho nếu bạn quên mật khẩu chính. "
                + "Mã chỉ hiện một lần.", 14f, sec());
        TextView c = VeloTheme.text(this, VeloVaultCrypto.formatRecoveryCode(code), 20f, pri(), true);
        c.setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD);
        c.setGravity(Gravity.CENTER);
        c.setTextIsSelectable(false);
        c.setPadding(dp(12), dp(18), dp(12), dp(18));
        c.setBackground(VeloTheme.panel(this, VeloTheme.surface(this, false), 16f, 1, VeloTheme.divider(this, false)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        body.addView(c, lp);
        para("Để chắc chắn bạn đã chép, hãy gõ lại 4 ký tự cuối của mã:", 14f, pri()).setPadding(0, dp(18), 0, 0);
        final EditText last4 = field("4 ký tự cuối", false, null);
        last4.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        button("Tôi đã chép mã", true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String want = code.substring(code.length() - 4);
                if (!VeloVaultCrypto.normalizeRecoveryCode(text(last4)).equals(want)) {
                    Toast.makeText(VeloVaultActivity.this, "4 ký tự chưa đúng — hãy xem lại mã", Toast.LENGTH_SHORT).show();
                    return;
                }
                afterUnlockedFirstTime();
            }
        });
    }

    /** After create / master-password unlock: offer the fingerprint, then save a pending login. */
    private void afterUnlockedFirstTime() {
        savePendingIfAny();
        if (!VeloVaultKeystore.hasDeviceWrap(this) && VeloVaultKeystore.isDeviceSecure(this)) {
            enrollDevice();
        } else {
            renderList();
        }
    }

    private void enrollDevice() {
        byte[] dek = VeloVault.dekCopy();
        if (dek == null) {
            render();
            return;
        }
        VeloVaultKeystore.enrollDevice(this, dek, new Runnable() {
            @Override
            public void run() {
                Toast.makeText(VeloVaultActivity.this, "Đã bật mở kho bằng vân tay", Toast.LENGTH_SHORT).show();
                renderList();
            }
        }, new VeloVaultKeystore.UnlockCallback() {
            @Override
            public void onUnlocked(byte[] d) {
            }

            @Override
            public void onFailed(String message, boolean invalidated) {
                Toast.makeText(VeloVaultActivity.this, message, Toast.LENGTH_LONG).show();
                renderList();
            }
        });
        VeloVaultCrypto.wipe(dek);
    }

    private void savePendingIfAny() {
        if (pendingPass == null || pendingOrigin == null) {
            return;
        }
        final String o = pendingOrigin;
        final String u = pendingUser;
        final String p = new String(pendingPass);
        VeloVaultCrypto.wipe(pendingPass);
        pendingPass = null;
        pendingOrigin = null;
        pendingUser = null;
        VeloVault.runInBackground(new Runnable() {
            @Override
            public void run() {
                try {
                    VeloVault.save(VeloVaultActivity.this, new VeloVaultStore.Entry(null, o, u, p, "", 0));
                    toastMain("Đã lưu mật khẩu cho " + o.substring(o.indexOf("://") + 3));
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            if (VeloVault.isUnlocked() && "list".equals(body.getTag())) {
                                renderList();
                            }
                        }
                    });
                } catch (IOException e) {
                    toastMain("Không lưu được mật khẩu");
                }
            }
        });
    }

    // ------------------------------------------------------------------ unlock

    private void renderUnlock() {
        header("Kho mật khẩu", false);
        clearBody("unlock");
        final boolean bio = VeloVaultKeystore.hasDeviceWrap(this);
        para(bio ? "Kho đang khoá. Mở bằng vân tay hoặc mật khẩu chính."
                : "Kho đang khoá. Nhập email và mật khẩu chính.", 14f, sec());
        if (bio) {
            button("Mở bằng vân tay", true, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    biometricUnlock();
                }
            });
        }
        final EditText email = field("Email", false, VeloVault.getEmail(this));
        final EditText pw = field("Mật khẩu chính", true, null);
        final ProgressBar pb = spinner();
        final TextView go = button("Mở bằng mật khẩu chính", !bio, null);
        go.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final String em = text(email);
                final char[] p = chars(pw);
                if (p.length == 0) {
                    return;
                }
                pw.setText("");
                go.setEnabled(false);
                pb.setVisibility(View.VISIBLE);
                unlockWithSecretAsync(em, p, null, pb, go);
            }
        });
        TextView forgot = button("Quên mật khẩu chính? Dùng mã khôi phục", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                renderRecover();
            }
        });
        forgot.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        if (bio && !autoBiometricTried) {
            autoBiometricTried = true;
            body.post(new Runnable() {
                @Override
                public void run() {
                    biometricUnlock();
                }
            });
        }
    }

    private void biometricUnlock() {
        VeloVault.unlockInteractive(this, "Mở Kho mật khẩu", new VeloVault.Result<Boolean>() {
            @Override
            public void onResult(Boolean ok, String error) {
                if (ok != null && ok) {
                    savePendingIfAny();
                    renderList();
                } else if (error != null && !error.toLowerCase(Locale.ROOT).contains("hủy")) {
                    Toast.makeText(VeloVaultActivity.this, error, Toast.LENGTH_LONG).show();
                    render();
                }
            }
        });
    }

    /** Master password ({@code newPw == null}) or recovery code + new master password. */
    private void unlockWithSecretAsync(final String email, final char[] secret, final char[] newPw,
                                       final ProgressBar pb, final View btn) {
        VeloVault.runInBackground(new Runnable() {
            @Override
            public void run() {
                String err = null;
                try {
                    VeloVaultStore s = VeloVaultStore.load(getFilesDir());
                    byte[] dek = newPw == null
                            ? s.unlockWithPassword(email, secret)
                            : s.unlockWithRecoveryCode(email, new String(secret));
                    if (newPw != null) {
                        s.changeMasterPassword(dek, newPw);
                    }
                    VeloVault.openSession(VeloVaultActivity.this, dek);
                } catch (VeloVaultStore.WrongSecretException e) {
                    err = e.getMessage();
                } catch (IOException | GeneralSecurityException e) {
                    VeloLog.w(TAG, "vault unreadable", e);
                    err = "Tệp kho bị hỏng hoặc bị sửa — không mở được";
                } finally {
                    VeloVaultCrypto.wipe(secret);
                    VeloVaultCrypto.wipe(newPw);
                }
                final String fe = err;
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing()) {
                            return;
                        }
                        pb.setVisibility(View.GONE);
                        btn.setEnabled(true);
                        if (fe != null) {
                            Toast.makeText(VeloVaultActivity.this, fe, Toast.LENGTH_LONG).show();
                            return;
                        }
                        if (newPw != null) {
                            Toast.makeText(VeloVaultActivity.this, "Đã đặt mật khẩu chính mới", Toast.LENGTH_SHORT).show();
                        }
                        afterUnlockedFirstTime();
                    }
                });
            }
        });
    }

    private void renderRecover() {
        header("Khôi phục kho", false);
        clearBody("recover");
        para("Nhập email, mã khôi phục 24 ký tự và đặt mật khẩu chính mới.", 14f, sec());
        final EditText email = field("Email", false, VeloVault.getEmail(this));
        final EditText code = field("Mã khôi phục (XXXX-XXXX-…)", false, null);
        code.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        final EditText pw1 = field("Mật khẩu chính mới", true, null);
        final EditText pw2 = field("Nhập lại mật khẩu chính mới", true, null);
        final ProgressBar pb = spinner();
        final TextView go = button("Khôi phục", true, null);
        go.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                char[] a = chars(pw1);
                char[] b = chars(pw2);
                boolean ok = a.length >= MIN_MASTER_LEN && java.util.Arrays.equals(a, b);
                VeloVaultCrypto.wipe(b);
                if (!ok) {
                    VeloVaultCrypto.wipe(a);
                    Toast.makeText(VeloVaultActivity.this, "Mật khẩu mới cần ≥ " + MIN_MASTER_LEN
                            + " ký tự và hai lần nhập phải khớp", Toast.LENGTH_SHORT).show();
                    return;
                }
                go.setEnabled(false);
                pb.setVisibility(View.VISIBLE);
                char[] c = VeloVaultCrypto.normalizeRecoveryCode(text(code)).toCharArray();
                pw1.setText("");
                pw2.setText("");
                code.setText("");
                unlockWithSecretAsync(text(email), c, a, pb, go);
            }
        });
        button("Quay lại", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                renderUnlock();
            }
        });
    }

    // ------------------------------------------------------------------ list

    private void renderList() {
        if (!VeloVault.isUnlocked()) {
            render();
            return;
        }
        header("Mật khẩu", true);
        clearBody("list");
        final EditText search = field("Tìm trang hoặc tên đăng nhập", false, query);
        final LinearLayout listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        body.addView(listBox);
        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int st, int c, int a) {
            }

            @Override
            public void onTextChanged(CharSequence s, int st, int b, int c) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                query = s != null ? s.toString() : "";
                fillList(listBox);
            }
        });
        fillList(listBox);
    }

    private void fillList(LinearLayout box) {
        box.removeAllViews();
        List<VeloVaultStore.Entry> all = VeloVault.getEntries();
        String q = query.trim().toLowerCase(Locale.ROOT);
        int shown = 0;
        for (final VeloVaultStore.Entry e : all) {
            if (!q.isEmpty() && !e.displayHost().toLowerCase(Locale.ROOT).contains(q)
                    && !e.username.toLowerCase(Locale.ROOT).contains(q)) {
                continue;
            }
            shown++;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(14), dp(12), dp(10), dp(12));
            row.setBackground(VeloTheme.ripple(this, VeloTheme.surface(this, false), 16f, dark()));
            ImageView ic = new ImageView(this);
            ic.setImageDrawable(VeloIcons.chipLayer(this, VeloIcons.GLOBE, 34, 8,
                    VeloTheme.accent(this, false), VeloTheme.accentSoft(this, false)));
            row.addView(ic, new LinearLayout.LayoutParams(dp(34), dp(34)));
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setPadding(dp(12), 0, dp(6), 0);
            TextView h = VeloTheme.text(this, e.displayHost(), 15f, pri(), true);
            h.setSingleLine(true);
            h.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(h);
            TextView u = VeloTheme.text(this, TextUtils.isEmpty(e.username) ? "(không có tên đăng nhập)" : e.username,
                    13f, sec(), false);
            u.setSingleLine(true);
            u.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(u);
            row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            ImageView copy = iconButton(VeloIcons.COPY, "Sao chép mật khẩu", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    copySecret("Mật khẩu", e.password);
                }
            });
            row.addView(copy, new LinearLayout.LayoutParams(dp(42), dp(42)));
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    showEntry(e);
                }
            });
            VeloMotion.pressFeedback(row);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(8);
            box.addView(row, lp);
        }
        if (shown == 0) {
            TextView empty = VeloTheme.text(this, all.isEmpty()
                    ? "Chưa có mật khẩu nào. Velo sẽ hỏi lưu khi bạn đăng nhập trên một trang HTTPS, "
                    + "hoặc chạm + để thêm, ⋮ để nhập từ tệp CSV."
                    : "Không tìm thấy", 14f, sec(), false);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(12), dp(32), dp(12), dp(12));
            box.addView(empty);
        }
        VeloMotion.staggerChildren(box, 0);
    }

    private void showEntry(final VeloVaultStore.Entry e) {
        VeloVault.touch();
        final VeloSheet sheet = new VeloSheet(this, false);
        sheet.title(e.displayHost(), e.origin);
        LinearLayout b = sheet.body();
        final TextView userTv = VeloTheme.text(this, "Tên đăng nhập: " + (e.username.isEmpty() ? "—" : e.username),
                15f, pri(), false);
        userTv.setPadding(dp(4), dp(4), 0, dp(6));
        b.addView(userTv);
        final TextView pwTv = VeloTheme.text(this, "Mật khẩu: ••••••••", 15f, pri(), false);
        pwTv.setPadding(dp(4), dp(4), 0, dp(10));
        b.addView(pwTv);
        if (!e.note.isEmpty()) {
            TextView n = VeloTheme.text(this, e.note, 13f, sec(), false);
            n.setPadding(dp(4), 0, 0, dp(10));
            b.addView(n);
        }
        sheet.row(VeloIcons.INFO, "Hiện / ẩn mật khẩu", null);
        // replace the generic dismiss on the reveal row: keep the sheet open
        View reveal = b.getChildAt(b.getChildCount() - 1);
        reveal.setOnClickListener(new View.OnClickListener() {
            boolean shown = false;

            @Override
            public void onClick(View v) {
                shown = !shown;
                VeloVault.touch();
                pwTv.setText("Mật khẩu: " + (shown ? e.password : "••••••••"));
            }
        });
        sheet.row(VeloIcons.COPY, "Sao chép tên đăng nhập", new Runnable() {
            @Override
            public void run() {
                copySecret("Tên đăng nhập", e.username);
            }
        });
        sheet.row(VeloIcons.COPY, "Sao chép mật khẩu", new Runnable() {
            @Override
            public void run() {
                copySecret("Mật khẩu", e.password);
            }
        });
        sheet.row(VeloIcons.EDIT, "Sửa", new Runnable() {
            @Override
            public void run() {
                editEntry(e);
            }
        });
        sheet.row(VeloIcons.DELETE, "Xoá", new Runnable() {
            @Override
            public void run() {
                confirmDelete(e);
            }
        });
        sheet.show();
    }

    private void confirmDelete(final VeloVaultStore.Entry e) {
        VeloSheet s = new VeloSheet(this, false);
        s.title("Xoá mật khẩu cho " + e.displayHost() + "?", e.username);
        s.buttons(new String[]{"Xoá", "Hủy"}, new Runnable[]{new Runnable() {
            @Override
            public void run() {
                VeloVault.runInBackground(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            VeloVault.delete(VeloVaultActivity.this, e.id);
                            toastMain("Đã xoá");
                        } catch (IOException ex) {
                            toastMain("Không xoá được");
                        }
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                renderList();
                            }
                        });
                    }
                });
            }
        }, null});
        s.show();
    }

    private void editEntry(final VeloVaultStore.Entry existing) {
        if (!VeloVault.isUnlocked()) {
            render();
            return;
        }
        header(existing == null ? "Thêm mật khẩu" : "Sửa mật khẩu", false);
        clearBody("edit");
        final EditText site = field("Trang web (https://…)", false, existing != null ? existing.origin : "https://");
        site.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        final EditText user = field("Tên đăng nhập", false, existing != null ? existing.username : "");
        final EditText pass = field("Mật khẩu", false, existing != null ? existing.password : "");
        pass.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        final EditText note = field("Ghi chú", false, existing != null ? existing.note : "");
        note.setSingleLine(false);
        button("Tạo mật khẩu mạnh", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pass.setText(VeloVaultCrypto.generatePassword(18));
                VeloVault.touch();
            }
        });
        button("Lưu", true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String origin = VeloVaultStore.originOf(text(site));
                if (origin.isEmpty()) {
                    Toast.makeText(VeloVaultActivity.this, "Địa chỉ trang phải bắt đầu bằng https:// hoặc http://",
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                if (text(pass).isEmpty()) {
                    Toast.makeText(VeloVaultActivity.this, "Chưa nhập mật khẩu", Toast.LENGTH_SHORT).show();
                    return;
                }
                final VeloVaultStore.Entry e = new VeloVaultStore.Entry(existing != null ? existing.id : null,
                        origin, text(user).trim(), text(pass), text(note), existing != null ? existing.updatedAt : 0);
                VeloVault.runInBackground(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            VeloVault.save(VeloVaultActivity.this, e);
                            toastMain("Đã lưu");
                        } catch (IOException ex) {
                            toastMain(ex.getMessage() != null ? ex.getMessage() : "Không lưu được");
                        }
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                renderList();
                            }
                        });
                    }
                });
            }
        });
        button("Hủy", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                renderList();
            }
        });
    }

    private void showMoreSheet() {
        VeloSheet s = new VeloSheet(this, false);
        s.title("Kho mật khẩu", VeloVault.getEmail(this));
        s.row(VeloIcons.DOWNLOAD, "Nhập từ tệp CSV (xuất từ trình duyệt khác)", new Runnable() {
            @Override
            public void run() {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"text/csv", "text/comma-separated-values",
                        "text/plain", "application/octet-stream"});
                try {
                    startActivityForResult(i, REQ_IMPORT_CSV);
                } catch (RuntimeException e) {
                    Toast.makeText(VeloVaultActivity.this, "Không mở được trình chọn tệp", Toast.LENGTH_SHORT).show();
                }
            }
        });
        s.row(VeloIcons.STAR, "Tạo mật khẩu mạnh và sao chép", new Runnable() {
            @Override
            public void run() {
                copySecret("Mật khẩu mới", VeloVaultCrypto.generatePassword(18));
            }
        });
        if (VeloVaultKeystore.isDeviceSecure(this)) {
            final boolean has = VeloVaultKeystore.hasDeviceWrap(this);
            s.row(VeloIcons.LOCK, has ? "Tắt mở bằng vân tay" : "Bật mở bằng vân tay", new Runnable() {
                @Override
                public void run() {
                    if (has) {
                        VeloVaultKeystore.forgetDeviceWrap(VeloVaultActivity.this);
                        Toast.makeText(VeloVaultActivity.this, "Đã tắt — lần sau mở bằng mật khẩu chính",
                                Toast.LENGTH_SHORT).show();
                    } else {
                        enrollDevice();
                    }
                }
            });
        }
        s.row(VeloIcons.LOCK, "Khoá kho ngay", new Runnable() {
            @Override
            public void run() {
                VeloVault.lock();
                autoBiometricTried = true;
                render();
            }
        });
        s.show();
    }

    // ------------------------------------------------------------------ clipboard / import

    private void copySecret(String label, final String value) {
        final ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null) {
            return;
        }
        VeloVault.touch();
        ClipData clip = ClipData.newPlainText(label, value);
        if (Build.VERSION.SDK_INT >= 24) {
            PersistableBundle extras = new PersistableBundle();
            extras.putBoolean(Build.VERSION.SDK_INT >= 33 ? ClipDescription.EXTRA_IS_SENSITIVE
                    : "android.content.extra.IS_SENSITIVE", true);
            clip.getDescription().setExtras(extras);
        }
        cm.setPrimaryClip(clip);
        Toast.makeText(this, "Đã sao chép " + label.toLowerCase(Locale.ROOT) + " — tự xoá sau 30 giây",
                Toast.LENGTH_SHORT).show();
        final Context app = getApplicationContext();
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                clearClipIfStill(app, value);
            }
        }, CLIP_CLEAR_MS);
    }

    static void clearClipIfStill(Context ctx, String value) {
        try {
            ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip()) {
                return;
            }
            ClipData cur = cm.getPrimaryClip();
            CharSequence t = cur != null && cur.getItemCount() > 0 ? cur.getItemAt(0).getText() : null;
            if (t == null || !value.contentEquals(t)) {
                return;
            }
            if (Build.VERSION.SDK_INT >= 28) {
                cm.clearPrimaryClip();
            } else {
                cm.setPrimaryClip(ClipData.newPlainText("", ""));
            }
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "clipboard clear skipped", e);
        }
    }

    private void importCsv(final Uri uri) {
        if (!VeloVault.isUnlocked()) {
            render();
            return;
        }
        VeloVault.runInBackground(new Runnable() {
            @Override
            public void run() {
                String msg;
                try (InputStream in = getContentResolver().openInputStream(uri)) {
                    if (in == null) {
                        throw new IOException("no stream");
                    }
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        bos.write(buf, 0, n);
                        if (bos.size() > 8 * 1024 * 1024) {
                            throw new IOException("too big");
                        }
                    }
                    List<VeloVaultStore.Entry> es = VeloVaultStore.entriesFromCsv(
                            new String(bos.toByteArray(), StandardCharsets.UTF_8), System.currentTimeMillis());
                    if (es.isEmpty()) {
                        msg = "Không tìm thấy mật khẩu nào trong tệp (cần cột url và password)";
                    } else {
                        int added = VeloVault.importAll(VeloVaultActivity.this, es);
                        msg = "Đã nhập " + added + " mật khẩu" + (added < es.size()
                                ? " (" + (es.size() - added) + " đã có sẵn)" : "")
                                + ". Hãy xoá tệp CSV vì nó chứa mật khẩu chưa mã hoá.";
                    }
                } catch (IOException | RuntimeException e) {
                    VeloLog.w(TAG, "csv import failed", e);
                    msg = "Không đọc được tệp CSV";
                }
                final String m = msg;
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        Toast.makeText(VeloVaultActivity.this, m, Toast.LENGTH_LONG).show();
                        renderList();
                    }
                });
            }
        });
    }

    private void toastMain(final String msg) {
        main.post(new Runnable() {
            @Override
            public void run() {
                Toast.makeText(VeloVaultActivity.this, msg, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private int pri() {
        return VeloTheme.textPrimary(this, false);
    }

    private int sec() {
        return VeloTheme.textSecondary(this, false);
    }

    private boolean dark() {
        return VeloTheme.isDark(this, false);
    }

    private int dp(float v) {
        return VeloTheme.dp(this, v);
    }
}
