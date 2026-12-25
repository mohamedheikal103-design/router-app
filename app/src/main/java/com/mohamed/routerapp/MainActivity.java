package com.mohamed.routerapp;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.util.Map;
import java.util.Locale;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public class MainActivity extends Activity {
    private static final String ROUTER_URL = "http://192.168.1.1";
    private TextView output;
    private Button speedButton;
    private Button scanButton;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);

        speedButton = addButton(root, "قياس سرعة التحميل (حوالي 10 ميجا)", v -> testSpeed());
        scanButton = addButton(root, "الأجهزة المتصلة", v -> scanDevices());
        addButton(root, "صفحة الراوتر (الباسورد والحظر)", v -> openRouter());
        addButton(root, "منع المواقع الإباحية", v -> showDnsHelp());

        output = new TextView(this);
        output.setTextSize(17);
        output.setPadding(0, pad, 0, 0);
        output.setTextIsSelectable(true);
        root.addView(output);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(root);
        setContentView(scroll);
    }

    private Button addButton(LinearLayout root, String text, View.OnClickListener action) {
        Button button = new Button(this);
        button.setText(text);
        button.setOnClickListener(action);
        root.addView(button);
        return button;
    }

    private void show(String text) {
        runOnUiThread(() -> output.setText(text));
    }

    private void testSpeed() {
        speedButton.setEnabled(false);
        output.setText("جاري القياس...");
        new Thread(() -> {
            try {
                URL url = new URL("https://speed.cloudflare.com/__down?bytes=10000000");
                HttpURLConnection connection = (HttpURLConnection) url.openConnection();
                connection.setConnectTimeout(10000);
                connection.setReadTimeout(10000);
                connection.setUseCaches(false);
                try {
                    if (connection.getResponseCode() != 200) {
                        throw new IOException("HTTP " + connection.getResponseCode());
                    }
                    long bytes = 0;
                    byte[] buffer = new byte[32768];
                    long start = System.nanoTime();
                    try (InputStream in = connection.getInputStream()) {
                        int read;
                        while ((read = in.read(buffer)) != -1) {
                            bytes += read;
                            if (System.nanoTime() - start > 15_000_000_000L) break;
                        }
                    }
                    double seconds = (System.nanoTime() - start) / 1e9;
                    double mbps = bytes * 8 / seconds / 1e6;
                    show(String.format(Locale.US, "سرعة التحميل: %.1f Mbps", mbps));
                } finally {
                    connection.disconnect();
                }
            } catch (IOException e) {
                show("القياس فشل، اتأكد إن النت شغال.");
            }
            runOnUiThread(() -> speedButton.setEnabled(true));
        }).start();
    }

    /** Returns this phone's IPv4 address on Wi-Fi, or null if not on Wi-Fi. */
    private String wifiAddress() {
        ConnectivityManager manager = getSystemService(ConnectivityManager.class);
        for (Network network : manager.getAllNetworks()) {
            NetworkCapabilities caps = manager.getNetworkCapabilities(network);
            LinkProperties link = manager.getLinkProperties(network);
            if (caps == null || link == null
                    || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue;
            for (LinkAddress address : link.getLinkAddresses()) {
                if (address.getAddress() instanceof Inet4Address) {
                    return address.getAddress().getHostAddress();
                }
            }
        }
        return null;
    }

    private void scanDevices() {
        String own = wifiAddress();
        if (own == null) {
            output.setText("وصّل الموبايل بالواي فاي الأول.");
            return;
        }
        scanButton.setEnabled(false);
        output.setText("جاري البحث عن الأجهزة...");
        String prefix = own.substring(0, own.lastIndexOf('.') + 1);
        new Thread(() -> {
            Map<Integer, String> found = new ConcurrentSkipListMap<>();
            ExecutorService pool = Executors.newFixedThreadPool(48);
            for (int i = 1; i < 255; i++) {
                final int host = i;
                pool.execute(() -> {
                    String ip = prefix + host;
                    String name = probe(ip);
                    if (name == null && !ip.equals(own)) return;
                    String label = name == null || name.equals(ip) ? "اسم غير معروف" : name;
                    if (ip.equals(own)) label = "الموبايل ده";
                    if (host == 1) label = "الراوتر";
                    found.put(host, label + "\n" + ip);
                });
            }
            pool.shutdown();
            try {
                pool.awaitTermination(60, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            StringBuilder text = new StringBuilder("عدد الأجهزة اللي ردت: " + found.size() + "\n\n");
            for (String device : found.values()) text.append(device).append("\n\n");
            text.append("ممكن جهاز نايم ميظهرش. القايمة الكاملة في صفحة الراوتر.");
            show(text.toString());
            runOnUiThread(() -> scanButton.setEnabled(true));
        }).start();
    }

    /** Returns the host name (or the IP) if the device answers, otherwise null. */
    private String probe(String ip) {
        try {
            InetAddress address = InetAddress.getByName(ip);
            boolean alive = address.isReachable(700);
            int[] ports = {80, 443, 445, 62078};
            for (int i = 0; !alive && i < ports.length; i++) {
                try (Socket socket = new Socket()) {
                    socket.connect(new InetSocketAddress(address, ports[i]), 300);
                    alive = true;
                } catch (ConnectException e) {
                    // A refused connection still means a device is there.
                    alive = String.valueOf(e.getMessage()).contains("ECONNREFUSED");
                } catch (IOException ignored) {
                    // No answer on this port.
                }
            }
            return alive ? address.getCanonicalHostName() : null;
        } catch (IOException e) {
            return null;
        }
    }

    private void openRouter() {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(ROUTER_URL)));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "مفيش متصفح على الموبايل", Toast.LENGTH_LONG).show();
        }
    }

    private void showDnsHelp() {
        new AlertDialog.Builder(this)
                .setTitle("DNS عائلي")
                .setMessage("من صفحة الراوتر، في إعدادات DNS بتاعة الشبكة المحلية (LAN / DHCP)، حط:\n\n"
                        + "الأساسي: 1.1.1.3\nالاحتياطي: 1.0.0.3\n\n"
                        + "وبعدين اقفل الواي فاي على الأجهزة وافتحه تاني.\n\n"
                        + "ملحوظة: اللي يستخدم VPN أو DNS خاص ممكن يتخطاه.")
                .setPositiveButton("افتح صفحة الراوتر", (d, w) -> openRouter())
                .setNegativeButton("قفل", null)
                .show();
    }
}
