package com.rfy.ordercore.partnertabs;

import android.util.Base64;

import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.concurrent.ExecutorService;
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
        queue.execute(() -> {
            try (Socket socket = new Socket()) {
                byte[] bytes = Base64.decode(data, Base64.DEFAULT);
                socket.connect(new InetSocketAddress(host, port), 4000);
                socket.setSoTimeout(8000);
                OutputStream out = socket.getOutputStream();
                int at = 0;
                while (at < bytes.length) {
                    int n = Math.min(4096, bytes.length - at);
                    out.write(bytes, at, n);
                    at += n;
                }
                out.flush();
                try { Thread.sleep(300); } catch (InterruptedException ignored) { }
                call.resolve();
            } catch (Exception e) {
                call.reject("unreachable");
            }
        });
    }
}
