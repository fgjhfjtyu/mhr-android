package com.mhr.relay;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.ImageView;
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

    private static final int CARD = 0xFF15293E;
    private static final int TEXT = 0xFFFFF4E0;
    private static final int MUTED = 0xFF91A7BC;
    private static final int AMBER = 0xFFF2A541;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private EditText scriptIds, authKey, googleIp, frontDomain, extra;
    private CheckBox vpnMode;
    private PowerButton power;
    private TextView status, hint, log;
    private SharedPreferences prefs;

    private final Runnable refresh = new Runnable() {
        @Override
        public void run() {
            boolean on = ProxyService.running;
            boolean ready = on && bridge().callAttr("ready").toBoolean();
            power.setState(ready ? PowerButton.ON : on ? PowerButton.STARTING : PowerButton.OFF);
            status.setText(ready ? "آماده است" : on ? "در حال آماده شدن…" : "خاموش");
            hint.setText(ready ? "حالا مرورگر را باز کنید"
                    : on ? "چند لحظه صبر کنید" : "برای روشن کردن دکمه را بزنید");
            String lines = bridge().callAttr("logs").toString();
            // Redrawing unchanged text five times a second only wastes CPU.
            if (!lines.contentEquals(log.getText())) log.setText(lines);
            handler.postDelayed(this, 200);
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("config", MODE_PRIVATE);

        LinearLayout root = column();
        root.setPadding(dp(20), dp(20), dp(20), dp(28));
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_logo);
        logo.setBackground(shape(0xFF14283C, 14));
        header.addView(logo, new LinearLayout.LayoutParams(dp(52), dp(52)));
        TextView name = text("MHR Relay", 22, TEXT);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setPadding(dp(8), 0, dp(8), 0);
        header.addView(name);
        root.addView(header);

        power = new PowerButton(this);
        power.setOnClickListener(v -> {
            if (ProxyService.running) {
                startService(new Intent(this, ProxyService.class)
                        .setAction(ProxyService.ACTION_STOP));
                power.setState(PowerButton.OFF);
                status.setText("خاموش");
                hint.setText("برای روشن کردن دکمه را بزنید");
            } else {
                onStartClicked();
            }
        });
        LinearLayout.LayoutParams round = new LinearLayout.LayoutParams(dp(188), dp(188));
        round.gravity = Gravity.CENTER_HORIZONTAL;
        round.setMargins(0, dp(28), 0, dp(14));
        root.addView(power, round);
        status = text("", 20, TEXT);
        status.setGravity(Gravity.CENTER);
        root.addView(status);
        hint = text("", 13, MUTED);
        hint.setGravity(Gravity.CENTER);
        root.addView(hint);

        LinearLayout setup = card(root, "اتصال به اسکریپت گوگل");
        scriptIds = field(setup, "Deployment ID", "script_ids", "", true);
        authKey = field(setup, "رمز (AUTH_KEY)", "auth_key", "", false);
        authKey.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        action(setup, "کپی Code.gs (اگر رمز خالی باشد، می‌سازد)", v -> copyCodeGs());

        LinearLayout tools = card(root, "ابزارها");
        action(tools, "ذخیره‌ی گواهی CA", v -> {
            Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/x-x509-ca-cert")
                    .putExtra(Intent.EXTRA_TITLE, "mhr-ca.crt");
            startActivityForResult(i, REQ_SAVE_CA);
        });
        action(tools, "پیدا کردن سریع‌ترین Google IP", v -> {
            toast("در حال اسکن؛ نتیجه در گزارش می‌آید.");
            String domain = text(frontDomain);
            new Thread(() -> bridge().callAttr("scan", domain)).start();
        });

        LinearLayout advanced = fold(root, "تنظیمات پیشرفته");
        googleIp = field(advanced, "Google IP", "google_ip", "216.239.38.120", false);
        frontDomain = field(advanced, "Front domain", "front_domain", "www.google.com", false);
        extra = field(advanced, "تنظیمات اضافه (JSON، اختیاری)", "extra", "", true);
        vpnMode = new CheckBox(this);
        vpnMode.setText("تنظیم خودکار پراکسی مرورگر (اندروید ۱۰ به بالا)");
        vpnMode.setTextColor(TEXT);
        vpnMode.setEnabled(Build.VERSION.SDK_INT >= 29);
        vpnMode.setChecked(Build.VERSION.SDK_INT >= 29 && prefs.getBoolean("vpn", true));
        advanced.addView(vpnMode);

        LinearLayout report = fold(root, "گزارش برنامه");
        report.addView(text("HTTP 127.0.0.1:" + ProxyService.HTTP_PORT, 12, MUTED));
        log = text("", 11, MUTED);
        log.setTextIsSelectable(true);
        log.setTextDirection(View.TEXT_DIRECTION_LTR);
        report.addView(log);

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
        power.setState(PowerButton.STARTING);
        status.setText("در حال آماده شدن…");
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
        if (!key.isEmpty() && key.length() < 8) {
            toast("رمز باید حداقل ۸ حرف باشد.");
            return;
        }
        if (key.isEmpty()) {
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

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private TextView text(String value, int size, int color) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    private GradientDrawable shape(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radius));
        return d;
    }

    private LinearLayout.LayoutParams spaced(int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(top);
        return p;
    }

    private LinearLayout card(LinearLayout parent, String title) {
        LinearLayout box = column();
        box.setBackground(shape(CARD, 20));
        box.setPadding(dp(16), dp(14), dp(16), dp(16));
        TextView heading = text(title, 15, TEXT);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(heading);
        parent.addView(box, spaced(20));
        return box;
    }

    /** A card whose content opens and closes when its title is tapped. */
    private LinearLayout fold(LinearLayout parent, String title) {
        LinearLayout box = card(parent, title + "  ▾");
        LinearLayout body = column();
        body.setVisibility(View.GONE);
        box.addView(body, spaced(4));
        box.getChildAt(0).setPadding(0, dp(4), 0, dp(4));
        box.getChildAt(0).setOnClickListener(v -> body.setVisibility(
                body.getVisibility() == View.GONE ? View.VISIBLE : View.GONE));
        return body;
    }

    private EditText field(LinearLayout parent, String title, String key,
                           String fallback, boolean multiline) {
        parent.addView(text(title, 12, MUTED), spaced(12));
        EditText edit = new EditText(this);
        edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                | (multiline ? InputType.TYPE_TEXT_FLAG_MULTI_LINE : 0));
        edit.setTextDirection(View.TEXT_DIRECTION_LTR);
        edit.setTextSize(14);
        edit.setTextColor(TEXT);
        edit.setBackground(shape(0xFF0E1C2B, 12));
        edit.setPadding(dp(12), dp(10), dp(12), dp(10));
        edit.setText(prefs.getString(key, fallback));
        parent.addView(edit, spaced(4));
        return edit;
    }

    private void action(LinearLayout parent, String title, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(title);
        b.setAllCaps(false);
        b.setTextColor(AMBER);
        b.setStateListAnimator(null);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x44F2A541),
                shape(Color.TRANSPARENT, 12), shape(Color.WHITE, 12)));
        parent.addView(b, spaced(6));
        b.setOnClickListener(listener);
    }

    private void toast(String value) {
        Toast.makeText(this, value, Toast.LENGTH_LONG).show();
    }
}
