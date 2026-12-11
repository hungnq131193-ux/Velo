package com.netease.cloudmusic;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Color;
import android.net.VpnService;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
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
import android.widget.RadioButton;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

/**
 * Material 3 "Sử dụng DNS bảo mật" (DNS-over-HTTPS RFC 8484) configuration activity.
 */
public class VeloSecureDnsActivity extends Activity {

    private static final String TAG = "VeloSecureDnsActivity";
    private static final int REQ_VPN_CONSENT = 9201;

    private boolean dark;
    private Switch masterSwitch;
    private LinearLayout modeCard;
    private RadioButton radioAuto;
    private RadioButton radioCustom;
    private LinearLayout providerRow;
    private TextView selectedProviderTv;
    private LinearLayout customUrlBox;
    private EditText customUrlInput;
    private TextView customUrlErrorTv;
    private TextView statusTv;
    private LinearLayout appBarRef;
    private LinearLayout bodyRef;

    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private int probeGen = 0;

    public static void launch(Context ctx) {
        if (ctx == null) {
            return;
        }
        Intent i = new Intent(ctx, VeloSecureDnsActivity.class);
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

        View content = buildContent();
        setContentView(content);
        WindowInsetsApplier.applyHeaderAndBodyInsets(content, appBarRef, bodyRef);
        refreshState(false);

        if (VeloConfig.isDnsEnabled(this) && !VeloDnsVpnService.isRunning()) {
            activateOrRequestVpn();
        }
    }

    private View buildContent() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(VeloTheme.bg(this, false));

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
        backBtn.setContentDescription("Quay lại");
        backBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        appBar.addView(backBtn, new LinearLayout.LayoutParams(dp(44), dp(44)));

        TextView barTitle = VeloTheme.text(this, "Sử dụng DNS bảo mật", 19f, VeloTheme.textPrimary(this, false), true);
        barTitle.setPadding(dp(8), 0, 0, 0);
        appBar.addView(barTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(appBar);

        View div = new View(this);
        div.setBackgroundColor(VeloTheme.divider(this, false));
        root.addView(div, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);

        LinearLayout body = new LinearLayout(this);
        bodyRef = body;
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(16), dp(16), dp(32));

        LinearLayout masterCard = makeCard();
        masterCard.setOrientation(LinearLayout.HORIZONTAL);
        masterCard.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout mCol = new LinearLayout(this);
        mCol.setOrientation(LinearLayout.VERTICAL);
        mCol.addView(VeloTheme.text(this, "Sử dụng DNS bảo mật", 15.5f, VeloTheme.textPrimary(this, false), true));
        TextView mSub = VeloTheme.text(this,
                "Mã hóa truy vấn tên miền qua HTTPS (DoH) để tăng bảo mật và tốc độ mở trang.",
                12.5f, VeloTheme.textSecondary(this, false), false);
        mSub.setPadding(0, dp(3), dp(8), 0);
        mCol.addView(mSub);
        masterCard.addView(mCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        masterSwitch = new Switch(this);
        masterSwitch.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                if (isChecked != VeloConfig.isDnsEnabled(VeloSecureDnsActivity.this)) {
                    VeloConfig.setDnsEnabled(VeloSecureDnsActivity.this, isChecked);
                    refreshState(true);
                }
            }
        });
        masterCard.addView(masterSwitch);
        body.addView(masterCard);

        modeCard = makeCard();
        modeCard.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams mclp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mclp.topMargin = dp(12);

        radioAuto = new RadioButton(this);
        radioAuto.setText("Sử dụng nhà cung cấp dịch vụ hiện tại");
        radioAuto.setTextColor(VeloTheme.textPrimary(this, false));
        radioAuto.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        radioAuto.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                VeloConfig.setDnsMode(VeloSecureDnsActivity.this, SecureDnsConfig.MODE_AUTOMATIC);
                refreshState(true);
            }
        });
        modeCard.addView(radioAuto);

        radioCustom = new RadioButton(this);
        radioCustom.setText("Chọn nhà cung cấp khác");
        radioCustom.setTextColor(VeloTheme.textPrimary(this, false));
        radioCustom.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        LinearLayout.LayoutParams rclp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rclp.topMargin = dp(8);
        radioCustom.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                VeloConfig.setDnsMode(VeloSecureDnsActivity.this, SecureDnsConfig.MODE_CUSTOM_PROVIDER);
                refreshState(true);
            }
        });
        modeCard.addView(radioCustom, rclp);

        providerRow = new LinearLayout(this);
        providerRow.setOrientation(LinearLayout.HORIZONTAL);
        providerRow.setGravity(Gravity.CENTER_VERTICAL);
        providerRow.setPadding(dp(12), dp(12), dp(12), dp(12));
        providerRow.setBackground(VeloTheme.rounded(this, VeloTheme.omniboxBg(this, false), 10f, 0, 0));
        LinearLayout.LayoutParams prlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        prlp.topMargin = dp(10);

        selectedProviderTv = VeloTheme.text(this, "", 14.5f, VeloTheme.textPrimary(this, false), true);
        providerRow.addView(selectedProviderTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ImageView caret = new ImageView(this);
        caret.setImageDrawable(VeloIcons.stroke(this, VeloIcons.CHEVRON_DOWN, 18, VeloTheme.textSecondary(this, false)));
        providerRow.addView(caret, new LinearLayout.LayoutParams(dp(20), dp(20)));
        providerRow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showProviderDialog();
            }
        });
        modeCard.addView(providerRow, prlp);

        customUrlBox = new LinearLayout(this);
        customUrlBox.setOrientation(LinearLayout.VERTICAL);
        customUrlInput = new EditText(this);
        customUrlInput.setHint("https://dns.adguard-dns.com/dns-query");
        customUrlInput.setSingleLine(true);
        customUrlInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        customUrlInput.setTextColor(VeloTheme.textPrimary(this, false));
        customUrlInput.setHintTextColor(VeloTheme.textSecondary(this, false));
        customUrlInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        customUrlInput.setText(VeloConfig.getDnsCustomUrl(this));
        customUrlInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                onCustomUrlEdited(s != null ? s.toString() : "");
            }
        });
        customUrlBox.addView(customUrlInput);

        customUrlErrorTv = VeloTheme.text(this, "", 12f, 0xFFD93025, false);
        customUrlErrorTv.setVisibility(View.GONE);
        customUrlBox.addView(customUrlErrorTv);
        modeCard.addView(customUrlBox);
        body.addView(modeCard, mclp);

        LinearLayout diagCard = makeCard();
        diagCard.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.topMargin = dp(12);

        statusTv = VeloTheme.text(this, "", 12.5f, VeloTheme.textSecondary(this, false), false);
        diagCard.addView(statusTv);

        TextView probeBtn = VeloTheme.text(this, "Kiểm tra phân giải DoH thực tế", 13.5f,
                dark ? 0xFF041E49 : Color.WHITE, true);
        probeBtn.setGravity(Gravity.CENTER);
        probeBtn.setPadding(dp(14), dp(11), dp(14), dp(11));
        probeBtn.setBackground(VeloTheme.rounded(this, VeloTheme.accent(this, false), 22f, 0, 0));
        LinearLayout.LayoutParams pblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pblp.topMargin = dp(12);
        probeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                runLiveDohTest();
            }
        });
        diagCard.addView(probeBtn, pblp);
        TextView webCheck = VeloTheme.text(this, "Mở trang kiểm tra của Cloudflare", 13f,
                VeloTheme.accent(this, false), true);
        webCheck.setGravity(Gravity.CENTER);
        webCheck.setPadding(dp(14), dp(10), dp(14), dp(4));
        webCheck.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent open = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://one.one.one.one/help/"));
                open.setClass(VeloSecureDnsActivity.this, VeloBrowserActivity.class);
                startActivity(open);
            }
        });
        diagCard.addView(webCheck);
        body.addView(diagCard, dlp);

        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return root;
    }

    private void showProviderDialog() {
        int cur = VeloConfig.getDnsProviderIndex(this);
        new AlertDialog.Builder(this)
                .setTitle("Nhà cung cấp DNS bảo mật")
                .setSingleChoiceItems(SecureDnsConfig.DROPDOWN_LABELS, cur, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        VeloConfig.setDnsProviderIndex(VeloSecureDnsActivity.this, which);
                        refreshState(true);
                        d.dismiss();
                    }
                })
                .show();
    }

    private void onCustomUrlEdited(String raw) {
        VeloConfig.setDnsCustomUrl(this, raw);
        final int gen = ++probeGen;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            customUrlErrorTv.setVisibility(View.GONE);
            return;
        }
        final SecureDnsConfig.Endpoint ep = SecureDnsConfig.parseCustomUrl(trimmed);
        if (ep == null) {
            customUrlErrorTv.setText("Nhập URL có định dạng chính xác (https://...)");
            customUrlErrorTv.setVisibility(View.VISIBLE);
            return;
        }
        customUrlErrorTv.setVisibility(View.GONE);
        activateOrRequestVpn();
        uiHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (gen != probeGen) return;
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        final boolean ok = DoHClient.probeEndpoint(ep);
                        uiHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                if (gen != probeGen) return;
                                if (!ok) {
                                    customUrlErrorTv.setText("Không kết nối được tới máy chủ DoH này");
                                    customUrlErrorTv.setVisibility(View.VISIBLE);
                                }
                            }
                        });
                    }
                }, "VeloDohProbe").start();
            }
        }, 450L);
    }

    private void refreshState(boolean userChanged) {
        boolean enabled = VeloConfig.isDnsEnabled(this);
        int mode = VeloConfig.getDnsMode(this);
        int providerIdx = VeloConfig.getDnsProviderIndex(this);

        masterSwitch.setChecked(enabled);
        modeCard.setAlpha(enabled ? 1f : 0.45f);
        radioAuto.setEnabled(enabled);
        radioCustom.setEnabled(enabled);
        providerRow.setEnabled(enabled);

        radioAuto.setChecked(mode == SecureDnsConfig.MODE_AUTOMATIC);
        radioCustom.setChecked(mode == SecureDnsConfig.MODE_CUSTOM_PROVIDER);
        providerRow.setVisibility((enabled && mode == SecureDnsConfig.MODE_CUSTOM_PROVIDER) ? View.VISIBLE : View.GONE);
        selectedProviderTv.setText(SecureDnsConfig.DROPDOWN_LABELS[providerIdx]);
        customUrlBox.setVisibility((enabled && mode == SecureDnsConfig.MODE_CUSTOM_PROVIDER
                && providerIdx == SecureDnsConfig.PROVIDER_CUSTOM) ? View.VISIBLE : View.GONE);

        updateStatusLabel();
        if (userChanged) {
            if (!enabled) {
                VeloDnsVpnService.stopService(this);
            } else {
                activateOrRequestVpn();
            }
        }
    }

    private void updateStatusLabel() {
        if (!VeloConfig.isDnsEnabled(this)) {
            statusTv.setText("Đang tắt: sử dụng DNS tiêu chuẩn của mạng.");
        } else if (VeloDnsVpnService.isRunning()) {
            statusTv.setText("Đang bảo vệ qua " + VeloDnsVpnService.getActiveProviderLabel()
                    + " • Đã mã hóa " + VeloDnsVpnService.getQueryCount() + " truy vấn.");
        } else if (!VeloDnsVpnService.isVpnPermissionGranted(this)) {
            statusTv.setText("Cần cấp quyền kết nối DNS cục bộ để kích hoạt mã hóa DoH.");
        } else {
            statusTv.setText("Sẵn sàng kích hoạt DoH (" + VeloDnsVpnService.getSecureDnsSubtitle(this) + ").");
        }
    }

    /**
     * Checks the path pages really use: a lookup through the system resolver must be answered by the
     * tunnel (its query counter moves). A direct DoH request alone would pass even with the tunnel down.
     */
    private void runLiveDohTest() {
        final SecureDnsConfig.Endpoint ep = VeloDnsVpnService.resolveEffectiveEndpoint(this);
        if (ep == null) {
            statusTv.setText(VeloConfig.isDnsEnabled(this) ? "URL DoH tùy chỉnh chưa hợp lệ."
                    : "DNS bảo mật đang tắt: trang web dùng DNS của nhà mạng.");
            return;
        }
        if (!VeloDnsVpnService.isRunning()) {
            statusTv.setText("DNS bảo mật CHƯA chạy nên trang web vẫn dùng DNS nhà mạng. Đang bật lại...");
            activateOrRequestVpn();
            return;
        }
        statusTv.setText("Đang kiểm tra đường DNS thực tế của Velo qua " + ep.label + "...");
        new Thread(new Runnable() {
            @Override
            public void run() {
                long t0 = System.currentTimeMillis();
                int before = VeloDnsVpnService.getQueryCount();
                String ip = null;
                try {
                    String probe = "velo" + Long.toHexString(System.nanoTime()) + ".cloudflare.com";
                    try {
                        java.net.InetAddress.getAllByName(probe);
                    } catch (java.net.UnknownHostException expected) {
                        VeloLog.i(TAG, "probe name not found (expected): tunnel answered="
                                + (VeloDnsVpnService.getQueryCount() > before));
                    }
                    java.net.InetAddress a = java.net.InetAddress.getByName("vnexpress.net");
                    ip = a.getHostAddress();
                } catch (java.net.UnknownHostException e) {
                    VeloLog.w(TAG, "System lookup failed during DNS check", e);
                }
                final boolean viaTunnel = VeloDnsVpnService.getQueryCount() > before;
                final long dt = System.currentTimeMillis() - t0;
                final String finalIp = ip;
                uiHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (viaTunnel && finalIp != null) {
                            statusTv.setText("Đang hoạt động: truy vấn của Velo được mã hóa qua " + ep.label
                                    + " (vnexpress.net -> " + finalIp + ", " + dt + " ms).");
                        } else if (viaTunnel) {
                            statusTv.setText("Đường hầm DNS có trả lời nhưng " + ep.label
                                    + " không phân giải được tên miền. Thử nhà cung cấp khác.");
                        } else {
                            statusTv.setText("Truy vấn KHÔNG đi qua DNS bảo mật. Tắt DNS riêng tư / VPN khác "
                                    + "trong Cài đặt máy rồi thử lại.");
                        }
                    }
                });
            }
        }, "VeloDohLiveTest").start();
    }

    private void activateOrRequestVpn() {
        try {
            Intent prep = VpnService.prepare(this);
            if (prep != null) {
                startActivityForResult(prep, REQ_VPN_CONSENT);
            } else {
                VeloDnsVpnService.syncFromSettings(this, false);
                uiHandler.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        updateStatusLabel();
                    }
                }, 350L);
            }
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "VPN permission prompt skipped", e);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_VPN_CONSENT) {
            if (resultCode == RESULT_OK) {
                VeloConfig.setDnsConsentDeclined(this, false);
                VeloDnsVpnService.syncFromSettings(this, false);
                uiHandler.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        updateStatusLabel();
                    }
                }, 350L);
            } else {
                VeloConfig.setDnsConsentDeclined(this, true);
                VeloConfig.setDnsEnabled(this, false);
                refreshState(false);
            }
        }
    }

    private LinearLayout makeCard() {
        LinearLayout card = new LinearLayout(this);
        int p = dp(16);
        card.setPadding(p, dp(14), p, dp(14));
        card.setBackground(VeloTheme.rounded(this, VeloTheme.surface(this, false),
                14f, 1, VeloTheme.divider(this, false)));
        return card;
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
