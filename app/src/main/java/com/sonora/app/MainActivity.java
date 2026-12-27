package com.sonora.app;
import android.app.Activity;
import android.content.*;
import android.net.Uri;
import android.os.Bundle;
import android.webkit.*;
import java.io.InputStream;
import java.util.Scanner;

public class MainActivity extends Activity {
  private ValueCallback<Uri[]> pendiente;
  private Cast cast;
  private WebView web;
  private static final android.net.Uri AUDIO = android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;

  private String permiso() {
    return android.os.Build.VERSION.SDK_INT >= 33 ? "android.permission.READ_MEDIA_AUDIO"
        : "android.permission.READ_EXTERNAL_STORAGE";
  }

  /** Devuelve a la pagina todas las canciones que Android tiene indexadas. */
  @JavascriptInterface public String escanear() {
    if (checkSelfPermission(permiso()) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
      runOnUiThread(() -> requestPermissions(new String[]{permiso()}, 2));
      return null;
    }
    org.json.JSONArray lista = new org.json.JSONArray();
    String[] col = {"_id", "title", "artist", "album", "album_id", "_display_name", "_size"};
    try (android.database.Cursor c = getContentResolver().query(AUDIO, col, "is_music != 0", null,
        "title COLLATE NOCASE")) {
      while (c != null && c.moveToNext()) {
        String clave = c.getString(5) + c.getLong(6);
        cast.archivos.put(clave, ContentUris.withAppendedId(AUDIO, c.getLong(0)));
        lista.put(new org.json.JSONObject().put("id", c.getLong(0)).put("titulo", c.getString(1))
            .put("artista", c.getString(2)).put("album", c.getString(3))
            .put("disco", c.getLong(4)).put("clave", clave));
      }
    } catch (Exception e) { cast.aviso("No se pudo escanear: " + e.getMessage()); }
    return lista.toString();
  }

  @Override public void onRequestPermissionsResult(int codigo, String[] p, int[] r) {
    if (codigo != 2) return;
    if (r.length > 0 && r[0] == android.content.pm.PackageManager.PERMISSION_GRANTED)
      web.evaluateJavascript("escanear()", null);
    else cast.aviso("Sin permiso de música. Actívalo en Ajustes > Apps > Sonora > Permisos.");
  }

  @JavascriptInterface public void sonando() {
    runOnUiThread(() -> {
      try { startForegroundService(new Intent(this, Fondo.class)); } catch (Exception e) { /* ya en segundo plano */ }
    });
  }
  @Override public void onBackPressed() { moveTaskToBack(true); }
  @Override protected void onDestroy() { stopService(new Intent(this, Fondo.class)); super.onDestroy(); }
  @Override public boolean dispatchKeyEvent(android.view.KeyEvent e) {
    int k = e.getKeyCode();
    if (cast.activo() && (k == android.view.KeyEvent.KEYCODE_VOLUME_UP || k == android.view.KeyEvent.KEYCODE_VOLUME_DOWN)) {
      if (e.getAction() == android.view.KeyEvent.ACTION_DOWN) cast.subir(k == android.view.KeyEvent.KEYCODE_VOLUME_UP ? 4 : -4);
      return true;
    }
    return super.dispatchKeyEvent(e);
  }

  private WebResourceResponse responder(Uri u) {
    java.util.List<String> p = u.getPathSegments();
    if (!"sonora.local".equals(u.getHost()) || p.size() != 2) return null;
    try {
      Uri item = ContentUris.withAppendedId(AUDIO, Long.parseLong(p.get(1)));
      if (p.get(0).equals("media"))  // WebView aplica por si mismo las peticiones Range
        return new WebResourceResponse(getContentResolver().getType(item), null,
            getContentResolver().openInputStream(item));
      byte[] img = null;
      if (android.os.Build.VERSION.SDK_INT >= 29) {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        getContentResolver().loadThumbnail(item, new android.util.Size(400, 400), null)
            .compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, o);
        img = o.toByteArray();
      } else {
        android.media.MediaMetadataRetriever m = new android.media.MediaMetadataRetriever();
        try { m.setDataSource(this, item); img = m.getEmbeddedPicture(); } finally { m.release(); }
      }
      if (img != null) return new WebResourceResponse("image/jpeg", null, new java.io.ByteArrayInputStream(img));
    } catch (Exception e) { /* sin portada o archivo borrado */ }
    return new WebResourceResponse("text/plain", "UTF-8", 404, "No encontrado", null,
        new java.io.ByteArrayInputStream(new byte[0]));
  }

  @Override protected void onCreate(Bundle estado) {
    super.onCreate(estado);
    web = new WebView(this) {
      @Override protected void onWindowVisibilityChanged(int v) { super.onWindowVisibilityChanged(android.view.View.VISIBLE); }
    };
    web.getSettings().setJavaScriptEnabled(true);
    web.getSettings().setDomStorageEnabled(true);
    web.getSettings().setMediaPlaybackRequiresUserGesture(false);
    cast = new Cast(this);
    web.addJavascriptInterface(cast, "Android");
    web.addJavascriptInterface(this, "Telefono");
    web.setWebViewClient(new WebViewClient() {
      @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
        return responder(r.getUrl());
      }
    });
    web.setWebChromeClient(new WebChromeClient() {
      @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
        if (pendiente != null) pendiente.onReceiveValue(null);
        pendiente = cb;
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"audio/*", "application/ogg", "image/*"});
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(i, 1);
        return true;
      }
    });
    setContentView(web);
    try (InputStream in = getAssets().open("Sonora.html"); Scanner s = new Scanner(in, "UTF-8")) {
      web.loadDataWithBaseURL("https://sonora.local/", s.useDelimiter("\\A").next(), "text/html", "UTF-8", null);
    } catch (Exception e) { throw new RuntimeException(e); }
  }

  @Override protected void onActivityResult(int codigo, int res, Intent datos) {
    if (codigo != 1 || pendiente == null) return;
    Uri[] uris = null;
    if (res == RESULT_OK && datos != null) {
      ClipData c = datos.getClipData();
      if (c != null) {
        uris = new Uri[c.getItemCount()];
        for (int i = 0; i < uris.length; i++) uris[i] = c.getItemAt(i).getUri();
      } else if (datos.getData() != null) uris = new Uri[]{datos.getData()};
    }
    if (uris != null) for (Uri u : uris) {
      try (android.database.Cursor c = getContentResolver().query(u, null, null, null, null)) {
        if (c != null && c.moveToFirst()) cast.archivos.put(
          c.getString(c.getColumnIndexOrThrow("_display_name")) + c.getLong(c.getColumnIndexOrThrow("_size")), u);
      }
    }
    pendiente.onReceiveValue(uris);
    pendiente = null;
  }
}
