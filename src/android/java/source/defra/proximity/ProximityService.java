// Copyright 2026 Democratized Data Foundation
//
// Use of this software is governed by the Business Source License
// included in the file licenses/BSL.txt.
//
// As of the Change Date specified in that file, in accordance with
// the Business Source License, use of this software will be governed
// by the Apache License, Version 2.0, included in the file
// licenses/APL.txt.

package source.defra.proximity;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/**
 * The foreground service that keeps proximity running while the app is in
 * the background ({@link DefraProximity.Background#FOREGROUND_SERVICE}). It
 * runs nothing itself: its notification keeps the process, and so the
 * node's radio threads, alive. Declared in the SDK's manifest with the
 * {@code connectedDevice} type Android 14 requires.
 */
public final class ProximityService extends Service {

    private static final String CHANNEL = "defradb-proximity";
    private static final int NOTIFICATION_ID = 0x0defb1e;
    private static final String TITLE = "title";
    private static final String TEXT = "text";
    private static final String ICON = "icon";

    static void start(Context context, DefraProximityOptions options) {
        Intent intent = new Intent(context, ProximityService.class)
                .putExtra(TITLE, options.notificationTitle)
                .putExtra(TEXT, options.notificationText)
                .putExtra(ICON, options.notificationIcon);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent);
        } else {
            context.startService(intent);
        }
    }

    static void stop(Context context) {
        context.stopService(new Intent(context, ProximityService.class));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        Notification notification = notification(intent);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
        // Restarted without its node after the process dies, it would keep a
        // notification for nothing.
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @SuppressWarnings("deprecation")
    private Notification notification(Intent intent) {
        String title = intent == null ? null : intent.getStringExtra(TITLE);
        String text = intent == null ? null : intent.getStringExtra(TEXT);
        int icon = intent == null ? 0 : intent.getIntExtra(ICON, 0);
        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager manager = getSystemService(NotificationManager.class);
            manager.createNotificationChannel(new NotificationChannel(CHANNEL, "Nearby sync",
                    NotificationManager.IMPORTANCE_LOW));
            builder = new Notification.Builder(this, CHANNEL);
        } else {
            builder = new Notification.Builder(this);
        }
        builder.setContentTitle(title == null ? "Syncing with nearby devices" : title)
                .setSmallIcon(icon == 0 ? android.R.drawable.stat_sys_data_bluetooth : icon)
                .setOngoing(true);
        if (text != null && !text.isEmpty()) {
            builder.setContentText(text);
        }
        return builder.build();
    }
}
