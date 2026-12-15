package com.velo.browser;

import android.app.ActivityOptions;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.service.voice.VoiceInteractionSession;
import android.service.voice.VoiceInteractionSessionService;

/**
 * 1.2.3: Session service paired with {@link VeloVoiceInteractionService}.
 *
 * <p>{@link VoiceInteractionSession#setUiEnabled(boolean)} is turned off so Android creates zero intermediate
 * session overlay window, and {@link VoiceInteractionSession#startAssistantActivity} opens
 * {@link VeloAssistantActivity} directly over the current screen with zero animation flash and zero SystemUI
 * white circle.
 */
public final class VeloVoiceSessionService extends VoiceInteractionSessionService {

    private static final String TAG = "VeloVoiceSession";

    @Override
    public VoiceInteractionSession onNewSession(Bundle args) {
        return new Session(this);
    }

    private static final class Session extends VoiceInteractionSession {
        private final Handler main = new Handler(Looper.getMainLooper());

        Session(Context context) {
            super(context);
        }

        @Override
        public void onPrepareShow(Bundle args, int showFlags) {
            super.onPrepareShow(args, showFlags);
            setUiEnabled(false);
        }

        @Override
        public void onShow(Bundle args, int showFlags) {
            super.onShow(args, showFlags);
            Context ctx = getContext();
            Intent i = new Intent(ctx, VeloAssistantActivity.class);
            i.setAction(Intent.ACTION_ASSIST);
            i.putExtra(VeloAssistantActivity.EXTRA_VOICE, true);
            boolean launched = false;
            if (Build.VERSION.SDK_INT >= 26) {
                try {
                    if (Build.VERSION.SDK_INT >= 34) {
                        Bundle opts = ActivityOptions.makeCustomAnimation(ctx, 0, 0).toBundle();
                        startAssistantActivity(i, opts);
                    } else {
                        startAssistantActivity(i);
                    }
                    launched = true;
                } catch (RuntimeException e) {
                    VeloLog.w(TAG, "startAssistantActivity fallback", e);
                }
            }
            if (!launched) {
                try {
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
                    ctx.startActivity(i);
                } catch (RuntimeException e) {
                    VeloLog.w(TAG, "startActivity fallback", e);
                }
            }
            main.postDelayed(new Runnable() {
                @Override
                public void run() {
                    try {
                        hide();
                    } catch (RuntimeException e) {
                        VeloLog.w(TAG, "hide", e);
                    }
                }
            }, 120L);
        }
    }
}
