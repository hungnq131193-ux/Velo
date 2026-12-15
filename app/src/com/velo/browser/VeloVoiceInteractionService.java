package com.velo.browser;

import android.service.voice.VoiceInteractionService;

/**
 * 1.2.3: Native Android {@link VoiceInteractionService} for Trợ lý Velo.
 *
 * <p>When Velo is chosen as the Digital Assistant, registering a real {@link VoiceInteractionService}
 * makes Android SystemUI invoke {@link VeloVoiceSessionService} directly instead of falling back to the
 * legacy {@code ACTION_ASSIST} activity path — completely eliminating SystemUI's round white
 * {@code AssistOrbView} disc when holding the Power / Home button.
 */
public final class VeloVoiceInteractionService extends VoiceInteractionService {

    private static volatile VeloVoiceInteractionService sActive;

    static boolean isReady() {
        return sActive != null;
    }

    @Override
    public void onReady() {
        super.onReady();
        sActive = this;
    }

    @Override
    public void onShutdown() {
        if (sActive == this) {
            sActive = null;
        }
        super.onShutdown();
    }
}
