package eu.saier.mobile.concept;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.DhcpInfo;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiManager;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;

/**
 * Wi-Fi link to the SCoM WLAN module of a SAIER dosing system, the same way SAIER System Center talks to it:
 * one raw HTTP POST /dirapi per request over a plain TCP socket (192.168.4.1:80 or 192.168.1.1:8000).
 * The socket is bound to the phone's Wi-Fi network, so it works even when that network has no internet
 * and Android would otherwise send the traffic over mobile data.
 */
@CapacitorPlugin(name = "ScomNet")
public class ScomNetPlugin extends Plugin {

    private Network wifiNetwork() {
        ConnectivityManager cm = (ConnectivityManager) getContext().getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return null;
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities c = cm.getNetworkCapabilities(n);
            if (c != null && c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return n;
        }
        return null;
    }

    private static String ip(int a) {
        return (a & 255) + "." + ((a >> 8) & 255) + "." + ((a >> 16) & 255) + "." + ((a >> 24) & 255);
    }

    @PluginMethod
    public void info(PluginCall call) {
        JSObject r = new JSObject();
        Network n = wifiNetwork();
        r.put("wifi", n != null);
        try {
            WifiManager wm = (WifiManager) getContext().getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            DhcpInfo d = wm != null ? wm.getDhcpInfo() : null;
            if (d != null && d.gateway != 0) r.put("gateway", ip(d.gateway));
            if (d != null && d.ipAddress != 0) r.put("ip", ip(d.ipAddress));
        } catch (Exception ignored) { }
        call.resolve(r);
    }

    @PluginMethod
    public void post(final PluginCall call) {
        final String host = call.getString("host", "192.168.4.1");
        final int port = call.getInt("port", 80);
        final int timeout = call.getInt("timeout", 4000);
        final int connectTimeout = call.getInt("connectTimeout", Math.min(timeout, 3000));
        final byte[] body = hex(call.getString("hex", ""));
        new Thread(() -> {
            Socket s = null;
            long t0 = System.currentTimeMillis(), tc = -1;
            boolean connected = false;
            try {
                Network n = wifiNetwork();
                s = n != null ? n.getSocketFactory().createSocket() : new Socket();
                s.setTcpNoDelay(true);
                s.connect(new InetSocketAddress(host, port), Math.max(1000, Math.min(connectTimeout, 8000)));
                connected = true; tc = System.currentTimeMillis() - t0;
                s.setSoTimeout(timeout);
                // exactly as System Center sends it: header and body in one write
                byte[] head = ("POST /dirapi HTTP/1.1\r\nHost: " + host + "\r\nContent-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
                byte[] req = new byte[head.length + body.length];
                System.arraycopy(head, 0, req, 0, head.length);
                System.arraycopy(body, 0, req, head.length, body.length);
                OutputStream out = s.getOutputStream();
                out.write(req);
                out.flush();
                InputStream in = s.getInputStream();
                ByteArrayOutputStream acc = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                long t1 = System.currentTimeMillis(), end = t1 + timeout;
                int want = -1;
                boolean closed = false;
                while (System.currentTimeMillis() < end) {
                    int k;
                    try { k = in.read(buf); } catch (SocketTimeoutException e) { break; }
                    if (k < 0) { closed = true; break; }
                    acc.write(buf, 0, k);
                    if (want < 0) want = expected(acc.toByteArray());
                    if (want >= 0 && acc.size() >= want) break;
                    // like System Center: once data has arrived, wait only briefly for the rest
                    if (want < 0) s.setSoTimeout(400);
                }
                JSObject r = new JSObject();
                r.put("hex", hex(acc.toByteArray()));
                r.put("viaWifi", n != null);
                r.put("connected", true);
                r.put("connectMs", tc);
                r.put("waitMs", System.currentTimeMillis() - t1);
                r.put("closed", closed);
                call.resolve(r);
            } catch (Exception e) {
                call.reject("Wi-Fi request failed: " + e.getMessage() + (connected ? " (connected after " + tc + " ms)" : ""), connected ? "NET_READ" : "NET_CONNECT");
            } finally {
                try { if (s != null) s.close(); } catch (Exception ignored) { }
            }
        }).start();
    }

    /** Total length of the HTTP answer once the header is complete (header + Content-Length), else -1. */
    private static int expected(byte[] b) {
        String t = new String(b, StandardCharsets.ISO_8859_1);
        int h = t.indexOf("\r\n\r\n");
        if (h < 0) return -1;
        String head = t.substring(0, h).toLowerCase();
        int i = head.indexOf("content-length:");
        if (i < 0) return -1;
        int j = head.indexOf("\r\n", i);
        try {
            return h + 4 + Integer.parseInt(head.substring(i + 15, j < 0 ? head.length() : j).trim());
        } catch (Exception e) {
            return -1;
        }
    }

    private static byte[] hex(String s) {
        s = s.replaceAll("[^0-9A-Fa-f]", "");
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) out[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return out;
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(String.format("%02X", x & 0xFF));
        return sb.toString();
    }
}
