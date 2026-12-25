package com.mhr.relay;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.net.ProxyInfo;
import android.net.VpnService;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.system.OsConstants;
import android.widget.Toast;

import com.chaquo.python.PyObject;
import com.chaquo.python.Python;

/** Runs the Python proxy, and optionally points the browsers at it via a VPN. */
public class ProxyService extends VpnService {
    static final String ACTION_STOP = "com.mhr.relay.STOP";
    static final String EXTRA_CONFIG = "config";
    static final String EXTRA_VPN = "vpn";
    static final int HTTP_PORT = 8085;
    static final int SOCKS_PORT = 1080;

    /** True from start until stop is pressed or the proxy dies. */
    static volatile boolean running;

    /** Number of the current run; an old thread must not stop a newer one. */
    private int session;

    private static final String[] BROWSERS = {
        "com.android.chrome", "com.brave.browser", "com.microsoft.emmx",
        "com.sec.android.app.sbrowser", "org.mozilla.firefox"
    };

    private ParcelFileDescriptor vpn;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || ACTION_STOP.equals(intent.getAction())) {
            shutdown();
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        if (running) return START_NOT_STICKY;
        running = true;
        showNotification();

        if (intent.getBooleanExtra(EXTRA_VPN, false)) startVpn();

        final String config = intent.getStringExtra(EXTRA_CONFIG);
        final PyObject bridge = Python.getInstance().getModule("bridge");
        final PyObject run = bridge.callAttr("prepare");
        final int mine = ++session;
        new Thread(() -> {
            try {
                bridge.callAttr("start", run, config,
                        getFilesDir().getAbsolutePath(), getCacheDir().getAbsolutePath());
            } catch (Exception e) {
                if (mine == session) toast("خطا: " + e.getMessage());
            } finally {
                new Handler(Looper.getMainLooper()).post(() -> {
                    if (mine != session || !running) return;
                    shutdown();
                    stopSelf();
                });
            }
        }, "proxy").start();
        return START_NOT_STICKY;
    }

    private void startVpn() {
        if (Build.VERSION.SDK_INT < 29) return;
        try {
            // No routes: nothing goes through the tunnel. The VPN only hands
            // the local HTTP proxy to the browsers listed below.
            Builder builder = new Builder()
                    .setSession("MHR Relay")
                    .addAddress("10.111.0.2", 32)
                    .allowFamily(OsConstants.AF_INET)
                    .allowFamily(OsConstants.AF_INET6)
                    .setHttpProxy(ProxyInfo.buildDirectProxy("127.0.0.1", HTTP_PORT));
            int found = 0;
            for (String name : BROWSERS) {
                try {
                    builder.addAllowedApplication(name);
                    found++;
                } catch (PackageManager.NameNotFoundException ignored) {
                    // not installed
                }
            }
            // With an empty list the VPN would apply to every app, this one included.
            if (found == 0) {
                toast("مرورگر پشتیبانی‌شده پیدا نشد؛ پراکسی را دستی تنظیم کنید.");
                return;
            }
            vpn = builder.establish();
            if (vpn == null) toast("اجازه‌ی VPN داده نشد.");
        } catch (Exception e) {
            toast("VPN: " + e.getMessage());
        }
    }

    private void closeVpn() {
        if (vpn == null) return;
        try {
            vpn.close();
        } catch (Exception ignored) {
        }
        vpn = null;
    }

    private void shutdown() {
        if (!running) return;
        running = false;
        closeVpn();
        stopForeground(true);
        Python.getInstance().getModule("bridge").callAttr("stop");
    }

    @Override
    public void onRevoke() {
        shutdown();
    }

    @Override
    public void onDestroy() {
        shutdown();
        super.onDestroy();
    }

    private void toast(String text) {
        new Handler(Looper.getMainLooper()).post(
                () -> Toast.makeText(getApplicationContext(), text, Toast.LENGTH_LONG).show());
    }

    private void showNotification() {
        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager.class).createNotificationChannel(
                    new NotificationChannel("proxy", "Proxy", NotificationManager.IMPORTANCE_LOW));
            builder = new Notification.Builder(this, "proxy");
        } else {
            builder = new Notification.Builder(this);
        }
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, ProxyService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE);
        Notification notification = builder
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle("MHR Relay روشن است")
                .setContentIntent(open)
                .addAction(new Notification.Action.Builder(null, "خاموش", stop).build())
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(1, notification);
        }
    }
}
