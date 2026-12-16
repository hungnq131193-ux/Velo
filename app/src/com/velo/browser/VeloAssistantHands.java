package com.velo.browser;

import android.accessibilityservice.AccessibilityService;
import android.content.ComponentName;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * "Velo tự bấm gửi": after the assistant hands a message to a chat app's share screen (Zalo, Telegram, Messenger,
 * WhatsApp, Viber), this accessibility service types the recipient into the app's search box, picks the matching
 * chat and taps Send, once. It does nothing unless the assistant started a job in the last few seconds, and it gives
 * up (leaving the text ready for the user) when the screen does not look like what it expects.
 */
public final class VeloAssistantHands extends AccessibilityService {
    private static final String TAG = "VeloHands";
    static final long JOB_TIMEOUT_MS = 16000L;
    private static final long TICK_MS = 260L;

    private static final int SEARCH = 0;
    private static final int TYPED = 1;
    private static final int SEND = 2;

    /** One message to deliver. */
    static final class Job {
        final String[] packages;
        final String who;
        final String text;
        final String appLabel;
        final long started = SystemClock.uptimeMillis();
        int stage;
        long stageAt = SystemClock.uptimeMillis();
        int searchTaps;

        Job(String[] packages, String who, String text, String appLabel) {
            this.packages = packages;
            this.who = who;
            this.text = text;
            this.appLabel = appLabel;
            this.stage = who == null || who.isEmpty() ? SEND : SEARCH;
        }
    }

    private static volatile Job sJob;
    private static volatile VeloAssistantHands sLive;

    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean ticking;
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            ticking = false;
            step();
        }
    };

    /** True when the user turned "Velo tự bấm gửi" on in Accessibility settings. */
    static boolean enabled(Context ctx) {
        if (sLive != null) {
            return true;
        }
        try {
            String list = Settings.Secure.getString(ctx.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (list == null) {
                return false;
            }
            String me = new ComponentName(ctx, VeloAssistantHands.class).flattenToString();
            String shortMe = new ComponentName(ctx, VeloAssistantHands.class).flattenToShortString();
            for (String s : list.split(":")) {
                if (s.equalsIgnoreCase(me) || s.equalsIgnoreCase(shortMe)) {
                    return true;
                }
            }
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "enabled", e);
        }
        return false;
    }

    /** Arms a job; the share screen the caller opens next is where it runs. */
    static void start(Job job) {
        sJob = job;
        VeloAssistantHands live = sLive;
        if (live != null) {
            live.schedule(600L);
        }
    }

    static void cancel() {
        sJob = null;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        sLive = this;
    }

    @Override
    public boolean onUnbind(android.content.Intent intent) {
        if (sLive == this) {
            sLive = null;
        }
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        if (sLive == this) {
            sLive = null;
        }
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    @Override
    public void onInterrupt() {
        main.removeCallbacks(tick);
        ticking = false;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        if (sJob != null) {
            schedule(TICK_MS);
        }
    }

    private void schedule(long delay) {
        if (!ticking) {
            ticking = true;
            main.postDelayed(tick, delay);
        }
    }

    private void finish(Job job, String toast) {
        if (sJob == job) {
            sJob = null;
        }
        if (toast != null) {
            Toast.makeText(this, toast, Toast.LENGTH_SHORT).show();
        }
    }

    private void step() {
        Job job = sJob;
        if (job == null) {
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (now - job.started > JOB_TIMEOUT_MS) {
            finish(job, job.stage == SEND ? "Velo chưa thấy nút Gửi, bạn bấm Gửi giúp nhé."
                    : "Velo chưa tìm thấy " + job.who + ", bạn chọn giúp nhé.");
            return;
        }
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null || root.getPackageName() == null || !ours(job, root.getPackageName().toString())) {
            schedule(TICK_MS * 2);
            return;
        }
        try {
            if (job.stage == SEARCH || job.stage == TYPED) {
                pickChat(job, root, now);
            } else {
                pressSend(job, root, now);
            }
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "step", e);
        }
        if (sJob == job) {
            schedule(TICK_MS * 2);
        }
    }

    private static boolean ours(Job job, String pkg) {
        for (String p : job.packages) {
            if (p.equals(pkg)) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ picking the chat

    private void pickChat(Job job, AccessibilityNodeInfo root, long now) {
        List<AccessibilityNodeInfo> all = new ArrayList<AccessibilityNodeInfo>();
        collect(root, all, 0);
        // a list row whose name matches (not the search box itself)
        AccessibilityNodeInfo row = null;
        for (AccessibilityNodeInfo n : all) {
            if (n.isEditable() || !n.isVisibleToUser()) {
                continue;
            }
            if (matches(job.who, label(n))) {
                row = n;
                break;
            }
        }
        if (row != null && (job.stage == TYPED || now - job.stageAt > 700L)) {
            AccessibilityNodeInfo target = clickable(row);
            if (target == null) {
                return;
            }
            // Messenger and friends: a "Send" button right on the row
            AccessibilityNodeInfo rowSend = sendIn(target);
            if (rowSend != null) {
                rowSend.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                finish(job, "Velo đã gửi tin qua " + job.appLabel + ".");
                return;
            }
            target.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            job.stage = SEND;
            job.stageAt = now;
            return;
        }
        if (job.stage == TYPED) {
            return; // waiting for search results
        }
        AccessibilityNodeInfo field = null;
        for (AccessibilityNodeInfo n : all) {
            if (n.isEditable() && n.isVisibleToUser()) {
                field = n;
                break;
            }
        }
        if (field != null) {
            Bundle b = new Bundle();
            b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                    VeloAssistantCommands.chatSearchName(job.who));
            field.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
            if (field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b)) {
                job.stage = TYPED;
                job.stageAt = now;
            }
            return;
        }
        if (job.searchTaps < 2 && now - job.stageAt > 500L) {
            for (AccessibilityNodeInfo n : all) {
                String l = VeloAssistantCommands.fold(label(n)).trim();
                if (n.isVisibleToUser() && (l.equals("search") || l.equals("tim kiem") || l.startsWith("tim kiem ")
                        || l.equals("tim") || l.startsWith("search "))) {
                    AccessibilityNodeInfo c = clickable(n);
                    if (c != null && c.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                        job.searchTaps++;
                        job.stageAt = now;
                        return;
                    }
                }
            }
        }
    }

    /** The name on a chat row: its text, else the first part of its description ("Honor Việt Nam, 3 tin mới"). */
    private static String label(AccessibilityNodeInfo n) {
        CharSequence t = n.getText();
        if (t != null && t.length() > 0) {
            return t.toString();
        }
        CharSequence d = n.getContentDescription();
        return d == null ? "" : d.toString();
    }

    /**
     * The row shows exactly the name asked for (accent-free, with and without "nhóm").
     * 1.2.4: no prefix matching any more ("Lan" must not pick "Lan Anh" and send there): a row counts only
     * when its whole name equals the request; a description such as "Honor Việt Nam, 3 tin mới" is cut at
     * its first separator. When no row is exact Velo leaves the choice to the user.
     */
    static boolean matches(String who, String shown) {
        if (who == null || shown == null) {
            return false;
        }
        String head = shown.split("[,\\n•·|]", 2)[0];
        String s = VeloAssistantCommands.fold(head).replaceAll("[^a-z0-9 ]", " ").replaceAll("\\s+", " ").trim();
        if (s.isEmpty()) {
            return false;
        }
        String[] tries = {who, VeloAssistantCommands.chatSearchName(who)};
        for (String w : tries) {
            String q = VeloAssistantCommands.fold(w).replaceAll("[^a-z0-9 ]", " ").replaceAll("\\s+", " ").trim();
            if (q.length() < 2) {
                continue;
            }
            if (s.equals(q)) {
                return true;
            }
        }
        return false;
    }

    private static AccessibilityNodeInfo clickable(AccessibilityNodeInfo n) {
        AccessibilityNodeInfo c = n;
        for (int i = 0; c != null && i < 6; i++) {
            if (c.isClickable()) {
                return c;
            }
            c = c.getParent();
        }
        return null;
    }

    // ------------------------------------------------------------------ sending

    private void pressSend(Job job, AccessibilityNodeInfo root, long now) {
        if (now - job.stageAt < 450L) {
            return; // let the chat open
        }
        List<AccessibilityNodeInfo> all = new ArrayList<AccessibilityNodeInfo>();
        collect(root, all, 0);
        AccessibilityNodeInfo send = null;
        AccessibilityNodeInfo box = null;
        for (AccessibilityNodeInfo n : all) {
            if (!n.isVisibleToUser()) {
                continue;
            }
            if (n.isEditable() && box == null) {
                box = n;
            }
            if (send == null && isSend(n)) {
                send = clickable(n);
            }
        }
        if (box != null && job.text != null) {
            CharSequence cur = box.getText();
            String c = cur == null ? "" : cur.toString().trim();
            if (c.isEmpty() || !c.contains(job.text.trim())) {
                CharSequence hint = box.getHintText();
                if (c.isEmpty() || (hint != null && c.equals(hint.toString().trim()))) {
                    Bundle b = new Bundle();
                    b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, job.text);
                    box.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b);
                    job.stageAt = now; // the send button often appears only after text
                    return;
                }
            }
        }
        if (send != null && send.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            finish(job, "Velo đã gửi tin qua " + job.appLabel + ".");
        }
    }

    private static AccessibilityNodeInfo sendIn(AccessibilityNodeInfo row) {
        List<AccessibilityNodeInfo> all = new ArrayList<AccessibilityNodeInfo>();
        collect(row, all, 0);
        for (AccessibilityNodeInfo n : all) {
            if (n != row && isSend(n) && n.isVisibleToUser()) {
                return clickable(n);
            }
        }
        return null;
    }

    static boolean isSendLabel(String raw) {
        if (raw == null) {
            return false;
        }
        String l = VeloAssistantCommands.fold(raw).trim();
        return l.equals("send") || l.equals("gui") || l.equals("gui di") || l.equals("send message")
                || l.equals("gui tin nhan") || l.equals("gui ngay") || l.equals("send now");
    }

    private static boolean isSend(AccessibilityNodeInfo n) {
        if (n.isEditable()) {
            return false;
        }
        if (isSendLabel(n.getText() == null ? null : n.getText().toString())
                || isSendLabel(n.getContentDescription() == null ? null : n.getContentDescription().toString())) {
            return true;
        }
        String id = n.getViewIdResourceName();
        return id != null && (id.endsWith("/send") || id.endsWith("/send_button") || id.endsWith("/btn_send")
                || id.endsWith("/send_btn") || id.endsWith(":id/send"));
    }

    private static void collect(AccessibilityNodeInfo n, List<AccessibilityNodeInfo> out, int depth) {
        if (n == null || depth > 40 || out.size() > 1500) {
            return;
        }
        out.add(n);
        for (int i = 0; i < n.getChildCount(); i++) {
            collect(n.getChild(i), out, depth + 1);
        }
    }
}
