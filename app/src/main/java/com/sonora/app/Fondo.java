package com.sonora.app;
import android.app.*;
import android.content.Intent;
import android.net.wifi.WifiManager;
import android.os.*;

/** Servicio en primer plano: la musica sigue al salir de la app. */
public class Fondo extends Service {
  private PowerManager.WakeLock cpu;
  private WifiManager.WifiLock wifi;
  @Override public IBinder onBind(Intent i) { return null; }
  @Override public void onCreate() {
    super.onCreate();
    getSystemService(NotificationManager.class).createNotificationChannel(
        new NotificationChannel("m", "Reproducción", NotificationManager.IMPORTANCE_LOW));
    PendingIntent abrir = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
    startForeground(1, new Notification.Builder(this, "m").setSmallIcon(android.R.drawable.ic_media_play)
        .setContentTitle("Sonora").setContentText("Reproduciendo música").setContentIntent(abrir).build());
    cpu = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sonora:cpu");
    cpu.acquire(6 * 60 * 60 * 1000L);
    wifi = ((WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE))
        .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "sonora:wifi");
    wifi.acquire();
  }
  @Override public void onTaskRemoved(Intent i) { stopSelf(); }
  @Override public void onDestroy() {
    if (cpu.isHeld()) cpu.release();
    if (wifi.isHeld()) wifi.release();
  }
}
