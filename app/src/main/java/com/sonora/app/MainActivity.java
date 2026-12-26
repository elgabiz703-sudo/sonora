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

  @Override protected void onCreate(Bundle estado) {
    super.onCreate(estado);
    WebView web = new WebView(this);
    web.getSettings().setJavaScriptEnabled(true);
    web.getSettings().setDomStorageEnabled(true);
    web.getSettings().setMediaPlaybackRequiresUserGesture(false);
    cast = new Cast(this);
    web.addJavascriptInterface(cast, "Android");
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
