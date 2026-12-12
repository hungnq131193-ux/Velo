package com.netease.cloudmusic;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.CompoundButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

/**
 * Fullscreen Material 3 Settings screen ("Cài đặt").
 */
public class VeloSettingsActivity extends Activity {

    public static final String EXTRA_INCognito = "incognito";
    public static final String EXTRA_PAGE_URL = "active_page_url";

    private LinearLayout appBarRef;
    private LinearLayout bodyRef;
    private boolean incognito;
    private boolean skipNextResumeRebuild = false;

    public static void launch(Context ctx, boolean incognito, String activePageUrl) {
        if (ctx == null) {
            return;
        }
        Intent i = new Intent(ctx, VeloSettingsActivity.class);
        i.putExtra(EXTRA_INCognito, incognito);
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
        incognito = getIntent() != null && getIntent().getBooleanExtra(EXTRA_INCognito, false);
        Window w = getWindow();
        w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        int bg = VeloTheme.bg(this, incognito);
        w.setStatusBarColor(bg);
        w.setNavigationBarColor(bg);
        VeloTheme.applySystemBars(w, bg, bg, VeloTheme.isDark(this, incognito));

        skipNextResumeRebuild = true;
        refreshContentView();
        VeloMotion.consumeThemeFade(this);
    }

    private void refreshContentView() {
        View content = buildContent();
        setContentView(content);
        WindowInsetsApplier.applyHeaderAndBodyInsets(content, appBarRef, bodyRef);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, android.content.Intent data) {
        if (!VeloDefaultBrowser.onActivityResult(this, requestCode)) {
            super.onActivityResult(requestCode, resultCode, data);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        VeloUpdateManager.resumePendingInstallIfPermitted(this);
        if (skipNextResumeRebuild) {
            skipNextResumeRebuild = false;
            return;
        }
        refreshContentView();
    }

    private View buildContent() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(VeloTheme.bg(this, incognito));

        LinearLayout appBar = new LinearLayout(this);
        appBarRef = appBar;
        appBar.setOrientation(LinearLayout.HORIZONTAL);
        appBar.setGravity(Gravity.CENTER_VERTICAL);
        appBar.setPadding(dp(6), dp(8), dp(16), dp(8));
        appBar.setMinimumHeight(dp(56));

        ImageView backBtn = new ImageView(this);
        backBtn.setImageDrawable(VeloIcons.stroke(this, VeloIcons.BACK, 22, VeloTheme.textPrimary(this, incognito)));
        int bp = dp(10);
        backBtn.setPadding(bp, bp, bp, bp);
        backBtn.setContentDescription("Quay lại");
        backBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        appBar.addView(backBtn, new LinearLayout.LayoutParams(dp(44), dp(44)));

        TextView title = VeloTheme.text(this, "Cài đặt", 19f, VeloTheme.textPrimary(this, incognito), true);
        title.setPadding(dp(8), 0, 0, 0);
        appBar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(appBar);

        View divider = new View(this);
        divider.setBackgroundColor(VeloTheme.divider(this, incognito));
        root.addView(divider, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);

        LinearLayout body = new LinearLayout(this);
        bodyRef = body;
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(16), dp(16), dp(32));

        if (!incognito) {
            body.addView(makeActionCard(VeloIcons.USER,
                    "Tài khoản Google & Đồng bộ hóa",
                    VeloGoogleSyncManager.getSettingsSubtitle(this),
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            VeloGoogleSyncActivity.launch(VeloSettingsActivity.this);
                        }
                    }));
        }

        if (!incognito) {
            body.addView(makeActionCard(VeloIcons.GLOBE, "Trình duyệt mặc định",
                    VeloDefaultBrowser.subtitle(this), new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            VeloDefaultBrowser.request(VeloSettingsActivity.this);
                        }
                    }));
        }

        body.addView(makeActionCard(VeloIcons.SEARCH,
                "Công cụ tìm kiếm",
                VeloConfig.SEARCH_LABELS[VeloConfig.getSearchEngineIndex(this)],
                new View.OnClickListener() {
                    @Override
                    public void onClick(final View cardView) {
                        new AlertDialog.Builder(VeloSettingsActivity.this)
                                .setTitle("Công cụ tìm kiếm trên thanh địa chỉ")
                                .setSingleChoiceItems(VeloConfig.SEARCH_LABELS, VeloConfig.getSearchEngineIndex(VeloSettingsActivity.this),
                                        new DialogInterface.OnClickListener() {
                                            @Override
                                            public void onClick(DialogInterface dlg, int which) {
                                                VeloConfig.setSearchEngineIndex(VeloSettingsActivity.this, which);
                                                if (cardView.getTag() instanceof TextView) {
                                                    ((TextView) cardView.getTag()).setText(
                                                            VeloConfig.SEARCH_LABELS[VeloConfig.getSearchEngineIndex(VeloSettingsActivity.this)]);
                                                }
                                                dlg.dismiss();
                                            }
                                        })
                                .show();
                    }
                }));

        if (!incognito) {
            body.addView(makeActionCard(VeloIcons.LOCK,
                    "Mật khẩu",
                    VeloVault.isSetUp(this) ? (VeloVault.isUnlocked() ? "Kho đang mở" : "Kho đã khoá • mở bằng vân tay")
                            : "Lưu và tự điền mật khẩu, mã hoá trên máy",
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            VeloVaultActivity.launch(VeloSettingsActivity.this);
                        }
                    }));
        }

        body.addView(makeActionCard(VeloIcons.PLAY,
                "Hiệu ứng chuyển động",
                VeloConfig.MOTION_LABELS[VeloConfig.getMotionMode(this)],
                new View.OnClickListener() {
                    @Override
                    public void onClick(final View cardView) {
                        new AlertDialog.Builder(VeloSettingsActivity.this)
                                .setTitle("Hiệu ứng chuyển động")
                                .setSingleChoiceItems(VeloConfig.MOTION_LABELS, VeloConfig.getMotionMode(VeloSettingsActivity.this),
                                        new DialogInterface.OnClickListener() {
                                            @Override
                                            public void onClick(DialogInterface dlg, int which) {
                                                VeloConfig.setMotionMode(VeloSettingsActivity.this, which);
                                                if (cardView.getTag() instanceof TextView) {
                                                    ((TextView) cardView.getTag()).setText(VeloConfig.MOTION_LABELS[which]);
                                                }
                                                dlg.dismiss();
                                            }
                                        })
                                .show();
                    }
                }));

        final String[] themeNames = {"Theo hệ thống", "Sáng", "Tối"};
        body.addView(makeActionCard(VeloIcons.SUN,
                "Giao diện",
                themeNames[Math.max(0, Math.min(2, VeloConfig.getThemeMode(this)))],
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        new AlertDialog.Builder(VeloSettingsActivity.this)
                                .setTitle("Giao diện")
                                .setSingleChoiceItems(themeNames, VeloConfig.getThemeMode(VeloSettingsActivity.this),
                                        new DialogInterface.OnClickListener() {
                                            @Override
                                            public void onClick(DialogInterface dlg, int which) {
                                                VeloConfig.setThemeMode(VeloSettingsActivity.this, which);
                                                dlg.dismiss();
                                                VeloMotion.recreateWithFade(VeloSettingsActivity.this);
                                            }
                                        })
                                .show();
                    }
                }));

        body.addView(makeSwitchCard("Làm tối trang web",
                "Tắt: trang giữ màu gốc của nó (dễ đọc nhất). Bật: tự làm tối cả các trang không có giao diện tối.",
                VeloConfig.isWebDarkForced(this),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        VeloConfig.setWebDarkForced(VeloSettingsActivity.this, checked);
                    }
                }));

        body.addView(makeSwitchCard("Màu thanh theo trang web",
                "Thanh địa chỉ, thanh công cụ và thanh trạng thái đổi màu mượt theo màu của trang đang xem.",
                VeloConfig.isPageTint(this),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        VeloConfig.setPageTint(VeloSettingsActivity.this, checked);
                    }
                }));

        body.addView(makeSwitchCard("Hiệu ứng ánh sáng động",
                "Ánh sáng phản hồi theo ngón tay: viền thanh địa chỉ khi gõ, tia tải trang, vuốt đổi tab, kéo làm mới, trang chủ và video. Tự tắt khi hệ thống tắt hoạt ảnh.",
                VeloConfig.isPhotonFx(this),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        VeloConfig.setPhotonFx(VeloSettingsActivity.this, checked);
                    }
                }));

        body.addView(makeSwitchCard("Hiện nút Quay lại trên thanh địa chỉ",
                "Tắt: dùng cử chỉ / phím Quay lại của hệ thống; giữ ô địa chỉ để xem lịch sử của tab. Thanh tách đôi luôn có nút Quay lại.",
                VeloConfig.isShowBackButton(this),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        VeloConfig.setShowBackButton(VeloSettingsActivity.this, checked);
                    }
                }));

        body.addView(makeSwitchCard("Tự ẩn thanh địa chỉ khi đọc trang",
                "Cuộn xuống: thanh trượt đi, chỉ còn một đảo nhỏ ghi tên trang và số tab; chạm vào đảo hoặc vuốt lên để hiện lại.",
                VeloConfig.isAutoHideBars(this),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        VeloConfig.setAutoHideBars(VeloSettingsActivity.this, checked);
                    }
                }));

        body.addView(makeActionCard(VeloIcons.VIDEO,
                "Chất lượng YouTube",
                VeloYoutubeHd.LABELS[Math.max(0, Math.min(VeloYoutubeHd.LABELS.length - 1,
                        VeloConfig.getYoutubeQuality(this)))],
                new View.OnClickListener() {
                    @Override
                    public void onClick(final View cardView) {
                        new AlertDialog.Builder(VeloSettingsActivity.this)
                                .setTitle("Chất lượng YouTube (dữ liệu di động tối đa 720p)")
                                .setSingleChoiceItems(VeloYoutubeHd.LABELS, VeloConfig.getYoutubeQuality(VeloSettingsActivity.this),
                                        new DialogInterface.OnClickListener() {
                                            @Override
                                            public void onClick(DialogInterface dlg, int which) {
                                                VeloConfig.setYoutubeQuality(VeloSettingsActivity.this, which);
                                                if (cardView.getTag() instanceof TextView) {
                                                    ((TextView) cardView.getTag()).setText(VeloYoutubeHd.LABELS[which]);
                                                }
                                                dlg.dismiss();
                                            }
                                        })
                                .show();
                    }
                }));

        body.addView(makeSwitchCard("YouTube như ứng dụng",
                "Ẩn thanh địa chỉ khi xem YouTube, thanh trạng thái theo màu YouTube. Thanh dưới vẫn có Tìm kiếm, Tab và Menu.",
                VeloConfig.isYoutubeAppMode(this),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        VeloConfig.setYoutubeAppMode(VeloSettingsActivity.this, checked);
                    }
                }));

        final String[] trLabels = VeloTranslator.TARGET_LABELS;
        body.addView(makeActionCard(VeloIcons.TRANSLATE,
                "Ngôn ngữ dịch trang",
                VeloTranslator.labelFor(VeloConfig.getTranslateTarget(this)),
                new View.OnClickListener() {
                    @Override
                    public void onClick(final View cardView) {
                        int cur = 0;
                        String code = VeloConfig.getTranslateTarget(VeloSettingsActivity.this);
                        for (int i = 0; i < VeloTranslator.TARGET_CODES.length; i++) {
                            if (VeloTranslator.TARGET_CODES[i].equals(code)) cur = i;
                        }
                        new AlertDialog.Builder(VeloSettingsActivity.this)
                                .setTitle("Dịch trang sang")
                                .setSingleChoiceItems(trLabels, cur, new DialogInterface.OnClickListener() {
                                    @Override
                                    public void onClick(DialogInterface dlg, int which) {
                                        VeloConfig.setTranslateTarget(VeloSettingsActivity.this,
                                                VeloTranslator.TARGET_CODES[which]);
                                        if (cardView.getTag() instanceof TextView) {
                                            ((TextView) cardView.getTag()).setText(trLabels[which]);
                                        }
                                        dlg.dismiss();
                                    }
                                })
                                .show();
                    }
                }));

        body.addView(makeActionCard(VeloIcons.MONITOR,
                "Vị trí thanh công cụ",
                VeloConfig.TOOLBAR_POSITION_LABELS[VeloConfig.getToolbarPositionIndex(this)],
                new View.OnClickListener() {
                    @Override
                    public void onClick(final View cardView) {
                        new AlertDialog.Builder(VeloSettingsActivity.this)
                                .setTitle("Vị trí thanh địa chỉ & công cụ")
                                .setSingleChoiceItems(VeloConfig.TOOLBAR_POSITION_LABELS,
                                        VeloConfig.getToolbarPositionIndex(VeloSettingsActivity.this),
                                        new DialogInterface.OnClickListener() {
                                            @Override
                                            public void onClick(DialogInterface dlg, int which) {
                                                VeloConfig.setToolbarLayout(VeloSettingsActivity.this, which);
                                                if (cardView.getTag() instanceof TextView) {
                                                    ((TextView) cardView.getTag()).setText(
                                                            VeloConfig.TOOLBAR_POSITION_LABELS[VeloConfig.getToolbarPositionIndex(VeloSettingsActivity.this)]);
                                                }
                                                dlg.dismiss();
                                            }
                                        })
                                .show();
                    }
                }));

        body.addView(makeSwitchCard("Thanh công cụ nổi trên video",
                "Hiện nút PiP, thu nhỏ, toàn màn hình khi chạm vào video.",
                VeloConfig.isVideoBarEnabled(this),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        VeloConfig.setVideoBarEnabled(VeloSettingsActivity.this, checked);
                    }
                }));

        body.addView(makeSwitchCard("Phát âm thanh nền khi tắt màn hình",
                "Video vẫn phát khi bạn rời ứng dụng.",
                VeloConfig.isBgPlayEnabled(this),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        VeloConfig.setBgPlayEnabled(VeloSettingsActivity.this, checked);
                    }
                }));

        body.addView(makeSwitchCard("Mặc định mở trang web cho máy tính",
                "Yêu cầu trang web hiển thị bố cục desktop.",
                VeloConfig.isDesktopDefault(this),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        VeloConfig.setDesktopDefault(VeloSettingsActivity.this, checked);
                    }
                }));

        body.addView(makeSwitchCard("Chặn cửa sổ bật lên (Popup / Popunder)",
                "Ngăn trang web tự mở tab quảng cáo mới ngoài ý muốn.",
                VeloConfig.isBlockPopupsEnabled(this),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        VeloConfig.setBlockPopupsEnabled(VeloSettingsActivity.this, checked);
                    }
                }));

        body.addView(makeSwitchCard("Chặn trang tự nhảy sang web/ứng dụng khác",
                "Ngăn trang tự chuyển hướng sang quảng cáo hoặc tự mở app ngoài khi chưa cho phép.",
                VeloConfig.isBlockAutoRedirectsEnabled(this),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        VeloConfig.setBlockAutoRedirectsEnabled(VeloSettingsActivity.this, checked);
                    }
                }));

        body.addView(makeActionCard(VeloIcons.SHIELD, "Chặn quảng cáo & quyền riêng tư",
                "Quản lý bộ lọc quảng cáo, cookie và trình theo dõi", new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        String url = getIntent() != null ? getIntent().getStringExtra(EXTRA_PAGE_URL) : null;
                        VeloShieldsActivity.launch(VeloSettingsActivity.this, incognito ? null : url);
                    }
                }));

        body.addView(makeActionCard(VeloIcons.DNS, "Sử dụng DNS bảo mật (DoH)",
                VeloDnsVpnService.getSecureDnsSubtitle(this) + " • Chỉ chạy khi mở ứng dụng",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        VeloSecureDnsActivity.launch(VeloSettingsActivity.this);
                    }
                }));

        body.addView(makeActionCard(VeloIcons.DOWNLOAD, "Tệp đã tải xuống",
                "Xem và mở các tệp, hình ảnh, video đã tải về", new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        VeloDownloadsActivity.launch(VeloSettingsActivity.this, incognito);
                    }
                }));

        body.addView(makeActionCard(VeloIcons.HOME, "Thêm biểu tượng Velo ra màn hình chính",
                "Dùng khi chủ đề của máy hiện biểu tượng ứng dụng khác cho Velo", new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        VeloHomeShortcut.requestPin(VeloSettingsActivity.this);
                    }
                }));

        String verName = VeloUpdateManager.getCurrentInstalledVersion(this);
        body.addView(makeActionCard(VeloIcons.REFRESH, "Cập nhật ứng dụng (OTA từ GitHub)",
                "Phiên bản hiện tại: v" + verName + " • Chạm để kiểm tra bản mới",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        VeloUpdateManager.checkForUpdatesInteractive(VeloSettingsActivity.this);
                    }
                }));

        TextView about = VeloTheme.text(this, "Velo Browser " + verName + " • com.netease.cloudmusic", 12f,
                VeloTheme.textSecondary(this, incognito), false);
        about.setGravity(Gravity.CENTER);
        about.setPadding(0, dp(20), 0, dp(4));
        body.addView(about);

        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return root;
    }

    private View makeActionCard(String iconPath, String title, String subtitle,
                                View.OnClickListener listener) {
        LinearLayout card = makeCardBox();
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);

        ImageView ic = new ImageView(this);
        ic.setImageDrawable(VeloIcons.chipLayer(this, iconPath, 36, 8,
                VeloTheme.accent(this, incognito), VeloTheme.accentSoft(this, incognito)));
        card.addView(ic, new LinearLayout.LayoutParams(dp(36), dp(36)));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(14), 0, dp(8), 0);
        col.addView(VeloTheme.text(this, title, 15f, VeloTheme.textPrimary(this, incognito), true));
        if (!TextUtils.isEmpty(subtitle)) {
            TextView s = VeloTheme.text(this, subtitle, 12.5f, VeloTheme.textSecondary(this, incognito), false);
            s.setPadding(0, dp(3), 0, 0);
            col.addView(s);
            card.setTag(s);
        }
        card.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        card.setOnClickListener(listener);
        card.setLayoutParams(cardLayoutParams());
        return card;
    }

    private View makeSwitchCard(String title, String sub, boolean checked,
                                CompoundButton.OnCheckedChangeListener listener) {
        LinearLayout card = makeCardBox();
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(VeloTheme.text(this, title, 15f, VeloTheme.textPrimary(this, incognito), true));
        TextView s = VeloTheme.text(this, sub, 12.5f, VeloTheme.textSecondary(this, incognito), false);
        s.setPadding(0, dp(3), dp(8), 0);
        col.addView(s);
        card.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final Switch sw = new Switch(this);
        sw.setChecked(checked);
        int acc = VeloTheme.accent(this, incognito);
        int[][] st = {{android.R.attr.state_checked}, {}};
        sw.setThumbTintList(new android.content.res.ColorStateList(st,
                new int[]{acc, VeloTheme.isDark(this, incognito) ? 0xFFB9BDC7 : 0xFFFFFFFF}));
        sw.setTrackTintList(new android.content.res.ColorStateList(st,
                new int[]{(acc & 0x00FFFFFF) | 0x66000000, VeloTheme.isDark(this, incognito) ? 0xFF4A4D55 : 0xFFC9CDD6}));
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
        card.setBackground(VeloTheme.ripple(this, VeloTheme.surface(this, incognito), 18f,
                VeloTheme.isDark(this, incognito)));
        return card;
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

    @Override
    public void finish() {
        super.finish();
        VeloMotion.onScreenFinished(this);
    }
}
