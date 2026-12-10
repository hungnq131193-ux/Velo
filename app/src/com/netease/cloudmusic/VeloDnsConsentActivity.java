package com.netease.cloudmusic;

import android.app.Activity;
import android.content.Intent;
import android.net.VpnService;
import android.os.Bundle;
import android.widget.Toast;

public class VeloDnsConsentActivity extends Activity {

    private static final int REQ_VPN = 1111;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            Intent prep = VpnService.prepare(this);
            if (prep == null) {
                onActivityResult(REQ_VPN, RESULT_OK, null);
            } else {
                startActivityForResult(prep, REQ_VPN);
            }
        } catch (RuntimeException e) {
            VeloLog.w("VeloDnsConsent", "VPN prepare unavailable", e);
            finish();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_VPN) {
            if (resultCode == RESULT_OK) {
                VeloConfig.setDnsConsentDeclined(this, false);
                VeloConfig.setDnsEnabled(this, true);
                Intent svc = new Intent(this, VeloDnsVpnService.class)
                        .setAction(VeloDnsVpnService.ACTION_START);
                startService(svc);
                Toast.makeText(this, "Đã bật DNS bảo mật: " + VeloDnsVpnService.getSecureDnsSubtitle(this), Toast.LENGTH_SHORT).show();
            } else {
                VeloConfig.setDnsConsentDeclined(this, true);
                VeloConfig.setDnsMode(this, SecureDnsConfig.MODE_AUTOMATIC);
                Toast.makeText(this, "Đang dùng DNS nhà cung cấp hiện tại", Toast.LENGTH_SHORT).show();
            }
        }
        finish();
    }
}
