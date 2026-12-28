package hu.vcb;

import android.app.*;
import android.content.Intent;
import android.os.IBinder;

/** Lejátszás közben életben tartja a folyamatot. */
public class Keep extends Service {
  @Override public int onStartCommand(Intent i, int flags, int id) {
    getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel("k", "Megnyitott kötet", NotificationManager.IMPORTANCE_LOW));
    startForeground(1, new Notification.Builder(this, "k").setSmallIcon(android.R.drawable.ic_lock_lock).setContentTitle("VeraCrypt kötet megnyitva").build());
    return START_NOT_STICKY;
  }
  @Override public IBinder onBind(Intent i) { return null; }
}
