package com.empresa.ticketsoft;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.util.Log;
import android.webkit.JavascriptInterface;

/**
 * Puente hacia el LED del kiosko (feedback visual al validar un cliente o
 * un vehiculo: verde = valido, rojo = invalido). Igual que NfcTagBridge,
 * este puente SOLO ejecuta el comando que el JS le pide -- la decision de
 * "valido"/"invalido" la toma el JS (ver ts-dispenser-gui), nunca el
 * nativo.
 *
 * El kiosko NO habla directo con el SDK de KModule. Delega el comando a la
 * app independiente com.empresa.ledutil (ver app_led_util_ticketsoft) via
 * broadcast -- esa app es la unica duena del puerto serie, asi evitamos que
 * dos procesos distintos abran el mismo puerto al mismo tiempo, y queda
 * reutilizable/ajustable por fuera del kiosko en proximos desarrollos.
 *
 * El modulo no viene en todas las tablets de campo, y com.empresa.ledutil
 * puede no estar instalada -- un broadcast sin receptor no falla ni tumba
 * el kiosko, simplemente no hace nada.
 */
public class LedModuleBridge {
    private static final String TAG = "LedModuleBridge";

    private static final String ACTION_SET_COLOR = "com.empresa.ledutil.ACTION_SET_COLOR";
    private static final String PACKAGE_LEDUTIL = "com.empresa.ledutil";
    private static final String RECEIVER_LEDUTIL = "com.empresa.ledutil.LedCommandReceiver";
    private static final String EXTRA_COLOR = "color";

    private final Context context;

    public LedModuleBridge(Context context) {
        this.context = context;
    }

    // El JS lo usa para decidir si muestra el indicador de "luz" en el panel
    // de diagnostico del kiosko, igual que nfcDisponible() para la tab NFC.
    @JavascriptInterface
    public boolean disponible() {
        return context.getPackageManager().getLaunchIntentForPackage(PACKAGE_LEDUTIL) != null;
    }

    @JavascriptInterface
    public void azul() {
        enviarColor("azul");
    }

    @JavascriptInterface
    public void verde() {
        enviarColor("verde");
    }

    @JavascriptInterface
    public void verdeParpadeo() {
        enviarColor("verde_parpadeo");
    }

    @JavascriptInterface
    public void rojo() {
        enviarColor("rojo");
    }

    @JavascriptInterface
    public void rojoParpadeo() {
        enviarColor("rojo_parpadeo");
    }

    @JavascriptInterface
    public void apagar() {
        enviarColor("apagar");
    }

    private void enviarColor(String color) {
        try {
            // setComponent() (no solo setPackage()) hace el intent
            // totalmente explicito: el sistema no necesita *resolver* que
            // receptor coincide con la accion, asi que no pasa por el
            // filtro de visibilidad de paquetes aunque com.empresa.ledutil
            // no fuera declarada en <queries>.
            Intent intent = new Intent(ACTION_SET_COLOR);
            intent.setComponent(new ComponentName(PACKAGE_LEDUTIL, RECEIVER_LEDUTIL));
            intent.putExtra(EXTRA_COLOR, color);
            context.sendBroadcast(intent);
        } catch (Throwable e) {
            Log.e(TAG, "error enviando comando LED (" + color + "): " + e, e);
        }
    }
}
