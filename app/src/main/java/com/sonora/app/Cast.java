package com.sonora.app;
import android.app.*;
import android.net.Uri;
import android.webkit.JavascriptInterface;
import android.widget.Toast;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;

/** Envia la musica a reproductores DLNA/UPnP de la red local. */
public class Cast {
  final Map<String, Uri> archivos = new ConcurrentHashMap<>();
  private final Activity act;
  private final ExecutorService cola = Executors.newSingleThreadExecutor();
  private volatile String sonido, control, host, clave = "", titulo = "";
  private volatile Uri actual;
  private ServerSocket servidor;
  Cast(Activity a) { act = a; }

  void aviso(String t) { act.runOnUiThread(() -> Toast.makeText(act, t, Toast.LENGTH_LONG).show()); }

  @JavascriptInterface public boolean activo() { return control != null; }

  @JavascriptInterface public void pista(String c, String t) {
    clave = c; titulo = t;
    if (control != null) cola.execute(this::enviar);
  }
  @JavascriptInterface public void estado(boolean suena) {
    if (control != null) cola.execute(() -> orden(suena ? "Play" : "Pause", suena ? "<Speed>1</Speed>" : ""));
  }

  @JavascriptInterface public void elegir() {
    aviso("Buscando dispositivos…");
    cola.execute(() -> {
      Map<String, String[]> lista = buscar();
      act.runOnUiThread(() -> {
        if (act.isFinishing()) return;
        List<String> nombres = new ArrayList<>(lista.keySet());
        nombres.add("Este teléfono (dejar de transmitir)");
        new AlertDialog.Builder(act).setTitle("Transmitir a")
          .setItems(nombres.toArray(new String[0]), (d, i) -> cola.execute(() -> {
            if (control != null) orden("Stop", "");
            String[] r = lista.get(nombres.get(i));
            control = r == null ? null : r[0];
            host = r == null ? null : r[1];
            sonido = r == null ? null : r[2];
            if (control != null) enviar();
          })).show();
      });
    });
  }

  private Map<String, String[]> buscar() {
    Map<String, String[]> res = new LinkedHashMap<>();
    Set<String> vistos = new HashSet<>();
    try (DatagramSocket s = new DatagramSocket()) {
      for (String st : new String[]{"urn:schemas-upnp-org:service:AVTransport:1",
          "urn:schemas-upnp-org:device:ZonePlayer:1"}) {
        byte[] m = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: "
            + st + "\r\n\r\n").getBytes();
        s.send(new DatagramPacket(m, m.length, InetAddress.getByName("239.255.255.250"), 1900));
      }
      s.setSoTimeout(500);
      long fin = System.currentTimeMillis() + 3500;
      while (System.currentTimeMillis() < fin) {
        try {
          DatagramPacket p = new DatagramPacket(new byte[2048], 2048);
          s.receive(p);
          Matcher l = Pattern.compile("(?im)^location:\\s*(\\S+)").matcher(new String(p.getData(), 0, p.getLength()));
          if (!l.find() || !vistos.add(l.group(1))) continue;
          URL url = new URL(l.group(1));
          URLConnection c = url.openConnection();
          c.setConnectTimeout(2000); c.setReadTimeout(2000);
          String xml = new Scanner(c.getInputStream(), "UTF-8").useDelimiter("\\A").next();
          Matcher n = Pattern.compile("<friendlyName>(.*?)</friendlyName>").matcher(xml);
          Matcher u = Pattern.compile("service:AVTransport:1</serviceType>[\\s\\S]*?<controlURL>(.*?)</controlURL>").matcher(xml);
          Matcher sala = Pattern.compile("<roomName>(.*?)</roomName>").matcher(xml);
          Matcher v = Pattern.compile("service:RenderingControl:1</serviceType>[\\s\\S]*?<controlURL>(.*?)</controlURL>").matcher(xml);
          String vol = v.find() ? new URL(url, v.group(1)).toString() : null;
          if (n.find() && u.find()) res.put(sala.find() ? sala.group(1) + " (Sonos)" : n.group(1), new String[]{new URL(url, u.group(1)).toString(), url.getHost(), vol});
        } catch (IOException e) { /* sin respuesta todavia */ }
      }
    } catch (Exception e) { aviso("Error al buscar: " + e.getMessage()); }
    return res;
  }

  private void enviar() {
    try {
      actual = archivos.get(clave);
      if (actual == null) return;
      servir();
      String ip;
      try (DatagramSocket s = new DatagramSocket()) {
        s.connect(InetAddress.getByName(host), 1900);
        ip = s.getLocalAddress().getHostAddress();
      }
      String url = "http://" + ip + ":" + servidor.getLocalPort() + "/" + System.currentTimeMillis()
          + "/pista" + extension(clave);
      orden("Stop", "");
      orden("SetAVTransportURI", "<CurrentURI>" + url + "</CurrentURI><CurrentURIMetaData></CurrentURIMetaData>");
      orden("Play", "<Speed>1</Speed>");
      aviso("Transmitiendo: " + titulo);
    } catch (Exception e) { aviso("No se pudo transmitir: " + e.getMessage()); }
  }

  @JavascriptInterface public void volumen(int n) { cola.execute(() -> ponerVolumen(n)); }
  void subir(int paso) {
    cola.execute(() -> {
      Matcher m = Pattern.compile("<CurrentVolume>(\\d+)<").matcher(rc("GetVolume", ""));
      if (m.find()) ponerVolumen(Integer.parseInt(m.group(1)) + paso);
    });
  }
  private void ponerVolumen(int n) {
    int v = Math.max(0, Math.min(100, n));
    rc("SetVolume", "<DesiredVolume>" + v + "</DesiredVolume>");
    aviso("Volumen de la bocina: " + v);
  }
  private String rc(String accion, String extra) {
    String destino = sonido;
    if (destino == null) return "";
    try {
      HttpURLConnection c = (HttpURLConnection) new URL(destino).openConnection();
      c.setConnectTimeout(3000); c.setReadTimeout(3000); c.setDoOutput(true);
      c.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"");
      c.setRequestProperty("SOAPACTION", "\"urn:schemas-upnp-org:service:RenderingControl:1#" + accion + "\"");
      String x = "<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" "
          + "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:" + accion
          + " xmlns:u=\"urn:schemas-upnp-org:service:RenderingControl:1\"><InstanceID>0</InstanceID><Channel>Master</Channel>"
          + extra + "</u:" + accion + "></s:Body></s:Envelope>";
      try (OutputStream o = c.getOutputStream()) { o.write(x.getBytes("UTF-8")); }
      try (Scanner sc = new Scanner(c.getInputStream(), "UTF-8").useDelimiter("\\A")) { return sc.hasNext() ? sc.next() : ""; }
    } catch (Exception e) { aviso("No se pudo cambiar el volumen"); return ""; }
  }

  private static String extension(String nombre) {
    Matcher m = Pattern.compile("(?i)\\.(mp3|m4a|aac|flac|wav|ogg|oga|opus|webm)").matcher(nombre);
    String e = "";
    while (m.find()) e = m.group().toLowerCase();
    return e;
  }

  private void orden(String accion, String extra) {
    String destino = control;
    if (destino == null) return;
    try {
      HttpURLConnection c = (HttpURLConnection) new URL(destino).openConnection();
      c.setConnectTimeout(3000); c.setReadTimeout(5000); c.setDoOutput(true);
      c.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"");
      c.setRequestProperty("SOAPACTION", "\"urn:schemas-upnp-org:service:AVTransport:1#" + accion + "\"");
      String x = "<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" "
          + "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:" + accion
          + " xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\"><InstanceID>0</InstanceID>" + extra
          + "</u:" + accion + "></s:Body></s:Envelope>";
      try (OutputStream o = c.getOutputStream()) { o.write(x.getBytes("UTF-8")); }
      if (c.getResponseCode() >= 300 && !accion.equals("Stop")) aviso("El dispositivo rechazó: " + accion);
      c.disconnect();
    } catch (Exception e) { aviso("Sin conexión con el dispositivo"); }
  }

  private synchronized void servir() throws IOException {
    if (servidor != null) return;
    servidor = new ServerSocket(0);
    new Thread(() -> {
      while (!servidor.isClosed()) {
        try { Socket s = servidor.accept(); new Thread(() -> atender(s)).start(); }
        catch (IOException e) { return; }
      }
    }).start();
  }

  private void atender(Socket s) {
    Uri uri = actual;
    try (Socket sock = s) {
      BufferedReader r = new BufferedReader(new InputStreamReader(sock.getInputStream()));
      String primera = r.readLine(), linea, rango = null;
      while ((linea = r.readLine()) != null && !linea.isEmpty())
        if (linea.toLowerCase().startsWith("range:")) rango = linea;
      if (primera == null || uri == null) return;
      long total;
      try (android.os.ParcelFileDescriptor f = act.getContentResolver().openFileDescriptor(uri, "r")) { total = f.getStatSize(); }
      long ini = 0, fin = total - 1;
      if (rango != null) {
        Matcher m = Pattern.compile("bytes=(\\d+)-(\\d*)").matcher(rango);
        if (m.find()) { ini = Long.parseLong(m.group(1)); if (!m.group(2).isEmpty()) fin = Math.min(fin, Long.parseLong(m.group(2))); }
        else rango = null;
      }
      String tipo = act.getContentResolver().getType(uri);
      OutputStream o = sock.getOutputStream();
      o.write(("HTTP/1.1 " + (rango == null ? "200 OK" : "206 Partial Content") + "\r\nContent-Type: " + tipo
          + "\r\nAccept-Ranges: bytes\r\nContent-Length: " + (fin - ini + 1)
          + (rango == null ? "" : "\r\nContent-Range: bytes " + ini + "-" + fin + "/" + total)
          + "\r\ntransferMode.dlna.org: Streaming\r\nConnection: close\r\n\r\n").getBytes());
      if (primera.startsWith("HEAD")) return;
      try (InputStream in = act.getContentResolver().openInputStream(uri)) {
        for (long q = ini; q > 0; ) { long n = in.skip(q); if (n <= 0) return; q -= n; }
        byte[] b = new byte[65536];
        for (long q = fin - ini + 1; q > 0; ) {
          int n = in.read(b, 0, (int) Math.min(b.length, q));
          if (n < 0) break;
          o.write(b, 0, n); q -= n;
        }
      }
    } catch (Exception e) { /* el reproductor cerro la conexion */ }
  }
}
