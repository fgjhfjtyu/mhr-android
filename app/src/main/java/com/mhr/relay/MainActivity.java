package com.mhr.relay;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.chaquo.python.PyObject;
import com.chaquo.python.Python;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;

public class MainActivity extends Activity {
    private static final int REQ_VPN = 1;
    private static final int REQ_SAVE_CA = 2;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private LinearLayout root;
    private EditText scriptIds, authKey, googleIp, frontDomain, extra;
    private CheckBox vpnMode;
    private Button start, stop;
    private TextView log;
    private SharedPreferences prefs;

    private final Runnable refresh = new Runnable() {
        @Override
        public void run() {
            start.setEnabled(!ProxyService.running);
            stop.setEnabled(ProxyService.running);
            log.setText(bridge().callAttr("logs").toString());
            handler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("config", MODE_PRIVATE);

        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);

        scriptIds = field("Deployment ID (برای چند تا، هر کدام در یک خط)", "script_ids", "", true);
        authKey = field("رمز (AUTH_KEY)", "auth_key", "", false);
        authKey.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        button("ساخت رمز تصادفی و کپی Code.gs", v -> copyCodeGs());
        googleIp = field("Google IP", "google_ip", "216.239.38.120", false);
        frontDomain = field("Front domain", "front_domain", "www.google.com", false);
        extra = field("تنظیمات اضافه (JSON، اختیاری)", "extra", "", true);

        vpnMode = new CheckBox(this);
        vpnMode.setText("تنظیم خودکار پراکسی مرورگر با VPN (اندروید ۱۰ به بالا)");
        vpnMode.setEnabled(Build.VERSION.SDK_INT >= 29);
        vpnMode.setChecked(Build.VERSION.SDK_INT >= 29 && prefs.getBoolean("vpn", true));
        root.addView(vpnMode);

        start = button("روشن کردن", v -> onStartClicked());
        stop = button("خاموش کردن", v -> startService(
                new Intent(this, ProxyService.class).setAction(ProxyService.ACTION_STOP)));
        button("ذخیره‌ی گواهی CA", v -> {
            Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/x-x509-ca-cert")
                    .putExtra(Intent.EXTRA_TITLE, "mhr-ca.crt");
            startActivityForResult(i, REQ_SAVE_CA);
        });
        button("اتصال تلگرام (SOCKS5)", v -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(
                        "tg://socks?server=127.0.0.1&port=" + ProxyService.SOCKS_PORT)));
            } catch (Exception e) {
                toast("تلگرام نصب نیست.");
            }
        });
        button("پیدا کردن سریع‌ترین Google IP", v -> {
            toast("در حال اسکن؛ نتیجه پایین صفحه می‌آید.");
            String domain = text(frontDomain);
            new Thread(() -> bridge().callAttr("scan", domain)).start();
        });

        label("HTTP: 127.0.0.1:" + ProxyService.HTTP_PORT
                + "   SOCKS5: 127.0.0.1:" + ProxyService.SOCKS_PORT);
        log = label("");
        log.setTextSize(11);
        log.setTextIsSelectable(true);
        log.setTextDirection(View.TEXT_DIRECTION_LTR);

        ScrollView scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        scroll.addView(root);
        setContentView(scroll);

        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 0);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.post(refresh);
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(refresh);
        save();
        super.onPause();
    }

    private void onStartClicked() {
        save();
        if (buildConfig() == null) return;
        if (vpnMode.isChecked()) {
            Intent ask = VpnService.prepare(this);
            if (ask != null) {
                startActivityForResult(ask, REQ_VPN);
                return;
            }
        }
        launch();
    }

    private void launch() {
        String config = buildConfig();
        if (config == null) return;
        Intent i = new Intent(this, ProxyService.class)
                .putExtra(ProxyService.EXTRA_CONFIG, config)
                .putExtra(ProxyService.EXTRA_VPN, vpnMode.isChecked());
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
        else startService(i);
    }

    private String buildConfig() {
        try {
            String more = text(extra);
            JSONObject config = new JSONObject(more.isEmpty() ? "{}" : more);
            JSONArray ids = new JSONArray();
            for (String id : text(scriptIds).split("[\\s,]+")) {
                if (!id.isEmpty()) ids.put(id);
            }
            String key = text(authKey);
            if (ids.length() == 0 || key.length() < 8) {
                toast("Deployment ID و رمز (حداقل ۸ حرف) را وارد کنید.");
                return null;
            }
            if (ids.length() == 1) config.put("script_id", ids.getString(0));
            else config.put("script_ids", ids);
            config.put("auth_key", key);
            config.put("google_ip", text(googleIp));
            config.put("front_domain", text(frontDomain));
            config.put("http_port", ProxyService.HTTP_PORT);
            config.put("socks5_port", ProxyService.SOCKS_PORT);
            return config.toString();
        } catch (JSONException e) {
            toast("JSON نامعتبر است: " + e.getMessage());
            return null;
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (result != RESULT_OK) return;
        if (request == REQ_VPN) {
            launch();
        } else if (request == REQ_SAVE_CA && data != null && data.getData() != null) {
            try (OutputStream out = getContentResolver().openOutputStream(data.getData())) {
                String pem = bridge().callAttr("ca_cert",
                        getFilesDir().getAbsolutePath(),
                        getCacheDir().getAbsolutePath()).toString();
                out.write(pem.getBytes(StandardCharsets.UTF_8));
                toast("ذخیره شد. حالا از تنظیمات گوشی نصبش کنید.");
            } catch (Exception e) {
                toast("خطا: " + e.getMessage());
            }
        }
    }

    /** Copies Code.gs with the current key filled in (creating one if needed). */
    private void copyCodeGs() {
        String key = text(authKey);
        if (key.length() < 8) {
            byte[] bytes = new byte[16];
            new SecureRandom().nextBytes(bytes);
            StringBuilder hex = new StringBuilder();
            for (byte b : bytes) hex.append(String.format("%02x", b & 0xff));
            key = hex.toString();
            authKey.setText(key);
            save();
        }
        try (InputStream in = getAssets().open("Code.gs")) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            for (int n; (n = in.read(chunk)) > 0; ) out.write(chunk, 0, n);
            String escaped = key.replace("\\", "\\\\").replace("\"", "\\\"");
            String line = "const AUTH_KEY = \"" + escaped + "\";";
            String code = out.toString("UTF-8").replaceFirst(
                    "const AUTH_KEY = \"[^\"]*\";",
                    java.util.regex.Matcher.quoteReplacement(line));
            getSystemService(ClipboardManager.class)
                    .setPrimaryClip(ClipData.newPlainText("Code.gs", code));
            toast("Code.gs کپی شد.");
        } catch (Exception e) {
            toast("خطا: " + e.getMessage());
        }
    }

    private void save() {
        prefs.edit()
                .putString("script_ids", text(scriptIds))
                .putString("auth_key", text(authKey))
                .putString("google_ip", text(googleIp))
                .putString("front_domain", text(frontDomain))
                .putString("extra", text(extra))
                .putBoolean("vpn", vpnMode.isChecked())
                .apply();
    }

    private PyObject bridge() {
        return Python.getInstance().getModule("bridge");
    }

    private static String text(EditText e) {
        return e.getText().toString().trim();
    }

    private TextView label(String value) {
        TextView view = new TextView(this);
        view.setText(value);
        root.addView(view);
        return view;
    }

    private EditText field(String title, String key, String fallback, boolean multiline) {
        label(title);
        EditText edit = new EditText(this);
        edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                | (multiline ? InputType.TYPE_TEXT_FLAG_MULTI_LINE : 0));
        edit.setTextDirection(View.TEXT_DIRECTION_LTR);
        edit.setText(prefs.getString(key, fallback));
        root.addView(edit);
        return edit;
    }

    private Button button(String title, View.OnClickListener action) {
        Button b = new Button(this);
        b.setText(title);
        b.setOnClickListener(action);
        root.addView(b);
        return b;
    }

    private void toast(String value) {
        Toast.makeText(this, value, Toast.LENGTH_LONG).show();
    }
}
