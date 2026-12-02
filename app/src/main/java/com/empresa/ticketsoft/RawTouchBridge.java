package com.empresa.ticketsoft;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Display;
import android.view.MotionEvent;
import android.view.WindowManager;
import android.webkit.WebView;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;

/**
 * Android calibra mal este digitalizador especifico (wch.cn TouchScreen,
 * vendor 0x27c0): "OrientationAware"/"Orientation: Rotation90" en
 * InputReader queda comparando la orientacion "instalada" de la pantalla
 * contra la rotacion actual y el resultado no coincide con lo que
 * realmente se ve en pantalla -- confirmado con datos: tocar una esquina
 * cae en otra, tocar el centro activa un boton de otra zona. Ni reiniciar
 * la pantalla ni forzar una re-enumeracion USB del sensor cambia ese
 * calculo.
 *
 * Esta clase bypasea por completo el calculo roto de Android: lee el
 * evento crudo del kernel (/dev/input/event2, legible sin permisos
 * especiales porque el dispositivo es 0666 y SELinux esta en modo
 * permissive en este equipo), calcula la posicion correcta con una
 * formula fija, e inyecta el toque ya corregido directo al WebView -- el
 * toque que entrega Android por el camino normal se descarta en
 * MainActivity.dispatchTouchEvent.
 *
 * Formula confirmada con un calibrado de 5 puntos (4 esquinas + centro,
 * cada toque con su posicion esperada conocida de antemano, no inferida):
 * mapeo DIRECTO del sensor crudo (X:0-16383, Y:0-9599) a la pantalla
 * landscape (misma orientacion en ambos estados de hw-rotation vistos en
 * este equipo), sin transponer ni invertir ejes.
 */
public class RawTouchBridge {

    private static final String TAG = "RawTouchBridge";
    private static final String EVENT_DEVICE = "/dev/input/event2";
    private static final float RAW_X_MAX = 16383f;
    private static final float RAW_Y_MAX = 9599f;

    private final WebView webView;
    private final Context context;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private Thread readerThread;
    private volatile boolean running = false;
    private long downTime = 0;

    // Toques consistentemente desplazados hacia arriba (ej. en listas de
    // opciones apretadas: tocar un item seleccionaba el de ARRIBA) --
    // causado por usar context.getResources().getDisplayMetrics(), que en
    // este equipo no reporta el alto FISICO real de la pantalla (parece
    // descontar la barra de navegacion aunque el kiosko dibuja a pantalla
    // completa en modo inmersivo). dumpsys display confirma el panel real
    // en 800x1280; Display.getRealMetrics() es la forma correcta de
    // obtener ESO, sin que lo afecten insets/decoraciones de la Activity.
    private DisplayMetrics realDisplayMetrics;

    private DisplayMetrics obtenerMetricasReales() {
        if (realDisplayMetrics == null) {
            realDisplayMetrics = new DisplayMetrics();
            WindowManager wm =
                    (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
            Display display = wm.getDefaultDisplay();
            display.getRealMetrics(realDisplayMetrics);
        }
        return realDisplayMetrics;
    }

    public RawTouchBridge(WebView webView, Context context) {
        this.webView = webView;
        this.context = context;
    }

    public void start() {
        if (running) return;
        running = true;
        readerThread = new Thread(this::leer, "RawTouchBridge");
        readerThread.setDaemon(true);
        readerThread.start();
    }

    public void stop() {
        running = false;
        if (readerThread != null) {
            readerThread.interrupt();
        }
    }

    private void leer() {
        Process proceso = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(
                    "su", "0", "sh", "-c", "getevent -lt " + EVENT_DEVICE);
            pb.redirectErrorStream(true);
            proceso = pb.start();
            BufferedReader lector = new BufferedReader(
                    new InputStreamReader(proceso.getInputStream()));

            long curX = 0, curY = 0;
            boolean down = false, downPendiente = false;
            String linea;

            while (running && (linea = lector.readLine()) != null) {
                if (linea.contains("ABS_MT_POSITION_X")) {
                    curX = parsearHex(linea);
                } else if (linea.contains("ABS_MT_POSITION_Y")) {
                    curY = parsearHex(linea);
                } else if (linea.contains("BTN_TOUCH")) {
                    if (linea.trim().endsWith("DOWN")) {
                        down = true;
                        downPendiente = true;
                    } else if (linea.trim().endsWith("UP")) {
                        down = false;
                        enviarEvento(MotionEvent.ACTION_UP, curX, curY);
                    }
                } else if (linea.contains("SYN_REPORT") && down) {
                    if (downPendiente) {
                        downTime = SystemClock.uptimeMillis();
                        enviarEvento(MotionEvent.ACTION_DOWN, curX, curY);
                        downPendiente = false;
                    } else {
                        enviarEvento(MotionEvent.ACTION_MOVE, curX, curY);
                    }
                }
            }
        } catch (IOException e) {
            Log.e(TAG, "error leyendo " + EVENT_DEVICE, e);
        } finally {
            if (proceso != null) proceso.destroy();
        }
    }

    private long parsearHex(String linea) {
        String[] partes = linea.trim().split("\\s+");
        if (partes.length == 0) return 0;
        try {
            return Long.parseLong(partes[partes.length - 1], 16);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private void enviarEvento(int accion, long rawX, long rawY) {
        DisplayMetrics dm = obtenerMetricasReales();
        float x = (rawX / RAW_X_MAX) * dm.widthPixels;
        float y = (rawY / RAW_Y_MAX) * dm.heightPixels;

        long eventTime = SystemClock.uptimeMillis();
        MotionEvent ev = MotionEvent.obtain(downTime, eventTime, accion, x, y, 0);

        mainHandler.post(() -> {
            try {
                webView.dispatchTouchEvent(ev);
            } finally {
                ev.recycle();
            }
        });
    }
}
