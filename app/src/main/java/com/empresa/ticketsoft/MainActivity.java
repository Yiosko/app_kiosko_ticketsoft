package com.empresa.ticketsoft;

import android.nfc.NfcAdapter;
import android.os.Bundle;
import android.os.Handler;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.net.Uri;

import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.app.AppCompatDelegate;

public class MainActivity extends AppCompatActivity {

    // private static final String DOMINIO_PERMITIDO = "192.168.1.131:8000";

    private static final long INACTIVITY_TIME = 30 * 1000;
    private Handler handler = new Handler();
    private Runnable dimScreenRunnable;
    private WebView webView;
    private NfcAdapter nfcAdapter;
    private NfcTagBridge nfcTagBridge;
    private LedModuleBridge ledModuleBridge;
    private RawTouchBridge rawTouchBridge;
    private static final String PREFS = "TicketSoftPrefs";
    private static final String KEY_URL = "server_url";

    private String getServerUrl() {
        return getSharedPreferences(PREFS, MODE_PRIVATE)
                .getString(KEY_URL, "http://192.168.1.131:8000/");
    }

    private void saveServerUrl(String url) {
        getSharedPreferences(PREFS, MODE_PRIVATE)
                .edit()
                .putString(KEY_URL, url)
                .apply();
    }

    private class WebBridge {

        @android.webkit.JavascriptInterface
        public String getUrl() {
            return getServerUrl();
        }

        @android.webkit.JavascriptInterface
        public void saveUrl(String url) {
            saveServerUrl(url);
        }

        @android.webkit.JavascriptInterface
        public void reloadApp() {
            runOnUiThread(() -> webView.loadUrl(getServerUrl()));
        }

        // El equipo puede no tener hardware NFC, o tenerlo apagado en
        // Ajustes — el kiosko ni siquiera asume que todos los equipos en
        // campo lo tienen (ver el `required="false"` del manifest). El JS
        // usa esto para decidir si ofrece la pestaña "Tarjeta NFC" al
        // crear un vehículo, en vez de mostrar un aviso que nunca se
        // puede cumplir.
        @android.webkit.JavascriptInterface
        public boolean nfcDisponible() {
            return nfcAdapter != null && nfcAdapter.isEnabled();
        }

        @android.webkit.JavascriptInterface
        public String getVersionName() {
            try {
                return getPackageManager()
                        .getPackageInfo(getPackageName(), 0)
                        .versionName;
            } catch (android.content.pm.PackageManager.NameNotFoundException e) {
                return "";
            }
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            activarPantallaCompleta();
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {

        AppCompatDelegate.setDefaultNightMode(
                AppCompatDelegate.MODE_NIGHT_YES
        );

        super.onCreate(savedInstanceState);

        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        webView = new WebView(this);
        setContentView(webView);

        // Permite inspeccionar el WebView desde chrome://inspect para
        // validar los puentes JS (LedModule, etc.) contra hardware real.
        // Solo en builds debuggeables -- nunca en el APK de release.
        boolean esDebuggable = (getApplicationInfo().flags
                & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0;
        WebView.setWebContentsDebuggingEnabled(esDebuggable);


        WebSettings settings = webView.getSettings();

        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                if (url == null) return true;

                Uri uri = Uri.parse(url);
                Uri base = Uri.parse(getServerUrl());

                return !uri.getHost().equals(base.getHost());
            }

            @Override
            public void onReceivedError(
                    WebView view,
                    android.webkit.WebResourceRequest request,
                    android.webkit.WebResourceError error
            ) {
                if (request.isForMainFrame()) {
                    mostrarErrorPerzonalizado(view);
                }
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                // Si se recupera la conexion (el kiosko vuelve a cargar su
                // propio servidor, no la pagina de error local), el rojo de
                // "sin conexion" ya no aplica. El JS de la pantalla de
                // busqueda vuelve a poner azul/verde/rojo segun corresponda
                // en cuanto monta.
                if (ledModuleBridge != null && url != null
                        && url.startsWith(getServerUrl())) {
                    ledModuleBridge.azul();
                }
            }

            @Override
            public void onReceivedHttpError(
                    WebView view,
                    android.webkit.WebResourceRequest request,
                    android.webkit.WebResourceResponse errorResponse
            ) {
                if (request.isForMainFrame()) {
                    mostrarErrorPerzonalizado(view);
                }
            }
        });


        webView.addJavascriptInterface(new WebBridge(), "Android");

        ledModuleBridge = new LedModuleBridge(this);
        webView.addJavascriptInterface(ledModuleBridge, "LedModule");

        webView.loadUrl(getServerUrl());

        nfcAdapter = NfcAdapter.getDefaultAdapter(this);
        nfcTagBridge = new NfcTagBridge(webView);

        // Android calibra mal el digitalizador de este equipo (ver
        // RawTouchBridge) -- leemos el sensor crudo y corregimos nosotros
        // mismos; el toque que entrega Android por el camino normal se
        // descarta en dispatchTouchEvent.
        rawTouchBridge = new RawTouchBridge(webView, this);
        rawTouchBridge.start();

        // Runnable para bajar brillo Uuuuhh
        dimScreenRunnable = () -> setScreenBrightness(0.2f);

        resetInactivityTimer();
    }

    private void mostrarErrorPerzonalizado(WebView webView){
        webView.loadUrl("file:///android_asset/error.html");
        // Aviso visual de que el kiosko no puede hablarle al servidor --
        // la logica de "valido/invalido" vive en el JS (ver
        // decidirLedParaValidacionVehiculo), pero esto es un estado de la
        // app nativa misma, antes de que haya pagina cargada.
        if (ledModuleBridge != null) {
            ledModuleBridge.rojo();
        }
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        resetInactivityTimer();
        setScreenBrightness(1.0f); // brillo al 100%

        // El toque que llega por este camino viene con la calibracion de
        // Android ya aplicada (y mal calculada en este equipo -- ver
        // RawTouchBridge). Lo descartamos: el toque real, ya corregido,
        // se lo inyectamos nosotros mismos directo al WebView desde
        // RawTouchBridge, sin pasar por aqui.
        android.view.InputDevice dispositivo = ev.getDevice();
        boolean esPantallaTactil = dispositivo != null
                && dispositivo.getName() != null
                && dispositivo.getName().contains("wch.cn TouchScreen");
        if (esPantallaTactil) {
            return true;
        }

        return super.dispatchTouchEvent(ev);
    }

    private void resetInactivityTimer() {
        handler.removeCallbacks(dimScreenRunnable);
        handler.postDelayed(dimScreenRunnable, INACTIVITY_TIME);
    }

    private void setScreenBrightness(float brightness) {
        WindowManager.LayoutParams params = getWindow().getAttributes();
        params.screenBrightness = brightness;
        getWindow().setAttributes(params);
    }

    @Override
    protected void onResume() {
        super.onResume();
        activarPantallaCompleta();
        if (nfcAdapter != null) {
            nfcAdapter.enableReaderMode(
                    this,
                    nfcTagBridge::handleTagDiscovered,
                    NfcAdapter.FLAG_READER_NFC_A
                            | NfcAdapter.FLAG_READER_NFC_B
                            | NfcAdapter.FLAG_READER_NFC_F
                            | NfcAdapter.FLAG_READER_NFC_V
                            | NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK,
                    null
            );
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (nfcAdapter != null) {
            nfcAdapter.disableReaderMode(this);
        }
    }

    @Override
    public void onBackPressed() {
        // 🔒 Bloquea botón atrás (modo kiosko)
    }

    private void activarPantallaCompleta() {

        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {

            getWindow().setDecorFitsSystemWindows(false);

            getWindow().getInsetsController().hide(
                    android.view.WindowInsets.Type.statusBars()
                            | android.view.WindowInsets.Type.navigationBars()
            );

            getWindow().getInsetsController().setSystemBarsBehavior(
                    android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            );

        } else {

            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            );
        }
    }

}