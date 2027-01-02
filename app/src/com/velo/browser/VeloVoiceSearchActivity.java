package com.velo.browser;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.Bundle;
import android.speech.RecognizerIntent;
import android.text.InputType;
import android.text.TextUtils;
import android.widget.EditText;
import java.util.ArrayList;
import java.util.Locale;

/**
 * Voice search helper returning recognized speech query through the Activity result (or fallback input dialog).
 */
public class VeloVoiceSearchActivity extends Activity {

    public static final String EXTRA_QUERY_RESULT = "voice_query";
    private static final int REQ_SPEECH = 2026;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            Intent speech = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            speech.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH);
            speech.putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault());
            speech.putExtra(RecognizerIntent.EXTRA_PROMPT, "Tìm kiếm bằng giọng nói");
            startActivityForResult(speech, REQ_SPEECH);
        } catch (ActivityNotFoundException e) {
            VeloLog.i("VeloVoiceSearch", "Speech recognizer absent, showing text fallback");
            showFallbackDialog();
        }
    }

    private void showFallbackDialog() {
        final EditText input = VeloTheme.dialogField(this);
        input.setHint("Nhập từ khóa hoặc địa chỉ web");
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        int p = VeloTheme.dp(this, 16);
        input.setPadding(p, p, p, p);

        new AlertDialog.Builder(this, VeloTheme.dialogTheme(this))
                .setTitle("Tìm kiếm nhanh")
                .setView(input)
                .setPositiveButton("Tìm", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        deliver(input.getText() != null ? input.getText().toString().trim() : "");
                    }
                })
                .setNegativeButton("Hủy", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        finish();
                    }
                })
                .setOnCancelListener(new DialogInterface.OnCancelListener() {
                    @Override
                    public void onCancel(DialogInterface d) {
                        finish();
                    }
                })
                .show();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_SPEECH && resultCode == RESULT_OK && data != null) {
            ArrayList<String> results = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (results != null && !results.isEmpty()) {
                deliver(results.get(0));
                return;
            }
        }
        finish();
    }

    private void deliver(String query) {
        if (!TextUtils.isEmpty(query)) {
            Intent res = new Intent();
            res.putExtra(EXTRA_QUERY_RESULT, query);
            setResult(RESULT_OK, res);
        }
        finish();
    }
}
