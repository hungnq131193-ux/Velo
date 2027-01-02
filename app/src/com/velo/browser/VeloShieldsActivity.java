package com.velo.browser;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Set;

/**
 * Material 3 Privacy & Adblock settings screen ("Chặn quảng cáo & trình theo dõi").
 */
public class VeloShieldsActivity extends Activity {

    public static final String EXTRA_PAGE_URL = "active_page_url";

    private TextView blockedCountTv;
    private TextView savedDataTv;
    private TextView rulesInfoTv;
    private TextView modeBadgeTv;
    private LinearLayout siteCardContainer;
    private LinearLayout appBarRef;
    private LinearLayout bodyRef;
    private String activeDomain = "";
    private boolean dark;

    private final Handler uiHandler = new Handler(Looper.getMainLooper());

    public static void launch(Context ctx, String activePageUrl) {
        if (ctx == null) {
            return;
        }
        Intent i = new Intent(ctx, VeloShieldsActivity.class);
        if (!TextUtils.isEmpty(activePageUrl)) {
            i.putExtra(EXTRA_PAGE_URL, activePageUrl);
        }
        if (!(ctx instanceof Activity)) {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        VeloMotion.startActivity(ctx, i);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        VeloMotion.onScreenCreated(this);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        dark = VeloTheme.isDark(this, false);
        Window w = getWindow();
        w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        int bg = VeloTheme.bg(this, false);
        w.setStatusBarColor(bg);
        w.setNavigationBarColor(bg);
        VeloTheme.applySystemBars(w, bg, bg, VeloTheme.isDark(this, false));

        ShieldsEngine.init(this);
        String passedUrl = getIntent() != null ? getIntent().getStringExtra(EXTRA_PAGE_URL) : null;
        if (!TextUtils.isEmpty(passedUrl)) {
            ShieldsEngine.setLastActivePageUrl(passedUrl);
        }
        activeDomain = ShieldsEngine.getLastActiveDomain();

        View content = buildContent();
        setContentView(content);
        WindowInsetsApplier.applyHeaderAndBodyInsets(content, appBarRef, bodyRef);
    }

    private View buildContent() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        VeloGlass.room(root, false).meets(VeloTheme.bg(this, false));

        LinearLayout appBar = new LinearLayout(this);
        appBarRef = appBar;
        appBar.setOrientation(LinearLayout.HORIZONTAL);
        appBar.setGravity(Gravity.CENTER_VERTICAL);
        appBar.setPadding(dp(6), dp(8), dp(16), dp(8));
        appBar.setMinimumHeight(dp(56));

        ImageView backBtn = new ImageView(this);
        backBtn.setImageDrawable(VeloIcons.stroke(this, VeloIcons.BACK, 22, VeloTheme.textPrimary(this, false)));
        int bp = dp(10);
        backBtn.setPadding(bp, bp, bp, bp);
        backBtn.setBackground(VeloTheme.ripple(this, VeloTheme.lit(this, VeloTheme.omniboxBg(this, false)), 22f, VeloTheme.isDark(this, false)));
        backBtn.setContentDescription("Quay lại");
        backBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        appBar.addView(backBtn, new LinearLayout.LayoutParams(dp(44), dp(44)));

        TextView title = VeloTheme.text(this, "Chặn quảng cáo", 19f, VeloTheme.textPrimary(this, false), true);
        title.setPadding(dp(8), 0, 0, 0);
        appBar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(appBar);
        VeloTheme.hairline(root, false);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);

        LinearLayout body = new LinearLayout(this);
        bodyRef = body;
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(16), dp(16), dp(32));

        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setPadding(dp(18), dp(18), dp(18), dp(18));
        hero.setBackground(VeloTheme.panel(this, VeloTheme.accentSoft(this, false), 16f, 0, 0));

        TextView heroLbl = VeloTheme.text(this, "QUẢNG CÁO & TRÌNH THEO DÕI ĐÃ CHẶN", 11f,
                VeloTheme.accent(this, false), true);
        hero.addView(heroLbl);

        blockedCountTv = VeloTheme.text(this, "0", 34f, VeloTheme.accent(this, false), true);
        blockedCountTv.setPadding(0, dp(6), 0, dp(4));
        hero.addView(blockedCountTv);

        savedDataTv = VeloTheme.text(this, "", 12.5f, VeloTheme.textSecondary(this, false), false);
        hero.addView(savedDataTv);
        body.addView(hero);

        siteCardContainer = new LinearLayout(this);
        siteCardContainer.setOrientation(LinearLayout.VERTICAL);
        body.addView(siteCardContainer);
        rebuildActiveSiteCard();

        body.addView(makeSwitchCard("Bật chặn quảng cáo",
                "Chặn mạng quảng cáo, mã theo dõi và biểu ngữ độc hại trên mọi trang.",
                VeloConfig.isShieldsEnabled(this),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton btn, boolean checked) {
                        VeloConfig.setShieldsEnabled(VeloShieldsActivity.this, checked);
                        refreshStatsHeader();
                    }
                }));

        body.addView(makeSwitchCard("Chặn cửa sổ bật lên (Popup / Popunder)",
                "Ngăn trang web tự mở tab quảng cáo hoặc cửa sổ đè lên màn hình.",
                VeloConfig.isBlockPopupsEnabled(this),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton btn, boolean checked) {
                        VeloConfig.setBlockPopupsEnabled(VeloShieldsActivity.this, checked);
                    }
                }));

        body.addView(makeSwitchCard("Chặn trang tự nhảy sang web/ứng dụng khác",
                "Chặn tự động chuyển hướng sang sàn TMĐT, trang quảng cáo hoặc tự mở app ngoài khi không bấm.",
                VeloConfig.isBlockAutoRedirectsEnabled(this),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton btn, boolean checked) {
                        VeloConfig.setBlockAutoRedirectsEnabled(VeloShieldsActivity.this, checked);
                    }
                }));

        // 1.2.9: what a page did when it still jumped, to send to the developer
        LinearLayout logCard = makeCardBox();
        logCard.setOrientation(LinearLayout.VERTICAL);
        logCard.addView(VeloTheme.text(this, "Nhật ký chuyển trang", 15f, VeloTheme.textPrimary(this, false), true));
        TextView logSub = VeloTheme.text(this, "Trang vẫn tự nhảy? Chạm để gửi các lần chuyển trang / cửa sổ gần đây ("
                + VeloJumpLog.size() + " dòng, chỉ lưu tạm trong bộ nhớ).", 12.5f, VeloTheme.textSecondary(this, false), false);
        logSub.setPadding(0, dp(3), 0, 0);
        logCard.addView(logSub);
        logCard.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String ver = "";
                try {
                    ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
                } catch (Exception e) {
                    VeloLog.w("VeloShields", "version", e);
                }
                Intent send = new Intent(Intent.ACTION_SEND);
                send.setType("text/plain");
                send.putExtra(Intent.EXTRA_TEXT, VeloJumpLog.dump(ver));
                try {
                    startActivity(Intent.createChooser(send, "Gửi nhật ký chuyển trang"));
                } catch (RuntimeException e) {
                    VeloLog.w("VeloShields", "share log", e);
                }
            }
        });
        if (VeloGlass.on(this)) {
            body.addView(logCard, cardLayoutParams());
        } else {
            body.addView(logCard);
        }

        LinearLayout modeCard = makeCardBox();
        modeCard.setOrientation(LinearLayout.HORIZONTAL);
        modeCard.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout modeCol = new LinearLayout(this);
        modeCol.setOrientation(LinearLayout.VERTICAL);
        modeCol.addView(VeloTheme.text(this, "Chế độ lọc", 15f, VeloTheme.textPrimary(this, false), true));
        modeBadgeTv = VeloTheme.text(this, "", 12.5f, VeloTheme.textSecondary(this, false), false);
        modeBadgeTv.setPadding(0, dp(3), 0, 0);
        modeCol.addView(modeBadgeTv);
        modeCard.addView(modeCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        modeCard.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showModeSelectorDialog();
            }
        });
        body.addView(modeCard, cardLayoutParams());

        body.addView(makeSwitchCard("Ẩn hộp thoại xin quyền cookie",
                "Tự động ẩn biểu ngữ thông báo cookie phiền phức.",
                VeloConfig.isCookieBlockEnabled(this),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton btn, boolean checked) {
                        VeloConfig.setCookieBlockEnabled(VeloShieldsActivity.this, checked);
                    }
                }));

        body.addView(makeSwitchCard("Xóa mã theo dõi khỏi liên kết",
                "Tự cắt bỏ fbclid, gclid, utm_source khi mở trang.",
                VeloConfig.isCleanUrlsEnabled(this),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton btn, boolean checked) {
                        VeloConfig.setCleanUrlsEnabled(VeloShieldsActivity.this, checked);
                    }
                }));

        LinearLayout listCard = makeCardBox();
        listCard.setOrientation(LinearLayout.VERTICAL);
        listCard.addView(VeloTheme.text(this, "Bộ lọc quảng cáo tiếng Việt (chuẩn + mở rộng)", 15f,
                VeloTheme.textPrimary(this, false), true));
        rulesInfoTv = VeloTheme.text(this, "", 12.5f, VeloTheme.textSecondary(this, false), false);
        rulesInfoTv.setPadding(0, dp(4), 0, dp(12));
        listCard.addView(rulesInfoTv);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView updateBtn = makeButton("Cập nhật bộ lọc", true);
        updateBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                triggerOnlineUpdate();
            }
        });
        btnRow.addView(updateBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        btnRow.addView(new View(this), new LinearLayout.LayoutParams(dp(8), dp(1)));
        TextView customBtn = makeButton("Quy tắc riêng", false);
        customBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showCustomRulesDialog();
            }
        });
        btnRow.addView(customBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        listCard.addView(btnRow);
        body.addView(listCard, cardLayoutParams());

        TextView diagBtn = makeButton("Chạy tự kiểm tra bộ lọc", false);
        diagBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ShieldsMatcher.DiagnosticReport rep = ShieldsEngine.runDiagnostic();
                Toast.makeText(VeloShieldsActivity.this, rep.summary, Toast.LENGTH_LONG).show();
            }
        });
        body.addView(diagBtn, cardLayoutParams());

        TextView disabledBtn = makeButton("Danh sách trang ngoại lệ", false);
        disabledBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showDisabledSitesDialog();
            }
        });
        body.addView(disabledBtn, cardLayoutParams());

        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        refreshStatsHeader();
        return root;
    }

    private void rebuildActiveSiteCard() {
        siteCardContainer.removeAllViews();
        if (TextUtils.isEmpty(activeDomain)) {
            return;
        }
        boolean siteUp = ShieldsEngine.isSiteShieldsEnabled(activeDomain);
        int siteBlocked = ShieldsEngine.getSiteBlockedCount(activeDomain);
        View card = makeSwitchCard(activeDomain,
                siteUp ? ("Đang chặn quảng cáo • " + siteBlocked + " mục trên trang này")
                        : "Đã tạm tắt chặn quảng cáo trên trang này",
                siteUp,
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton btn, boolean checked) {
                        ShieldsEngine.setSiteShieldsEnabled(VeloShieldsActivity.this, activeDomain, checked);
                        rebuildActiveSiteCard();
                    }
                });
        siteCardContainer.addView(card, cardLayoutParams());
    }

    private void refreshStatsHeader() {
        long blocked = ShieldsEngine.getTotalBlockedCount();
        long bytes = ShieldsEngine.getBytesSaved();
        blockedCountTv.setText(String.format(Locale.ROOT, "%,d", Long.valueOf(blocked)));
        savedDataTv.setText("Ước tính tiết kiệm " + formatBytes(bytes) + " dữ liệu mạng");
        modeBadgeTv.setText(VeloConfig.isShieldsAggressive(this) ? "Nghiêm ngặt (chặn tối đa)" : "Tiêu chuẩn (chặn bên thứ ba)");
        long lastUp = ShieldsEngine.getLastUpdateTimeMs(this);
        String upText = lastUp > 0
                ? new SimpleDateFormat("HH:mm dd/MM/yyyy", Locale.ROOT).format(new Date(lastUp))
                : "Bản tích hợp sẵn";
        long loadMs = ShieldsEngine.getLastLoadMs();
        rulesInfoTv.setText(ShieldsEngine.getLoadedRuleCount() + " quy tắc đang hoạt động • Cập nhật: " + upText
                + (loadMs >= 0 ? " • Nạp lúc mở app: " + loadMs + " ms" : ""));
    }

    private void showModeSelectorDialog() {
        String[] items = {"Nghiêm ngặt (chặn tối đa)", "Tiêu chuẩn (chặn bên thứ ba)"};
        int cur = VeloConfig.isShieldsAggressive(this) ? 0 : 1;
        new AlertDialog.Builder(this, VeloTheme.dialogTheme(this))
                .setTitle("Chế độ lọc quảng cáo")
                .setSingleChoiceItems(items, cur, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        VeloConfig.setShieldsAggressive(VeloShieldsActivity.this, which == 0);
                        refreshStatsHeader();
                        d.dismiss();
                    }
                })
                .show();
    }

    private void triggerOnlineUpdate() {
        Toast.makeText(this, "Đang tải bộ lọc mới...", Toast.LENGTH_SHORT).show();
        VeloExecutors.net(new Runnable() {
            @Override
            public void run() {
                final int count = ShieldsEngine.updateListsOnlineSync(VeloShieldsActivity.this);
                uiHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (count > 0) {
                            refreshStatsHeader();
                            Toast.makeText(VeloShieldsActivity.this, "Đã cập nhật " + count + " quy tắc", Toast.LENGTH_SHORT).show();
                        } else {
                            Toast.makeText(VeloShieldsActivity.this, "Không thể tải mới, giữ bộ lọc tích hợp sẵn", Toast.LENGTH_SHORT).show();
                        }
                    }
                });
            }
        });
    }

    private void showCustomRulesDialog() {
        final EditText input = VeloTheme.dialogField(this);
        input.setHint("||ads.example.com^\nexample.com##.ad-box");
        input.setMinLines(6);
        input.setGravity(Gravity.TOP | Gravity.START);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        input.setText(ShieldsEngine.readCustomRules(this));
        int p = dp(14);
        input.setPadding(p, p, p, p);

        new AlertDialog.Builder(this, VeloTheme.dialogTheme(this))
                .setTitle("Quy tắc lọc tùy chỉnh")
                .setView(input)
                .setPositiveButton("Lưu", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        ShieldsEngine.saveCustomRules(VeloShieldsActivity.this, input.getText().toString());
                        refreshStatsHeader();
                        Toast.makeText(VeloShieldsActivity.this, "Đã lưu quy tắc riêng", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("Hủy", null)
                .show();
    }

    private void showDisabledSitesDialog() {
        Set<String> set = ShieldsEngine.getDisabledSites();
        if (set.isEmpty()) {
            Toast.makeText(this, "Không có trang ngoại lệ nào", Toast.LENGTH_SHORT).show();
            return;
        }
        final String[] arr = set.toArray(new String[0]);
        new AlertDialog.Builder(this, VeloTheme.dialogTheme(this))
                .setTitle("Chạm để bật lại chặn quảng cáo")
                .setItems(arr, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        ShieldsEngine.setSiteShieldsEnabled(VeloShieldsActivity.this, arr[which], true);
                        rebuildActiveSiteCard();
                    }
                })
                .setNegativeButton("Đóng", null)
                .show();
    }

    private View makeSwitchCard(String title, String sub, boolean checked,
                                CompoundButton.OnCheckedChangeListener listener) {
        LinearLayout card = makeCardBox();
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(VeloTheme.text(this, title, 15f, VeloTheme.textPrimary(this, false), true));
        TextView s = VeloTheme.text(this, sub, 12.5f, VeloTheme.textSecondary(this, false), false);
        s.setPadding(0, dp(3), dp(8), 0);
        col.addView(s);
        card.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final Switch sw = SettingsKit.cardSwitch(this, false);
        sw.setChecked(checked);
        sw.setOnCheckedChangeListener(listener);
        card.addView(sw);
        card.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sw.setChecked(!sw.isChecked());
            }
        });
        card.setLayoutParams(cardLayoutParams());
        return card;
    }

    private LinearLayout makeCardBox() {
        LinearLayout card = new LinearLayout(this);
        int p = dp(16);
        card.setPadding(p, dp(14), p, dp(14));
        card.setBackground(VeloTheme.panel(this, VeloTheme.surface(this, false),
                14f, 1, VeloTheme.divider(this, false)));
        return card;
    }

    private TextView makeButton(String label, boolean primary) {
        TextView tv = VeloTheme.text(this, label, 13.5f,
                primary ? (dark ? 0xFF041E49 : Color.WHITE) : VeloTheme.textPrimary(this, false), true);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(14), dp(11), dp(14), dp(11));
        tv.setBackground(VeloTheme.panel(this,
                primary ? VeloTheme.accent(this, false) : VeloTheme.surface(this, false),
                22f, primary ? 0 : 1, VeloTheme.divider(this, false)));
        return tv;
    }

    private LinearLayout.LayoutParams cardLayoutParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        return lp;
    }

    private int dp(float v) {
        return VeloTheme.dp(this, v);
    }

    private static String formatBytes(long bytes) {
        if (bytes < 1024L) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024.0) return String.format(Locale.ROOT, "%.1f KB", Double.valueOf(kb));
        double mb = kb / 1024.0;
        if (mb < 1024.0) return String.format(Locale.ROOT, "%.1f MB", Double.valueOf(mb));
        return String.format(Locale.ROOT, "%.2f GB", Double.valueOf(mb / 1024.0));
    }

    @Override
    public void finish() {
        super.finish();
        VeloMotion.onScreenFinished(this);
    }
}
