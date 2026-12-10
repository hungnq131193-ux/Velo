package com.netease.cloudmusic;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.CompoundButton;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Google Account Sign-In, Reliable Sign-Out / Switch Account, and Automatic Two-Way Google Drive Cloud Sync.
 */
public class VeloGoogleSyncActivity extends Activity {

    private static final String TAG = "VeloGoogleSyncUI";
    private static final String GOOGLE_DRIVE_PKG = "com.google.android.apps.docs";
    private static final int REQ_BIND_NEW_DRIVE_SYNC = 5201;
    private static final int REQ_RESTORE_EXISTING_DRIVE_SYNC = 5202;

    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private BrowserStorage storage;
    private LinearLayout rootColumn;
    private LinearLayout appBarRef;
    private TextView appBarTitle;
    private TextView appBarDoneBtn;
    private ScrollView dashboardScroll;
    private LinearLayout bodyRef;
    private FrameLayout loginWebContainer;
    private ProgressBar loginProgress;
    private WebView loginWebView;
    private WebView hiddenLogoutWebView;
    private boolean sawSignInPromptPage = false;

    public static void launch(Context ctx) {
        if (ctx == null) {
            return;
        }
        Intent i = new Intent(ctx, VeloGoogleSyncActivity.class);
        if (!(ctx instanceof Activity)) {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        ctx.startActivity(i);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        storage = new BrowserStorage(getFilesDir());

        Window w = getWindow();
        w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        int bg = VeloTheme.bg(this, false);
        w.setStatusBarColor(bg);
        w.setNavigationBarColor(bg);
        VeloTheme.applySystemBars(w, bg, bg, VeloTheme.isDark(this, false));

        View root = buildLayout();
        setContentView(root);
        WindowInsetsApplier.applyHeaderAndBodyInsets(root, appBarRef, bodyRef);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (loginWebContainer != null && loginWebContainer.getVisibility() != View.VISIBLE) {
            rebuildDashboardCards();
        }
        if (VeloGoogleSyncManager.isGoogleSignedIn(this)) {
            VeloGoogleSyncManager.refreshAccountEmailAsync(this, null, false, new VeloGoogleSyncManager.EmailCallback() {
                @Override
                public void onEmail(String email) {
                    if (!isFinishing() && loginWebContainer.getVisibility() != View.VISIBLE) {
                        rebuildDashboardCards();
                    }
                }
            });
        }
    }

    private View buildLayout() {
        rootColumn = new LinearLayout(this);
        rootColumn.setOrientation(LinearLayout.VERTICAL);
        rootColumn.setBackgroundColor(VeloTheme.bg(this, false));

        LinearLayout appBar = new LinearLayout(this);
        appBarRef = appBar;
        appBar.setOrientation(LinearLayout.HORIZONTAL);
        appBar.setGravity(Gravity.CENTER_VERTICAL);
        appBar.setPadding(dp(6), dp(8), dp(12), dp(8));
        appBar.setMinimumHeight(dp(56));

        ImageView backBtn = new ImageView(this);
        backBtn.setImageDrawable(VeloIcons.stroke(this, VeloIcons.BACK, 22, VeloTheme.textPrimary(this, false)));
        int bp = dp(10);
        backBtn.setPadding(bp, bp, bp, bp);
        backBtn.setContentDescription("Quay lại");
        backBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (loginWebContainer.getVisibility() == View.VISIBLE) {
                    finalizeIfAuthenticatedOrClose();
                } else {
                    finish();
                }
            }
        });
        appBar.addView(backBtn, new LinearLayout.LayoutParams(dp(44), dp(44)));

        appBarTitle = VeloTheme.text(this, "Tài khoản Google & Đồng bộ", 18.5f,
                VeloTheme.textPrimary(this, false), true);
        appBarTitle.setPadding(dp(8), 0, dp(8), 0);
        appBarTitle.setSingleLine(true);
        appBarTitle.setEllipsize(TextUtils.TruncateAt.END);
        appBar.addView(appBarTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        appBarDoneBtn = VeloTheme.text(this, "Hoàn tất", 14f, VeloTheme.accent(this, false), true);
        appBarDoneBtn.setPadding(dp(12), dp(8), dp(12), dp(8));
        appBarDoneBtn.setVisibility(View.GONE);
        appBarDoneBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finalizeIfAuthenticatedOrClose();
            }
        });
        appBar.addView(appBarDoneBtn);
        rootColumn.addView(appBar);

        View divider = new View(this);
        divider.setBackgroundColor(VeloTheme.divider(this, false));
        rootColumn.addView(divider, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));

        dashboardScroll = new ScrollView(this);
        dashboardScroll.setFillViewport(true);
        bodyRef = new LinearLayout(this);
        bodyRef.setOrientation(LinearLayout.VERTICAL);
        bodyRef.setPadding(dp(16), dp(16), dp(16), dp(32));
        dashboardScroll.addView(bodyRef);
        rootColumn.addView(dashboardScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        loginWebContainer = new FrameLayout(this);
        loginWebContainer.setVisibility(View.GONE);
        loginProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        loginProgress.setMax(100);
        if (loginProgress.getProgressDrawable() != null) {
            loginProgress.getProgressDrawable().setColorFilter(VeloTheme.accent(this, false), PorterDuff.Mode.SRC_IN);
        }
        rootColumn.addView(loginWebContainer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        rebuildDashboardCards();
        return rootColumn;
    }

    private void rebuildDashboardCards() {
        bodyRef.removeAllViews();
        final boolean signedIn = VeloGoogleSyncManager.isGoogleSignedIn(this);
        final boolean cloudBound = VeloGoogleSyncManager.hasBoundCloudDriveUri(this);
        String email = VeloGoogleSyncManager.getAccountEmail(this);
        boolean dark = VeloTheme.isDark(this, false);

        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setPadding(dp(18), dp(18), dp(18), dp(18));
        hero.setBackground(VeloTheme.rounded(this, VeloTheme.accentSoft(this, false), 16f, 0, 0));

        LinearLayout headRow = new LinearLayout(this);
        headRow.setOrientation(LinearLayout.HORIZONTAL);
        headRow.setGravity(Gravity.CENTER_VERTICAL);

        ImageView avatar = new ImageView(this);
        avatar.setImageDrawable(VeloIcons.chipLayer(this, VeloIcons.USER, 44, 11,
                VeloTheme.accent(this, false), VeloTheme.surface(this, false)));
        headRow.addView(avatar, new LinearLayout.LayoutParams(dp(44), dp(44)));

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setPadding(dp(12), 0, 0, 0);
        String headTitle = signedIn
                ? (!TextUtils.isEmpty(email) ? email : "Đã đăng nhập tài khoản Google")
                : "Chưa đăng nhập tài khoản Google";
        titleCol.addView(VeloTheme.text(this, headTitle, 16f, VeloTheme.textPrimary(this, false), true));

        long lastCloud = VeloGoogleSyncManager.getLastCloudSyncTimeMs(this);
        long lastLocal = VeloGoogleSyncManager.getLastSyncTimeMs(this);
        String syncSub;
        if (cloudBound) {
            String timeTxt = lastCloud > 0L
                    ? new SimpleDateFormat("HH:mm dd/MM/yyyy", Locale.ROOT).format(new Date(lastCloud))
                    : "vừa liên kết";
            syncSub = "Đám mây Google Drive: Đang tự động đồng bộ (" + timeTxt + ")";
        } else if (signedIn) {
            String timeTxt = lastLocal > 0L
                    ? (" • Gần nhất: " + new SimpleDateFormat("HH:mm dd/MM", Locale.ROOT).format(new Date(lastLocal)))
                    : "";
            syncSub = "Đã đồng bộ tìm kiếm Google" + timeTxt
                    + "\nHãy bật \"Tự động đồng bộ Google Drive\" bên dưới để mang lịch sử & dấu trang khi đổi máy.";
        } else {
            syncSub = "Đăng nhập Google để đồng bộ lịch sử tìm kiếm và liên kết Google Drive chuyển dữ liệu khi đổi máy.";
        }
        TextView subTv = VeloTheme.text(this, syncSub, 12.5f, VeloTheme.textSecondary(this, false), false);
        subTv.setPadding(0, dp(4), 0, 0);
        titleCol.addView(subTv);
        headRow.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        hero.addView(headRow);

        TextView primaryBtn = VeloTheme.text(this,
                signedIn
                        ? (cloudBound ? "Đồng bộ 2 chiều ngay bây giờ" : "Bật tự động đồng bộ lên Google Drive")
                        : "Đăng nhập bằng tài khoản Google",
                14f, dark ? 0xFF041E49 : Color.WHITE, true);
        primaryBtn.setGravity(Gravity.CENTER);
        primaryBtn.setPadding(dp(16), dp(12), dp(16), dp(12));
        primaryBtn.setBackground(VeloTheme.rounded(this, VeloTheme.accent(this, false), 22f, 0, 0));
        LinearLayout.LayoutParams pblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pblp.topMargin = dp(14);
        primaryBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!signedIn) {
                    openEmbeddedGoogleSignIn(false);
                } else if (!cloudBound) {
                    launchBindNewGoogleDriveFile();
                } else {
                    triggerManualCloudSync();
                }
            }
        });
        hero.addView(primaryBtn, pblp);
        bodyRef.addView(hero);

        // Cross-device cloud sync cards (clear, honest, 1-tap automatic)
        bodyRef.addView(makeActionCard(VeloIcons.DOWNLOAD,
                cloudBound
                        ? "Tự động đồng bộ Google Drive: ĐANG BẬT"
                        : "Bật tự động đồng bộ lên Google Drive (Khi đổi máy)",
                cloudBound
                        ? "Lịch sử duyệt web, tìm kiếm & dấu trang tự động lưu ngầm vào Google Drive. Chạm để chọn tệp mới."
                        : "Chọn Google Drive 1 lần duy nhất — mọi trang web & dấu trang mới sẽ tự động lưu lên đám mây Google của bạn.",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        launchBindNewGoogleDriveFile();
                    }
                }));

        bodyRef.addView(makeActionCard(VeloIcons.REFRESH,
                "Khôi phục & Đồng bộ từ máy cũ (Google Drive)",
                "Khi sang điện thoại mới: chọn tệp velo-google-sync.json trên Google Drive để lấy lại toàn bộ lịch sử, dấu trang & đồng bộ tiếp.",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        launchRestoreAndBindExistingDriveFile();
                    }
                }));

        bodyRef.addView(makeSwitchCard("Đồng bộ lịch sử tìm kiếm & gợi ý Google",
                "Đồng bộ từ khóa tìm kiếm trên mọi thiết bị qua tài khoản Google (Web & App Activity) ngay trên thanh địa chỉ.",
                VeloGoogleSyncManager.isSyncSearchEnabled(this),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                        VeloGoogleSyncManager.setSyncSearchEnabled(VeloGoogleSyncActivity.this, isChecked);
                    }
                }));

        bodyRef.addView(makeSwitchCard("Tự động đồng bộ lịch sử duyệt web & dấu trang",
                "Tự động cập nhật lịch sử truy cập, dấu trang và lối tắt lên tệp đồng bộ Google Drive khi lướt web.",
                VeloGoogleSyncManager.isSyncHistoryEnabled(this),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                        VeloGoogleSyncManager.setSyncHistoryEnabled(VeloGoogleSyncActivity.this, isChecked);
                        if (isChecked) {
                            VeloGoogleSyncManager.syncCloudDriveAsync(VeloGoogleSyncActivity.this, storage);
                        }
                    }
                }));

        bodyRef.addView(makeActionCard(VeloIcons.CLOCK,
                "Xem nhật ký tìm kiếm Google (My Activity)",
                "Mở trang quản lý toàn bộ lịch sử tìm kiếm trên tài khoản Google của bạn",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        openUrlInMainBrowser(VeloGoogleSyncManager.GOOGLE_MY_ACTIVITY_SEARCH_URL);
                    }
                }));

        if (signedIn) {
            bodyRef.addView(makeActionCard(VeloIcons.USER,
                    "Đổi sang tài khoản Google khác",
                    "Đăng xuất phiên Google cũ và mở màn hình đăng nhập tài khoản Google mới",
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            VeloGoogleSyncManager.signOutGoogle(VeloGoogleSyncActivity.this);
                            openEmbeddedGoogleSignIn(true);
                        }
                    }));

            bodyRef.addView(makeActionCard(VeloIcons.DELETE,
                    "Đăng xuất tài khoản Google",
                    "Xóa hoàn toàn phiên đăng nhập Google hiện tại khỏi trình duyệt (giữ nguyên lịch sử trên máy)",
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            confirmSignOut();
                        }
                    }));
        }
    }

    private void triggerManualCloudSync() {
        Toast.makeText(this, "Đang đồng bộ 2 chiều với Google Drive...", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final boolean cloudOk = VeloGoogleSyncManager.syncNowBlocking(VeloGoogleSyncActivity.this, storage);
                final int histCount = storage.loadHistory().size();
                final int bmCount = storage.loadBookmarks().size();
                uiHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing()) return;
                        rebuildDashboardCards();
                        String msg = cloudOk
                                ? ("Đã đồng bộ Google Drive (" + histCount + " lịch sử, " + bmCount + " dấu trang)")
                                : ("Đã lưu bản đồng bộ (" + histCount + " lịch sử, " + bmCount + " dấu trang)");
                        Toast.makeText(VeloGoogleSyncActivity.this, msg, Toast.LENGTH_SHORT).show();
                    }
                });
            }
        }, "VeloManualCloudSync").start();
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void openEmbeddedGoogleSignIn(final boolean switchAccount) {
        sawSignInPromptPage = false;
        appBarTitle.setText(switchAccount ? "Đổi tài khoản Google" : "Đăng nhập Google");
        appBarDoneBtn.setVisibility(View.VISIBLE);
        dashboardScroll.setVisibility(View.GONE);
        loginWebContainer.setVisibility(View.VISIBLE);
        loginWebContainer.removeAllViews();

        WebView wv = new WebView(this);
        loginWebView = wv;
        if (switchAccount) {
            wv.clearCache(true);
            wv.clearHistory();
        }
        WebSettings s = wv.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setUserAgentString(UrlClassifier.buildCleanMobileUserAgent(s.getUserAgentString()));
        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(wv, true);

        final String ua = s.getUserAgentString();
        final String uaShim = VeloGoogleSyncManager.buildUaDataShim(ua);
        VeloWebViewCompat.prepareForGoogleSignIn(wv, ua);
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            s.setAlgorithmicDarkeningAllowed(false);
        }
        wv.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                if (newProgress >= 100) {
                    loginProgress.setVisibility(View.GONE);
                } else {
                    loginProgress.setVisibility(View.VISIBLE);
                    loginProgress.setProgress(Math.max(10, newProgress));
                }
                if (newProgress >= 10 && newProgress < 100) {
                    view.evaluateJavascript(uaShim, null);
                }
            }
        });
        wv.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String u = request != null && request.getUrl() != null ? request.getUrl().toString() : "";
                // Only web pages load inside the sign-in screen (no intent:// or app-store jumps).
                return !(u.startsWith("https://") || u.startsWith("http://"));
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                loginProgress.setVisibility(View.VISIBLE);
                view.evaluateJavascript(uaShim, null);
                if (url != null && (url.contains("ServiceLogin") || url.contains("signin")
                        || url.contains("AccountChooser") || url.contains("AddSession"))) {
                    sawSignInPromptPage = true;
                }
            }

            @Override
            public void onPageCommitVisible(WebView view, String url) {
                view.evaluateJavascript(uaShim, null);
            }

            @Override
            public void onPageFinished(final WebView view, final String url) {
                CookieManager.getInstance().flush();
                view.evaluateJavascript(uaShim, null);
                String host = UrlClassifier.extractHost(url);
                boolean stillSigningIn = "accounts.google.com".equals(host)
                        && url != null && !url.contains("velo_login=1");
                if (stillSigningIn) {
                    if (url.contains("ServiceLogin") || url.contains("signin") || url.contains("AccountChooser")
                            || url.contains("AddSession") || url.contains("Logout")) {
                        sawSignInPromptPage = true;
                    }
                    return;
                }
                if (!VeloGoogleSyncManager.hasGoogleAuthCookies(VeloGoogleSyncManager.readGoogleCookieHeader())) {
                    return;
                }
                if (switchAccount && !sawSignInPromptPage) {
                    return;
                }
                completeSignInIfReady(ua);
            }
        });

        loginWebContainer.addView(wv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        loginWebContainer.addView(loginProgress, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(3), Gravity.TOP));
        wv.loadUrl(switchAccount
                ? VeloGoogleSyncManager.GOOGLE_SWITCH_ACCOUNT_URL
                : VeloGoogleSyncManager.GOOGLE_SIGNIN_URL);
    }

    private boolean signInCompleting = false;

    /** Confirms the session with Google (account e-mail) and closes the sign-in screen. */
    private void completeSignInIfReady(String ua) {
        if (signInCompleting) {
            return;
        }
        signInCompleting = true;
        VeloGoogleSyncManager.refreshAccountEmailAsync(this, ua, true, new VeloGoogleSyncManager.EmailCallback() {
            @Override
            public void onEmail(String email) {
                signInCompleting = false;
                if (isFinishing() || loginWebView == null) {
                    return;
                }
                if (TextUtils.isEmpty(email)) {
                    // Cookies exist but Google does not list an account yet (e.g. 2-step page pending).
                    return;
                }
                VeloGoogleSyncManager.markFreshGoogleSignIn(VeloGoogleSyncActivity.this, email);
                VeloGoogleSyncManager.restoreLocalAccountSnapshotIfAvailable(VeloGoogleSyncActivity.this, storage);
                VeloGoogleSyncManager.syncCloudDriveAsync(VeloGoogleSyncActivity.this, storage);
                Toast.makeText(VeloGoogleSyncActivity.this, "Đã đăng nhập " + email, Toast.LENGTH_LONG).show();
                closeEmbeddedSignIn();
                if (!VeloGoogleSyncManager.hasBoundCloudDriveUri(VeloGoogleSyncActivity.this)) {
                    offerDriveSyncSetup();
                }
            }
        });
    }

    private void offerDriveSyncSetup() {
        new AlertDialog.Builder(this)
                .setTitle("Bật đồng bộ qua Google Drive?")
                .setMessage("Velo lưu lịch sử, dấu trang và lối tắt vào một tệp trong Google Drive của bạn để "
                        + "mang sang máy khác.\n\n• Máy đầu tiên: chọn \"Tạo tệp mới\".\n"
                        + "• Máy mới: chọn \"Dùng tệp có sẵn\" rồi chọn velo-google-sync.json.")
                .setPositiveButton("Tạo tệp mới", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        launchBindNewGoogleDriveFile();
                    }
                })
                .setNeutralButton("Dùng tệp có sẵn", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        launchRestoreAndBindExistingDriveFile();
                    }
                })
                .setNegativeButton("Để sau", null)
                .show();
    }

    private void finalizeIfAuthenticatedOrClose() {
        CookieManager.getInstance().flush();
        if (VeloGoogleSyncManager.hasGoogleAuthCookies(VeloGoogleSyncManager.readGoogleCookieHeader())) {
            VeloGoogleSyncManager.markFreshGoogleSignIn(this, VeloGoogleSyncManager.getAccountEmail(this));
            VeloGoogleSyncManager.refreshAccountEmailAsync(this, null, true, new VeloGoogleSyncManager.EmailCallback() {
                @Override
                public void onEmail(String email) {
                    if (!isFinishing()) {
                        rebuildDashboardCards();
                    }
                }
            });
            VeloGoogleSyncManager.syncCloudDriveAsync(this, storage);
        }
        closeEmbeddedSignIn();
    }

    private static String cleanJsString(String raw) {
        if (raw == null || raw.length() < 2 || "null".equals(raw)) {
            return "";
        }
        String s = raw.trim();
        if (s.startsWith("\"") && s.endsWith("\"")) {
            s = s.substring(1, s.length() - 1);
        }
        return s.trim();
    }

    private void closeEmbeddedSignIn() {
        if (loginWebView != null) {
            loginWebView.stopLoading();
            loginWebContainer.removeAllViews();
            loginWebView.destroy();
            loginWebView = null;
        }
        appBarDoneBtn.setVisibility(View.GONE);
        loginWebContainer.setVisibility(View.GONE);
        dashboardScroll.setVisibility(View.VISIBLE);
        appBarTitle.setText("Tài khoản Google & Đồng bộ");
        rebuildDashboardCards();
    }

    private void openUrlInMainBrowser(String url) {
        Intent i = new Intent(this, VeloBrowserActivity.class);
        i.putExtra(VeloBrowserActivity.EXTRA_INITIAL_URL, url);
        i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(i);
        finish();
    }

    private boolean isGoogleDriveInstalled() {
        try {
            getPackageManager().getPackageInfo(GOOGLE_DRIVE_PKG, 0);
            return true;
        } catch (PackageManager.NameNotFoundException | RuntimeException e) {
            return false;
        }
    }

    private void launchBindNewGoogleDriveFile() {
        String fileName = VeloGoogleSyncManager.suggestCloudFileName(this);
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/json");
        intent.putExtra(Intent.EXTRA_TITLE, fileName);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        if (isGoogleDriveInstalled()) {
            Intent driveIntent = new Intent(intent);
            driveIntent.setPackage(GOOGLE_DRIVE_PKG);
            try {
                Toast.makeText(this, "Chọn thư mục Google Drive và bấm Lưu để bật tự động đồng bộ",
                        Toast.LENGTH_LONG).show();
                startActivityForResult(driveIntent, REQ_BIND_NEW_DRIVE_SYNC);
                return;
            } catch (ActivityNotFoundException e) {
                VeloLog.i(TAG, "Direct Drive create fallback to system SAF");
            }
        }
        try {
            Toast.makeText(this, "Chọn mục Google Drive ở menu góc trái và bấm Lưu", Toast.LENGTH_LONG).show();
            startActivityForResult(intent, REQ_BIND_NEW_DRIVE_SYNC);
        } catch (ActivityNotFoundException e) {
            VeloLog.w(TAG, "SAF document creator unavailable", e);
            Toast.makeText(this, "Không tìm thấy Google Drive / Trình quản lý tệp trên thiết bị", Toast.LENGTH_SHORT).show();
        }
    }

    private void launchRestoreAndBindExistingDriveFile() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        if (isGoogleDriveInstalled()) {
            Intent driveIntent = new Intent(intent);
            driveIntent.setPackage(GOOGLE_DRIVE_PKG);
            try {
                Toast.makeText(this, "Chọn tệp velo-google-sync.json trên Google Drive của bạn",
                        Toast.LENGTH_LONG).show();
                startActivityForResult(driveIntent, REQ_RESTORE_EXISTING_DRIVE_SYNC);
                return;
            } catch (ActivityNotFoundException e) {
                VeloLog.i(TAG, "Direct Drive open fallback to system SAF");
            }
        }
        try {
            startActivityForResult(intent, REQ_RESTORE_EXISTING_DRIVE_SYNC);
        } catch (ActivityNotFoundException e) {
            VeloLog.w(TAG, "SAF document picker unavailable", e);
            Toast.makeText(this, "Không tìm thấy trình mở tệp trên thiết bị", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        final Uri uri = data.getData();
        if (requestCode == REQ_BIND_NEW_DRIVE_SYNC || requestCode == REQ_RESTORE_EXISTING_DRIVE_SYNC) {
            VeloGoogleSyncManager.bindCloudDriveUri(this, uri);
            final boolean isRestore = (requestCode == REQ_RESTORE_EXISTING_DRIVE_SYNC);
            new Thread(new Runnable() {
                @Override
                public void run() {
                    final boolean ok = VeloGoogleSyncManager.syncNowBlocking(VeloGoogleSyncActivity.this, storage);
                    final int histCount = storage.loadHistory().size();
                    final int bmCount = storage.loadBookmarks().size();
                    uiHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing()) return;
                            rebuildDashboardCards();
                            if (ok) {
                                String msg = isRestore
                                        ? ("Đã khôi phục & bật tự động đồng bộ (" + histCount + " lịch sử, " + bmCount + " dấu trang)")
                                        : ("Đã bật tự động đồng bộ lên Google Drive (" + histCount + " lịch sử, " + bmCount + " dấu trang)");
                                Toast.makeText(VeloGoogleSyncActivity.this, msg, Toast.LENGTH_LONG).show();
                            } else {
                                Toast.makeText(VeloGoogleSyncActivity.this,
                                        "Không thể ghi/đọc tệp đồng bộ đã chọn", Toast.LENGTH_SHORT).show();
                            }
                        }
                    });
                }
            }, "VeloBindCloudDrive").start();
        }
    }

    private void confirmSignOut() {
        new AlertDialog.Builder(this)
                .setTitle("Đăng xuất tài khoản Google?")
                .setMessage("Phiên đăng nhập Google hiện tại sẽ được đăng xuất hoàn toàn khỏi trình duyệt. Lịch sử và dấu trang đã lưu trên máy vẫn được giữ nguyên.")
                .setPositiveButton("Đăng xuất", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        performFullSignOut();
                    }
                })
                .setNegativeButton("Hủy", null)
                .show();
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void performFullSignOut() {
        VeloGoogleSyncManager.signOutGoogle(this);
        rebuildDashboardCards();
        Toast.makeText(this, "Đã đăng xuất hoàn toàn tài khoản Google", Toast.LENGTH_SHORT).show();

        // Also hit Google's server-side Logout endpoint in background & scrub again on finish
        try {
            if (hiddenLogoutWebView != null) {
                hiddenLogoutWebView.destroy();
            }
            final WebView logoutWv = new WebView(this);
            hiddenLogoutWebView = logoutWv;
            logoutWv.clearCache(true);
            logoutWv.getSettings().setJavaScriptEnabled(true);
            logoutWv.setWebViewClient(new WebViewClient() {
                @Override
                public void onPageFinished(WebView view, String url) {
                    VeloGoogleSyncManager.signOutGoogle(VeloGoogleSyncActivity.this);
                    if (hiddenLogoutWebView == view) {
                        hiddenLogoutWebView = null;
                    }
                    view.destroy();
                    if (!isFinishing()) {
                        rebuildDashboardCards();
                    }
                }
            });
            logoutWv.loadUrl(VeloGoogleSyncManager.GOOGLE_LOGOUT_URL);
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "Background logout WebView skipped", e);
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (loginWebContainer != null && loginWebContainer.getVisibility() == View.VISIBLE) {
            if (loginWebView != null && loginWebView.canGoBack()) {
                loginWebView.goBack();
            } else {
                finalizeIfAuthenticatedOrClose();
            }
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (loginWebView != null) {
            loginWebContainer.removeAllViews();
            loginWebView.destroy();
            loginWebView = null;
        }
        if (hiddenLogoutWebView != null) {
            hiddenLogoutWebView.destroy();
            hiddenLogoutWebView = null;
        }
        super.onDestroy();
    }

    private View makeActionCard(String iconPath, String title, String subtitle, View.OnClickListener listener) {
        LinearLayout card = makeCardBox();
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);

        ImageView ic = new ImageView(this);
        ic.setImageDrawable(VeloIcons.stroke(this, iconPath, 20, VeloTheme.textPrimary(this, false)));
        card.addView(ic, new LinearLayout.LayoutParams(dp(22), dp(22)));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(14), 0, dp(8), 0);
        col.addView(VeloTheme.text(this, title, 15f, VeloTheme.textPrimary(this, false), true));
        if (!TextUtils.isEmpty(subtitle)) {
            TextView s = VeloTheme.text(this, subtitle, 12.5f, VeloTheme.textSecondary(this, false), false);
            s.setPadding(0, dp(3), 0, 0);
            col.addView(s);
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
        col.addView(VeloTheme.text(this, title, 15f, VeloTheme.textPrimary(this, false), true));
        TextView s = VeloTheme.text(this, sub, 12.5f, VeloTheme.textSecondary(this, false), false);
        s.setPadding(0, dp(3), dp(8), 0);
        col.addView(s);
        card.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final Switch sw = new Switch(this);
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
        card.setBackground(VeloTheme.rounded(this, VeloTheme.surface(this, false),
                14f, 1, VeloTheme.divider(this, false)));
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
}
