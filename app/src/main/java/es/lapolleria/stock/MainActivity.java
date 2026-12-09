package es.lapolleria.stock;

import android.Manifest;
import android.app.Activity;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.provider.Settings;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.net.HttpURLConnection;
import java.net.URL;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import android.util.Base64;

public class MainActivity extends Activity {
    private static final int FILE_CHOOSER_REQUEST = 1001;
    private static final int CREATE_BACKUP_REQUEST = 1002;
    private static final int OPEN_BACKUP_REQUEST = 1003;
    private static final int NOTIFICATION_REQUEST = 1004;
    private static final String CHANNEL_ID = "stock_bajo";

    private WebView webView;
    private ValueCallback<Uri[]> fileCallback;
    private String pendingBackup;
    private SpeechRecognizer speechRecognizer;
    private static final String KEY_ALIAS = "stock_gemini_key";
    private static final String PREFS = "stock_secure";

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        hideSystemUi();
        createNotificationChannel();

        webView = new WebView(this);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setSupportZoom(false);
        settings.setMediaPlaybackRequiresUserGesture(false);

        webView.addJavascriptInterface(new AndroidBridge(), "StockAndroid");
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                String scheme = uri.getScheme();
                if ("http".equals(scheme) || "https".equals(scheme)) {
                    startActivity(new Intent(Intent.ACTION_VIEW, uri));
                    return true;
                }
                return false;
            }
        });
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = callback;
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("image/*");
                startActivityForResult(intent, FILE_CHOOSER_REQUEST);
                return true;
            }
        });

        webView.loadUrl("file:///android_asset/index.html");
        setContentView(webView);
    }

    private void startVoiceInput() {
        runOnUiThread(() -> {
            if (!SpeechRecognizer.isRecognitionAvailable(this)) {
                webView.evaluateJavascript("window.nativeError && window.nativeError('El reconocimiento de voz no está disponible en esta tablet.')", null);
                return;
            }
            if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 1005);
                return;
            }
            if (speechRecognizer != null) speechRecognizer.destroy();
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this);
            speechRecognizer.setRecognitionListener(new RecognitionListener() {
                public void onReadyForSpeech(Bundle p) { webView.evaluateJavascript("window.voiceStatus && window.voiceStatus('Escuchando…')", null); }
                public void onBeginningOfSpeech() { }
                public void onRmsChanged(float rms) { }
                public void onBufferReceived(byte[] b) { }
                public void onEndOfSpeech() { webView.evaluateJavascript("window.voiceStatus && window.voiceStatus('Procesando…')", null); }
                public void onError(int e) { webView.evaluateJavascript("window.nativeError && window.nativeError('No he podido entenderlo. Inténtalo de nuevo.')", null); }
                public void onPartialResults(Bundle b) { }
                public void onEvent(int t, Bundle b) { }
                public void onResults(Bundle results) {
                    ArrayList<String> matches = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (matches != null && !matches.isEmpty()) webView.evaluateJavascript("window.voiceResult && window.voiceResult(" + org.json.JSONObject.quote(matches.get(0)) + ")", null);
                }
            });
            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-ES");
            intent.putExtra(RecognizerIntent.EXTRA_PROMPT, "Dime qué fecha quieres cambiar");
            speechRecognizer.startListening(intent);
        });
    }

    private SecretKey getGeminiKey() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore"); ks.load(null);
        if (!ks.containsAlias(KEY_ALIAS)) {
            KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
            generator.generateKey();
        }
        return ((KeyStore.SecretKeyEntry) ks.getEntry(KEY_ALIAS, null)).getSecretKey();
    }

    private void saveGeminiKeySecure(String value) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE, getGeminiKey());
        String iv = Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP);
        String data = Base64.encodeToString(cipher.doFinal(value.getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP);
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("iv", iv).putString("data", data).apply();
    }

    private String readGeminiKeySecure() throws Exception {
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE); String iv = p.getString("iv", null), data = p.getString("data", null);
        if (iv == null || data == null) return "";
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.DECRYPT_MODE, getGeminiKey(), new GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)));
        return new String(cipher.doFinal(Base64.decode(data, Base64.NO_WRAP)), StandardCharsets.UTF_8);
    }

    private void askGemini(String instruction, String context) {
        new Thread(() -> {
            try {
                String key = readGeminiKeySecure(); if (key.isEmpty()) throw new Exception("Primero guarda la clave de Gemini en Configuración.");
                URL url = new URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.0-flash:generateContent?key=" + Uri.encode(key));
                HttpURLConnection c = (HttpURLConnection) url.openConnection(); c.setRequestMethod("POST"); c.setDoOutput(true); c.setRequestProperty("Content-Type", "application/json");
                String prompt = "Eres el asistente de Stock de La Pollería. Interpreta la orden en español y devuelve SOLO JSON válido con este formato: {\\\"action\\\":\\\"set_expiry\\\",\\\"product\\\":\\\"nombre exacto o aproximado\\\",\\\"sealed\\\":\\\"YYYY-MM-DD o vacío\\\",\\\"opened\\\":\\\"YYYY-MM-DD o vacío\\\"}. Si no hay una orden clara, action debe ser \\\"none\\\". Fecha de hoy: " + new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date()) + ". Productos y fechas actuales: " + context + ". Orden hablada: " + instruction;
                String body = "{\"contents\":[{\"parts\":[{\"text\":" + org.json.JSONObject.quote(prompt) + "}]}]}";
                try (OutputStream out = c.getOutputStream()) { out.write(body.getBytes(StandardCharsets.UTF_8)); }
                BufferedReader reader = new BufferedReader(new InputStreamReader(c.getResponseCode() >= 400 ? c.getErrorStream() : c.getInputStream(), StandardCharsets.UTF_8)); StringBuilder response = new StringBuilder(); String line; while ((line = reader.readLine()) != null) response.append(line);
                String quoted = org.json.JSONObject.quote(response.toString()); new Handler(Looper.getMainLooper()).post(() -> webView.evaluateJavascript("window.geminiResult && window.geminiResult(" + quoted + ")", null));
            } catch (Exception e) { new Handler(Looper.getMainLooper()).post(() -> webView.evaluateJavascript("window.nativeError && window.nativeError(" + org.json.JSONObject.quote(e.getMessage()) + ")", null)); }
        }).start();
    }

    private void hideSystemUi() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY |
                View.SYSTEM_UI_FLAG_FULLSCREEN |
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION |
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN |
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION |
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID, "Avisos de stock bajo", NotificationManager.IMPORTANCE_HIGH);
            channel.setDescription("Avisa cuando un producto llega al mínimo configurado");
            getSystemService(NotificationManager.class).createNotificationChannel(channel);
        }
    }

    private void showNotification(String title, String text) {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATION_REQUEST);
            return;
        }
        Intent openApp = new Intent(this, MainActivity.class);
        PendingIntent pending = PendingIntent.getActivity(this, 0, openApp,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        android.app.Notification notification = new android.app.Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.app_icon)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(pending)
                .setAutoCancel(true)
                .build();
        getSystemService(NotificationManager.class).notify((int) System.currentTimeMillis(), notification);
    }

    public class AndroidBridge {
        @JavascriptInterface
        public void shareWhatsApp(String phone, String message) {
            runOnUiThread(() -> {
                String digits = phone == null ? "" : phone.replaceAll("[^0-9]", "");
                Uri uri = digits.isEmpty()
                        ? Uri.parse("https://wa.me/?text=" + Uri.encode(message))
                        : Uri.parse("https://wa.me/" + digits + "?text=" + Uri.encode(message));
                startActivity(new Intent(Intent.ACTION_VIEW, uri));
            });
        }

        @JavascriptInterface
        public void searchImage(String query) {
            runOnUiThread(() -> {
                Uri uri = Uri.parse("https://www.google.com/search?tbm=isch&q=" + Uri.encode(query));
                startActivity(new Intent(Intent.ACTION_VIEW, uri));
            });
        }

        @JavascriptInterface
        public void exportBackup(String json) {
            pendingBackup = json;
            runOnUiThread(() -> {
                String date = new SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(new Date());
                Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("application/json");
                intent.putExtra(Intent.EXTRA_TITLE, "copia-stock-polleria-" + date + ".json");
                startActivityForResult(intent, CREATE_BACKUP_REQUEST);
            });
        }

        @JavascriptInterface
        public void importBackup() {
            runOnUiThread(() -> {
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("application/json");
                startActivityForResult(intent, OPEN_BACKUP_REQUEST);
            });
        }

        @JavascriptInterface
        public void notifyLowStock(String title, String text) {
            runOnUiThread(() -> showNotification(title, text));
        }

        @JavascriptInterface public void startVoiceInput() { MainActivity.this.startVoiceInput(); }
        @JavascriptInterface public void saveGeminiKey(String key) { try { saveGeminiKeySecure(key); webView.evaluateJavascript("window.geminiKeySaved && window.geminiKeySaved()", null); } catch (Exception e) { webView.evaluateJavascript("window.nativeError && window.nativeError('No se pudo proteger la clave.')", null); } }
        @JavascriptInterface public boolean hasGeminiKey() { try { return !readGeminiKeySecure().isEmpty(); } catch (Exception e) { return false; } }
        @JavascriptInterface public void askGemini(String instruction, String context) { MainActivity.this.askGemini(instruction, context); }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        try {
            if (requestCode == FILE_CHOOSER_REQUEST) {
                if (fileCallback == null) return;
                Uri[] result = null;
                if (resultCode == RESULT_OK && data != null) {
                    if (data.getData() != null) result = new Uri[]{data.getData()};
                    else if (data.getClipData() != null) {
                        ClipData clip = data.getClipData();
                        result = new Uri[clip.getItemCount()];
                        for (int i = 0; i < clip.getItemCount(); i++) result[i] = clip.getItemAt(i).getUri();
                    }
                }
                fileCallback.onReceiveValue(result);
                fileCallback = null;
            } else if (requestCode == CREATE_BACKUP_REQUEST && resultCode == RESULT_OK && data != null && pendingBackup != null) {
                try (OutputStream output = getContentResolver().openOutputStream(data.getData())) {
                    if (output != null) output.write(pendingBackup.getBytes(StandardCharsets.UTF_8));
                }
                pendingBackup = null;
                webView.evaluateJavascript("window.backupSaved && window.backupSaved()", null);
            } else if (requestCode == OPEN_BACKUP_REQUEST && resultCode == RESULT_OK && data != null) {
                String json;
                try (InputStream input = getContentResolver().openInputStream(data.getData());
                     ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                    byte[] buffer = new byte[8192];
                    int read;
                    while (input != null && (read = input.read(buffer)) != -1) output.write(buffer, 0, read);
                    json = output.toString(StandardCharsets.UTF_8.name());
                }
                String quoted = org.json.JSONObject.quote(json);
                webView.evaluateJavascript("window.restoreStockBackup(" + quoted + ")", null);
            }
        } catch (Exception exception) {
            webView.evaluateJavascript("window.nativeError && window.nativeError(" +
                    org.json.JSONObject.quote(exception.getMessage()) + ")", null);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        hideSystemUi();
    }

    @Override
    public void onBackPressed() {
        if (webView.canGoBack()) webView.goBack();
        else super.onBackPressed();
    }
}
