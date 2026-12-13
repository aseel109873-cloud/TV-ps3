package com.ps3cast;

import android.app.Activity;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.widget.*;

public class MainActivity extends Activity {
    private TextView info;
    private Spinner quality;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(48, 96, 48, 48);
        quality = new Spinner(this);
        quality.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{"سريع 360p", "متوازن 540p", "واضح 720p"}));
        quality.setSelection(1);
        Button start = new Button(this), stop = new Button(this);
        start.setText("ابدأ البث");
        stop.setText("إيقاف");
        info = new TextView(this);
        info.setTextSize(18);
        info.setText("وصّل الهاتف والـ PS3 بنفس الشبكة ثم اضغط ابدأ البث");
        root.addView(quality); root.addView(start); root.addView(stop); root.addView(info);
        setContentView(root);

        if (Build.VERSION.SDK_INT >= 33)
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 2);
        start.setOnClickListener(v -> startActivityForResult(
                getSystemService(MediaProjectionManager.class).createScreenCaptureIntent(), 1));
        stop.setOnClickListener(v -> {
            stopService(new Intent(this, CastService.class));
            info.setText("توقف البث");
        });
    }

    @Override protected void onActivityResult(int req, int result, Intent data) {
        if (req != 1 || result != RESULT_OK) return;
        String ip = CastService.localIp();
        if (ip == null) { info.setText("لا توجد شبكة محلية. فعّل الواي فاي"); return; }
        String pin = String.valueOf(1000 + new java.security.SecureRandom().nextInt(9000));
        Intent i = new Intent(this, CastService.class)
                .putExtra("code", result).putExtra("data", data)
                .putExtra("pin", pin).putExtra("quality", quality.getSelectedItemPosition());
        stopService(new Intent(this, CastService.class));
        info.postDelayed(() -> {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i); else startService(i);
        }, 300);
        info.setText("افتح متصفح PS3 واكتب:\n\nhttp://" + ip + ":8080/" + pin);
    }
}
