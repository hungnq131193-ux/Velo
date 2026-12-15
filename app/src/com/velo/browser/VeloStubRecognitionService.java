package com.velo.browser;

import android.content.Intent;
import android.speech.RecognitionService;
import android.speech.SpeechRecognizer;

/**
 * 1.2.3: Minimal {@link RecognitionService} required by Android's {@code <voice-interaction-service>}
 * validator so {@link VeloVoiceInteractionService} is accepted as a full system assistant.
 *
 * <p>{@link VeloAssistantEar} always resolves an external speech recognizer (Google Speech Services, etc.)
 * and never binds to this stub.
 */
public final class VeloStubRecognitionService extends RecognitionService {

    @Override
    protected void onStartListening(Intent recognizerIntent, Callback listener) {
        if (listener != null) {
            try {
                listener.error(SpeechRecognizer.ERROR_CLIENT);
            } catch (android.os.RemoteException e) {
                VeloLog.w("VeloStubRec", "error callback", e);
            }
        }
    }

    @Override
    protected void onCancel(Callback listener) {
    }

    @Override
    protected void onStopListening(Callback listener) {
    }
}
