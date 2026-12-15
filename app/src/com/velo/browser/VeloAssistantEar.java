package com.velo.browser;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;

import java.util.ArrayList;
import java.util.List;

/**
 * 1.2.3: in-app speech recognition for the assistant (no system dialog): live words, the voice level for the
 * orb, and the final sentence.
 *
 * <p>When Velo is the default {@code VoiceInteractionService}, Android points {@code voice_recognition_service}
 * at {@link VeloStubRecognitionService}, so {@link #resolveExternalRecognizer(Context)} always picks a real
 * external {@code RecognitionService} (Google Speech Services, OEM speech engine, etc.).
 */
final class VeloAssistantEar implements RecognitionListener {

    private static final String TAG = "VeloAssistantEar";
    private static final String[] PREFERRED_RECOGNIZER_PKGS = {
            "com.google.android.tts",
            "com.google.android.googlequicksearchbox",
            "com.google.android.as"
    };

    interface Callback {
        void onListening();

        void onLevel(float level);

        void onPartial(String text);

        /** Final words (may be empty when nothing was understood). */
        void onFinal(String text);

        /** Recognition failed; {@code message} is null for "heard nothing" (silent end). */
        void onFailed(int error, String message);
    }

    private final Context ctx;
    private final Callback cb;
    private final Handler main = new Handler(Looper.getMainLooper());
    private SpeechRecognizer rec;
    private boolean active;
    private boolean delivered;
    private String lastPartial = "";
    private int busyRetries;

    VeloAssistantEar(Context ctx, Callback cb) {
        this.ctx = ctx;
        this.cb = cb;
    }

    /**
     * Pure selector (tested on JVM): picks a flattened {@code "pkg/cls"} speech recognizer that is NOT inside
     * {@code myPkg}, honouring {@code preferredFlat} when external, else preferring Google Speech Services.
     */
    static String chooseExternalRecognizer(List<String> services, String myPkg, String preferredFlat) {
        if (services == null || services.isEmpty()) {
            return null;
        }
        String ownPrefix = (myPkg == null ? "" : myPkg) + "/";
        List<String> ext = new ArrayList<String>();
        for (String s : services) {
            if (s != null && !s.isEmpty() && !s.startsWith(ownPrefix)) {
                ext.add(s);
            }
        }
        if (ext.isEmpty()) {
            return null;
        }
        if (preferredFlat != null && !preferredFlat.startsWith(ownPrefix)) {
            for (String s : ext) {
                if (s.equals(preferredFlat)) {
                    return s;
                }
            }
        }
        for (String pkg : PREFERRED_RECOGNIZER_PKGS) {
            String pref = pkg + "/";
            for (String s : ext) {
                if (s.startsWith(pref)) {
                    return s;
                }
            }
        }
        return ext.get(0);
    }

    static ComponentName resolveExternalRecognizer(Context ctx) {
        try {
            List<ResolveInfo> list = ctx.getPackageManager().queryIntentServices(
                    new Intent("android.speech.RecognitionService"), 0);
            List<String> flat = new ArrayList<String>();
            if (list != null) {
                for (ResolveInfo ri : list) {
                    if (ri != null && ri.serviceInfo != null && ri.serviceInfo.packageName != null
                            && ri.serviceInfo.name != null) {
                        flat.add(new ComponentName(ri.serviceInfo.packageName, ri.serviceInfo.name).flattenToString());
                    }
                }
            }
            String pref = null;
            try {
                String raw = Settings.Secure.getString(ctx.getContentResolver(), "voice_recognition_service");
                if (raw != null) {
                    ComponentName cn = ComponentName.unflattenFromString(raw);
                    if (cn != null) {
                        pref = cn.flattenToString();
                    }
                }
            } catch (RuntimeException e) {
                VeloLog.i(TAG, "voice_recognition_service read: " + e.getMessage());
            }
            String chosen = chooseExternalRecognizer(flat, ctx.getPackageName(), pref);
            return chosen != null ? ComponentName.unflattenFromString(chosen) : null;
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "resolve recognizer", e);
            return null;
        }
    }

    static boolean isAvailable(Context ctx) {
        if (resolveExternalRecognizer(ctx) != null) {
            return true;
        }
        try {
            return SpeechRecognizer.isRecognitionAvailable(ctx) && !VeloAssistant.isVoiceServiceActive(ctx);
        } catch (RuntimeException e) {
            return false;
        }
    }

    boolean isActive() {
        return active;
    }

    /** Starts listening; false when the phone has no external recognition service. */
    boolean start() {
        ComponentName ext = resolveExternalRecognizer(ctx);
        if (ext == null && (!isAvailable(ctx))) {
            return false;
        }
        cancel();
        try {
            rec = ext != null ? SpeechRecognizer.createSpeechRecognizer(ctx, ext)
                    : SpeechRecognizer.createSpeechRecognizer(ctx);
            rec.setRecognitionListener(this);
            active = true;
            delivered = false;
            lastPartial = "";
            rec.startListening(intent());
            return true;
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "start", e);
            destroy();
            return false;
        }
    }

    static Intent intent() {
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "vi-VN");
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "vi-VN");
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L);
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1000L);
        i.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, "com.velo.browser");
        return i;
    }

    /** Stops and delivers what was heard so far. */
    void finishNow() {
        if (rec != null && active) {
            try {
                rec.stopListening();
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "stop", e);
            }
            main.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (active && !delivered) {
                        deliver(lastPartial);
                    }
                }
            }, 1500L);
        }
    }

    /** Stops without delivering anything. */
    void cancel() {
        active = false;
        main.removeCallbacksAndMessages(null);
        destroy();
    }

    private void destroy() {
        if (rec != null) {
            try {
                rec.cancel();
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "cancel", e);
            }
            try {
                rec.destroy();
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "destroy", e);
            }
            rec = null;
        }
    }

    private void deliver(String text) {
        if (delivered) {
            return;
        }
        delivered = true;
        active = false;
        main.removeCallbacksAndMessages(null);
        destroy();
        cb.onFinal(text == null ? "" : text.trim());
    }

    // ------------------------------------------------------------------ RecognitionListener

    @Override
    public void onReadyForSpeech(Bundle params) {
        busyRetries = 0;
        cb.onListening();
    }

    @Override
    public void onBeginningOfSpeech() {
    }

    @Override
    public void onRmsChanged(float rmsdB) {
        if (active) {
            cb.onLevel(VeloAssistantFx.levelFromRms(rmsdB));
        }
    }

    @Override
    public void onBufferReceived(byte[] buffer) {
    }

    @Override
    public void onEndOfSpeech() {
        cb.onLevel(0f);
    }

    @Override
    public void onError(int error) {
        if (!active || delivered) {
            return;
        }
        if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY && busyRetries < 2) {
            busyRetries++;
            destroy();
            main.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (active) {
                        start();
                    }
                }
            }, 350L);
            return;
        }
        if ((error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                || error == SpeechRecognizer.ERROR_CLIENT) && !lastPartial.isEmpty()) {
            deliver(lastPartial);
            return;
        }
        active = false;
        delivered = true;
        destroy();
        cb.onFailed(error, messageFor(error));
    }

    static String messageFor(int error) {
        switch (error) {
            case SpeechRecognizer.ERROR_NO_MATCH:
            case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
            case SpeechRecognizer.ERROR_CLIENT:
                return null;
            case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
                return "Velo cần quyền micro để nghe bạn nói.";
            case SpeechRecognizer.ERROR_NETWORK:
            case SpeechRecognizer.ERROR_NETWORK_TIMEOUT:
                return "Mạng yếu nên chưa nhận được giọng nói. Thử lại nhé.";
            case SpeechRecognizer.ERROR_AUDIO:
                return "Micro đang bận (cuộc gọi hoặc ứng dụng khác).";
            case 12:
            case 13:
                return "Dịch vụ giọng nói của máy chưa có tiếng Việt. Cài \"Google\" hoặc gói giọng nói tiếng Việt.";
            default:
                return "Chưa nghe được (lỗi " + error + "). Thử lại nhé.";
        }
    }

    @Override
    public void onResults(Bundle results) {
        String best = first(results);
        deliver(best != null && !best.isEmpty() ? best : lastPartial);
    }

    @Override
    public void onPartialResults(Bundle partialResults) {
        String p = first(partialResults);
        if (p != null && !p.trim().isEmpty() && active) {
            lastPartial = p.trim();
            cb.onPartial(lastPartial);
        }
    }

    @Override
    public void onEvent(int eventType, Bundle params) {
    }

    private static String first(Bundle b) {
        if (b == null) {
            return null;
        }
        ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        return r != null && !r.isEmpty() ? r.get(0) : null;
    }
}
