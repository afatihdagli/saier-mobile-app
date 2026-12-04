package eu.saier.mobile.concept;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.Build;
import androidx.core.content.ContextCompat;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.hoho.android.usbserial.driver.FtdiSerialDriver;
import com.hoho.android.usbserial.driver.UsbSerialDriver;
import com.hoho.android.usbserial.driver.UsbSerialPort;
import com.hoho.android.usbserial.driver.UsbSerialProber;
import com.hoho.android.usbserial.util.SerialInputOutputManager;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Locale;
import java.util.List;
import java.util.Set;

/**
 * USB serial link to a SAIER dosing system through the optical adapter (FTDI) or a USB-C port.
 *
 * Writes are limited to the System Center commands the app uses to program a device
 * (block write 0x800B, clock 0x800C/0x800E, name 0x8018, configuration 0x801C/0x801E).
 * Every other command with bit 0x8000 (event delete, bootloader, passwords) is refused here as well.
 */
@CapacitorPlugin(name = "UsbSerial")
public class UsbSerialPlugin extends Plugin implements SerialInputOutputManager.Listener {

    private static final String ACTION_PERMISSION = "eu.saier.mobile.concept.USB_PERMISSION";
    private static final Set<Integer> ALLOWED_WRITES = new HashSet<>(java.util.Arrays.asList(0x800B, 0x800C, 0x800E, 0x8018, 0x801C, 0x801E));

    private UsbSerialPort port;
    private SerialInputOutputManager io;
    private PluginCall pendingConnect;
    private BroadcastReceiver receiver;

    @Override
    public void load() {
        receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                String action = intent.getAction();
                if (ACTION_PERMISSION.equals(action)) {
                    boolean granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false);
                    PluginCall call = pendingConnect;
                    pendingConnect = null;
                    if (call == null) return;
                    if (granted) openPort(call);
                    else call.reject("USB permission was not granted", "PERMISSION_DENIED");
                } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(action)) {
                    boolean wasOpen = port != null;
                    closePort();
                    JSObject o = new JSObject();
                    o.put("wasOpen", wasOpen);
                    notifyListeners("detached", o);
                }
            }
        };
        IntentFilter filter = new IntentFilter();
        filter.addAction(ACTION_PERMISSION);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        ContextCompat.registerReceiver(getContext(), receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED);
    }

    private UsbManager manager() {
        return (UsbManager) getContext().getSystemService(Context.USB_SERVICE);
    }

    /* v0.10.2: the default table plus any FTDI chip (VID 0403) with a vendor-specific product id */
    private List<UsbSerialDriver> allDrivers(UsbManager m) {
        List<UsbSerialDriver> out = new ArrayList<>(UsbSerialProber.getDefaultProber().findAllDrivers(m));
        Set<Integer> seen = new HashSet<>();
        for (UsbSerialDriver d : out) seen.add(d.getDevice().getDeviceId());
        for (UsbDevice dev : m.getDeviceList().values()) {
            if (!seen.contains(dev.getDeviceId()) && dev.getVendorId() == 0x0403) {
                try { out.add(new FtdiSerialDriver(dev)); } catch (Exception ignored) { }
            }
        }
        return out;
    }

    private UsbSerialDriver findDriver(Integer deviceId) {
        List<UsbSerialDriver> drivers = allDrivers(manager());
        for (UsbSerialDriver d : drivers) {
            if (deviceId == null || d.getDevice().getDeviceId() == deviceId) return d;
        }
        return null;
    }

    private JSObject describe(UsbDevice dev, String driver, UsbManager m) {
        JSObject o = new JSObject();
        o.put("deviceId", dev.getDeviceId());
        o.put("vendorId", dev.getVendorId());
        o.put("productId", dev.getProductId());
        try { o.put("name", dev.getProductName()); } catch (Exception ignored) { }
        try { o.put("manufacturer", dev.getManufacturerName()); } catch (Exception ignored) { }
        o.put("driver", driver);
        o.put("serial", driver != null);
        o.put("permission", m.hasPermission(dev));
        o.put("devClass", dev.getDeviceClass());
        StringBuilder ifs = new StringBuilder();
        for (int i = 0; i < dev.getInterfaceCount(); i++) {
            UsbInterface itf = dev.getInterface(i);
            if (i > 0) ifs.append(',');
            ifs.append(String.format(Locale.ROOT, "%02X/%02X", itf.getInterfaceClass(), itf.getInterfaceSubclass()));
        }
        o.put("ifaces", ifs.toString());
        return o;
    }

    @PluginMethod
    public void list(PluginCall call) {
        UsbManager m = manager();
        JSArray arr = new JSArray();
        Set<Integer> seen = new HashSet<>();
        for (UsbSerialDriver d : allDrivers(m)) {
            UsbDevice dev = d.getDevice();
            seen.add(dev.getDeviceId());
            arr.put(describe(dev, d.getClass().getSimpleName().replace("SerialDriver", ""), m));
        }
        for (UsbDevice dev : m.getDeviceList().values()) {
            if (!seen.contains(dev.getDeviceId())) arr.put(describe(dev, null, m));
        }
        JSObject r = new JSObject();
        r.put("devices", arr);
        r.put("open", port != null);
        call.resolve(r);
    }

    @PluginMethod
    public void connect(PluginCall call) {
        UsbSerialDriver drv = findDriver(call.getInt("deviceId"));
        if (drv == null) {
            call.reject("No USB serial adapter found", "NO_DEVICE");
            return;
        }
        UsbManager m = manager();
        if (!m.hasPermission(drv.getDevice())) {
            pendingConnect = call;
            Intent intent = new Intent(ACTION_PERMISSION).setPackage(getContext().getPackageName());
            int flags = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
            PendingIntent pi = PendingIntent.getBroadcast(getContext(), 0, intent, flags);
            m.requestPermission(drv.getDevice(), pi);
            return;
        }
        openPort(call);
    }

    private void openPort(PluginCall call) {
        int baud = call.getInt("baudRate", 9600);
        boolean dtr = Boolean.TRUE.equals(call.getBoolean("dtr", false));
        boolean rts = Boolean.TRUE.equals(call.getBoolean("rts", false));
        try {
            closePort();
            UsbSerialDriver drv = findDriver(call.getInt("deviceId"));
            if (drv == null) {
                call.reject("The adapter was disconnected", "NO_DEVICE");
                return;
            }
            UsbDeviceConnection conn = manager().openDevice(drv.getDevice());
            if (conn == null) {
                call.reject("The adapter could not be opened", "OPEN_FAILED");
                return;
            }
            port = drv.getPorts().get(0);
            port.open(conn);
            port.setParameters(baud, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE);
            try { port.setDTR(dtr); } catch (Exception ignored) { }
            try { port.setRTS(rts); } catch (Exception ignored) { }
            io = new SerialInputOutputManager(port, this);
            io.start();
            JSObject r = new JSObject();
            r.put("baudRate", baud);
            r.put("driver", drv.getClass().getSimpleName().replace("SerialDriver", ""));
            call.resolve(r);
        } catch (Exception e) {
            closePort();
            call.reject("Opening the adapter failed: " + e.getMessage(), "OPEN_FAILED");
        }
    }

    @PluginMethod
    public void setBaudRate(PluginCall call) {
        if (port == null) {
            call.reject("Not connected", "NOT_OPEN");
            return;
        }
        try {
            port.setParameters(call.getInt("baudRate", 9600), 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE);
            call.resolve();
        } catch (Exception e) {
            call.reject("Changing the speed failed: " + e.getMessage(), "IO");
        }
    }

    @PluginMethod
    public void write(PluginCall call) {
        if (port == null) {
            call.reject("Not connected", "NOT_OPEN");
            return;
        }
        byte[] b = hex(call.getString("hex", ""));
        // Safety: a SAIER frame starts with 0x01, the command code sits in bytes 11-12 (little endian).
        if (b.length >= 13 && b[0] == 0x01 && ((b[12] & 0x80) != 0)) {
            int cmd = (b[11] & 0xFF) | ((b[12] & 0xFF) << 8);
            if (!ALLOWED_WRITES.contains(cmd)) {
                call.reject("This command is not allowed from the app", "BLOCKED");
                return;
            }
        }
        try {
            port.write(b, 1000);
            call.resolve();
        } catch (Exception e) {
            call.reject("Sending failed: " + e.getMessage(), "IO");
        }
    }

    @PluginMethod
    public void setLines(PluginCall call) {
        if (port == null) {
            call.reject("Not connected", "NOT_OPEN");
            return;
        }
        try {
            port.setDTR(Boolean.TRUE.equals(call.getBoolean("dtr", false)));
            port.setRTS(Boolean.TRUE.equals(call.getBoolean("rts", false)));
            call.resolve();
        } catch (Exception e) {
            call.reject("Setting DTR/RTS failed: " + e.getMessage(), "IO");
        }
    }

    @PluginMethod
    public void disconnect(PluginCall call) {
        closePort();
        call.resolve();
    }

    @Override
    public void onNewData(byte[] data) {
        JSObject o = new JSObject();
        o.put("hex", hex(data));
        notifyListeners("data", o);
    }

    @Override
    public void onRunError(Exception e) {
        JSObject o = new JSObject();
        o.put("message", String.valueOf(e.getMessage()));
        notifyListeners("error", o);
    }

    private void closePort() {
        if (io != null) {
            try { io.stop(); } catch (Exception ignored) { }
            io = null;
        }
        if (port != null) {
            try { port.close(); } catch (Exception ignored) { }
            port = null;
        }
    }

    @Override
    protected void handleOnDestroy() {
        closePort();
        try { getContext().unregisterReceiver(receiver); } catch (Exception ignored) { }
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
