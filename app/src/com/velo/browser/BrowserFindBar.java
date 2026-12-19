package com.velo.browser;

import android.content.Context;
import android.graphics.Color;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Toast;

/** "Tìm trong trang": the find bar and its actions. */
final class BrowserFindBar {

    private final VeloBrowserActivity ui;

    BrowserFindBar(VeloBrowserActivity ui) {
        this.ui = ui;
    }

    void buildFindInPageBar() {
        boolean inc = ui.isIncognitoMode();
        ui.findBar = new LinearLayout(ui);
        ui.findBar.setOrientation(LinearLayout.HORIZONTAL);
        ui.findBar.setGravity(Gravity.CENTER_VERTICAL);
        ui.findBar.setMinimumHeight(ui.dp(46));
        ui.findBar.setPadding(ui.dp(12), ui.dp(4), ui.dp(8), ui.dp(4));
        ui.findBar.setVisibility(View.GONE);

        ui.findInput = new EditText(ui);
        ui.findInput.setHint("Tìm trong trang");
        ui.findInput.setSingleLine(true);
        ui.findInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        ui.findInput.setBackgroundColor(Color.TRANSPARENT);
        ui.findInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                BrowserTab cur = ui.activeTab();
                if (cur != null && cur.webView != null) {
                    String q = s != null ? s.toString() : "";
                    if (q.isEmpty()) {
                        cur.webView.clearMatches();
                        ui.findCountTv.setText("0/0");
                    } else {
                        cur.webView.findAllAsync(q);
                    }
                }
            }
        });
        ui.findBar.addView(ui.findInput, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        ui.findCountTv = VeloTheme.text(ui, "0/0", 12.5f, VeloTheme.textSecondary(ui, inc), false);
        ui.findCountTv.setPadding(ui.dp(8), 0, ui.dp(8), 0);
        ui.findBar.addView(ui.findCountTv);

        ui.findPrevBtn = new ImageView(ui);
        ui.findPrevBtn.setImageDrawable(VeloIcons.stroke(ui, VeloIcons.CHEVRON_UP, 18, VeloTheme.textPrimary(ui, inc)));
        int p = ui.dp(8);
        ui.findPrevBtn.setPadding(p, p, p, p);
        ui.findPrevBtn.setContentDescription("Kết quả trước");
        ui.findPrevBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                BrowserTab cur = ui.activeTab();
                if (cur != null && cur.webView != null) cur.webView.findNext(false);
            }
        });
        ui.findBar.addView(ui.findPrevBtn, new LinearLayout.LayoutParams(ui.dp(36), ui.dp(36)));

        ui.findNextBtn = new ImageView(ui);
        ui.findNextBtn.setImageDrawable(VeloIcons.stroke(ui, VeloIcons.CHEVRON_DOWN, 18, VeloTheme.textPrimary(ui, inc)));
        ui.findNextBtn.setPadding(p, p, p, p);
        ui.findNextBtn.setContentDescription("Kết quả tiếp theo");
        ui.findNextBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                BrowserTab cur = ui.activeTab();
                if (cur != null && cur.webView != null) cur.webView.findNext(true);
            }
        });
        ui.findBar.addView(ui.findNextBtn, new LinearLayout.LayoutParams(ui.dp(36), ui.dp(36)));

        ui.findCloseBtn = new ImageView(ui);
        ui.findCloseBtn.setImageDrawable(VeloIcons.stroke(ui, VeloIcons.CLOSE, 18, VeloTheme.textPrimary(ui, inc)));
        ui.findCloseBtn.setPadding(p, p, p, p);
        ui.findCloseBtn.setContentDescription("Đóng tìm trong trang");
        ui.findCloseBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeFindInPage();
            }
        });
        ui.findBar.addView(ui.findCloseBtn, new LinearLayout.LayoutParams(ui.dp(36), ui.dp(36)));
    }

    void openFindInPage() {
        BrowserTab cur = ui.activeTab();
        if (cur == null || cur.isNtp() || cur.webView == null) {
            Toast.makeText(ui, "Mở một trang web trước khi tìm kiếm", Toast.LENGTH_SHORT).show();
            return;
        }
        ui.showBars(false);
        ui.findBar.setVisibility(View.VISIBLE);
        ui.findInput.setText("");
        ui.findInput.requestFocus();
        InputMethodManager imm = (InputMethodManager) ui.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.showSoftInput(ui.findInput, InputMethodManager.SHOW_IMPLICIT);
        }
    }

    void closeFindInPage() {
        ui.findBar.setVisibility(View.GONE);
        BrowserTab cur = ui.activeTab();
        if (cur != null && cur.webView != null) {
            cur.webView.clearMatches();
        }
        InputMethodManager imm = (InputMethodManager) ui.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(ui.findInput.getWindowToken(), 0);
        }
        ui.barsHider().pageSettled(); // 1.3.0: page box sized while still, not at the next scroll
    }
}
