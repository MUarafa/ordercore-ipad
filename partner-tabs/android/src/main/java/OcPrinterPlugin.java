package com.rfy.ordercore.partnertabs;

import android.util.Base64;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

// Sends a ready page to a receipt printer on the shop's own network (Wi-Fi or cable), one job at a time.
// Only private network addresses are accepted: the app can never be told to connect anywhere else.
@CapacitorPlugin(name = "OcPrinter")
public class OcPrinterPlugin extends Plugin {

    private static final Pattern PRIVATE = Pattern.compile(
        "^(10\\.(25[0-5]|2[0-4]\\d|1?\\d?\\d)|192\\.168|172\\.(1[6-9]|2\\d|3[01])|169\\.254)\\.(25[0-5]|2[0-4]\\d|1?\\d?\\d)\\.(25[0-5]|2[0-4]\\d|1?\\d?\\d)$");
    private final ExecutorService queue = Executors.newSingleThreadExecutor();

    @PluginMethod
    public void send(final PluginCall call) {
        final String host = call.getString("host", "");
        final int port = call.getInt("port", 9100);
        final String data = call.getString("data", "");
        if (host == null || !PRIVATE.matcher(host).matches() || port < 1 || port > 65535 || data == null || data.isEmpty() || data.length() > 6000000) {
            call.reject("bad_printer");
            return;
        }
        final boolean wantStatus = Boolean.TRUE.equals(call.getBoolean("status", false));
        queue.execute(() -> {
            boolean written = false;
            try (Socket socket = new Socket()) {
                byte[] bytes = Base64.decode(data, Base64.DEFAULT);
                socket.connect(new InetSocketAddress(host, port), 2000);
                socket.setSoTimeout(5000);
                OutputStream out = socket.getOutputStream();
                written = true;
                int at = 0;
                while (at < bytes.length) {
                    int n = Math.min(4096, bytes.length - at);
                    out.write(bytes, at, n);
                    at += n;
                }
                out.flush();
                JSObject r = new JSObject();
                JSArray status = new JSArray();
                if (wantStatus) {
                    // ask the printer how it is (online, cover, paper): a page that left the tablet is not yet a page on paper
                    try {
                        socket.setSoTimeout(500);
                        InputStream in = socket.getInputStream();
                        for (int q : new int[] { 1, 2, 4 }) {
                            out.write(new byte[] { 0x10, 0x04, (byte) q });
                            out.flush();
                            int b = in.read();
                            if (b < 0) break;
                            status.put(b);
                        }
                    } catch (Exception ignored) { }
                }
                try { Thread.sleep(300); } catch (InterruptedException ignored) { }
                r.put("status", status);
                call.resolve(r);
            } catch (Exception e) {
                call.reject(written ? "partial" : "unreachable");
            }
        });
    }

    // Looks on the shop network (the same network the tablet is on) for machines that answer on the printer port.
    @PluginMethod
    public void scan(final PluginCall call) {
        final int port = call.getInt("port", 9100);
        final int timeout = Math.max(200, Math.min(2000, call.getInt("timeout", 700)));
        new Thread(() -> {
            final List<String> found = Collections.synchronizedList(new ArrayList<String>());
            final List<String> bases = new ArrayList<>();
            String self = "";
            try {
                Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
                while (nis != null && nis.hasMoreElements()) {
                    NetworkInterface ni = nis.nextElement();
                    if (!ni.isUp() || ni.isLoopback()) continue;
                    Enumeration<InetAddress> as = ni.getInetAddresses();
                    while (as.hasMoreElements()) {
                        InetAddress a = as.nextElement();
                        if (!(a instanceof Inet4Address)) continue;
                        String ip = a.getHostAddress();
                        if (ip == null || !PRIVATE.matcher(ip).matches()) continue;
                        String base = ip.substring(0, ip.lastIndexOf('.') + 1);
                        if (!bases.contains(base)) bases.add(base);
                        if (self.isEmpty()) self = ip;
                    }
                }
            } catch (Exception ignored) { }
            final String me = self;
            ExecutorService pool = Executors.newFixedThreadPool(64);
            for (final String base : bases) {
                for (int i = 1; i <= 254; i++) {
                    final String host = base + i;
                    if (host.equals(me)) continue;
                    pool.execute(() -> {
                        try (Socket socket = new Socket()) {
                            socket.connect(new InetSocketAddress(host, port), timeout);
                            found.add(host);
                        } catch (Exception ignored) { }
                    });
                }
            }
            pool.shutdown();
            try { pool.awaitTermination(20, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
            List<String> sorted = new ArrayList<>(found);
            Collections.sort(sorted);
            JSArray hosts = new JSArray();
            for (String h : sorted) hosts.put(h);
            JSObject r = new JSObject();
            r.put("hosts", hosts);
            r.put("self", me);
            call.resolve(r);
        }).start();
    }
}
