package com.ps3cast;

import android.app.*;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.*;
import android.hardware.display.*;
import android.media.*;
import android.media.projection.*;
import android.os.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;

public class CastService extends Service {
    private MediaProjection projection;
    private VirtualDisplay display;
    private ImageReader reader;
    private HandlerThread thread;
    private ServerSocket server;
    private final ExecutorService pool = Executors.newFixedThreadPool(4);
    private volatile byte[] frame;
    private volatile int jpeg = 65, failures;
    private long lastCapture, lastRequest;
    private Bitmap bitmap;
    private String pin;

    static String localIp() {
        String fallback = null;
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                for (InetAddress a : Collections.list(n.getInetAddresses())) {
                    if (!(a instanceof Inet4Address) || !a.isSiteLocalAddress()) continue;
                    String name = n.getName();
                    if (name.startsWith("wlan") || name.startsWith("ap") || name.startsWith("swlan"))
                        return a.getHostAddress();
                    if (name.startsWith("eth")) fallback = a.getHostAddress();
                }
            }
        } catch (SocketException ignored) {}
        return fallback;
    }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent i, int flags, int id) {
        if (i == null || projection != null) return START_NOT_STICKY;
        Notification.Builder nb;
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager.class).createNotificationChannel(
                    new NotificationChannel("cast", "Cast", NotificationManager.IMPORTANCE_LOW));
            nb = new Notification.Builder(this, "cast");
        } else nb = new Notification.Builder(this);
        Notification note = nb.setContentTitle("شاشتك تُبث الآن")
                .setSmallIcon(android.R.drawable.ic_menu_share).build();
        if (Build.VERSION.SDK_INT >= 29)
            startForeground(1, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        else startForeground(1, note);

        pin = i.getStringExtra("pin");
        int q = i.getIntExtra("quality", 1);
        int w = new int[]{640, 960, 1280}[q], h = new int[]{360, 540, 720}[q];
        thread = new HandlerThread("capture");
        thread.start();
        Handler handler = new Handler(thread.getLooper());
        projection = getSystemService(MediaProjectionManager.class)
                .getMediaProjection(i.getIntExtra("code", 0), i.getParcelableExtra("data"));
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { stopSelf(); }
        }, handler);
        reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3);
        reader.setOnImageAvailableListener(r -> capture(r, w, h), handler);
        display = projection.createVirtualDisplay("ps3", w, h, 160,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, handler);
        new Thread(this::serve).start();
        return START_NOT_STICKY;
    }

    private void capture(ImageReader r, int w, int h) {
        try (Image img = r.acquireLatestImage()) {
            if (img == null) return;
            long now = SystemClock.elapsedRealtime();
            if (now - lastCapture < 60 && frame != null) return;
            lastCapture = now;
            Image.Plane p = img.getPlanes()[0];
            int stride = p.getRowStride() / p.getPixelStride();
            if (bitmap == null) bitmap = Bitmap.createBitmap(stride, h, Bitmap.Config.ARGB_8888);
            bitmap.copyPixelsFromBuffer(p.getBuffer());
            Bitmap out = stride == w ? bitmap : Bitmap.createBitmap(bitmap, 0, 0, w, h);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            out.compress(Bitmap.CompressFormat.JPEG, jpeg, bytes);
            frame = bytes.toByteArray();
            if (out != bitmap) out.recycle();
        }
    }

    private void serve() {
        try {
            server = new ServerSocket(8080, 8, InetAddress.getByName(localIp()));
            while (!server.isClosed()) {
                Socket s = server.accept();
                pool.execute(() -> handle(s));
            }
        } catch (Exception e) { stopSelf(); }
    }

    private void handle(Socket s) {
        try (Socket c = s) {
            if (!c.getInetAddress().isSiteLocalAddress() || failures >= 10) return;
            c.setSoTimeout(3000);
            String line = new BufferedReader(new InputStreamReader(c.getInputStream())).readLine();
            if (line == null || line.split(" ").length < 2) return;
            String path = line.split(" ")[1].split("\\?")[0];
            OutputStream o = c.getOutputStream();
            if (path.equals("/" + pin)) {
                String html = "<html><body style='margin:0;background:#000;text-align:center'>"
                        + "<img id='s'><script>var s=document.getElementById('s'),n=0;"
                        + "function next(){s.src='/" + pin + "/f.jpg?'+(n++);}"
                        + "s.onload=function(){var W=window.innerWidth,H=window.innerHeight;"
                        + "var k=Math.min(W/s.naturalWidth,H/s.naturalHeight);"
                        + "if(k){s.width=Math.floor(s.naturalWidth*k);}setTimeout(next,30);};"
                        + "s.onerror=function(){setTimeout(next,1000);};next();</script></body></html>";
                send(o, "text/html", html.getBytes("UTF-8"));
            } else if (path.equals("/" + pin + "/f.jpg") && frame != null) {
                adapt();
                send(o, "image/jpeg", frame);
            } else {
                if (!path.startsWith("/" + pin) && !path.equals("/favicon.ico")) failures++;
                o.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes());
            }
        } catch (IOException ignored) {}
    }

    // يخفض الجودة عند بطء الشبكة ويرفعها عند سرعتها
    private synchronized void adapt() {
        long now = SystemClock.elapsedRealtime(), gap = now - lastRequest;
        lastRequest = now;
        if (gap > 250) jpeg = Math.max(30, jpeg - 5);
        else if (gap < 120) jpeg = Math.min(80, jpeg + 2);
    }

    private void send(OutputStream o, String type, byte[] body) throws IOException {
        o.write(("HTTP/1.1 200 OK\r\nContent-Type: " + type + "\r\nContent-Length: " + body.length
                + "\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n").getBytes());
        o.write(body);
        o.flush();
    }

    @Override public void onDestroy() {
        try { if (server != null) server.close(); } catch (IOException ignored) {}
        pool.shutdownNow();
        if (display != null) display.release();
        if (projection != null) projection.stop();
        if (thread != null) thread.quitSafely();
        frame = null;
    }
}
