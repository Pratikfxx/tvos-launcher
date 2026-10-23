package com.gathin.tvhome;

import android.service.notification.NotificationListenerService;

/**
 * minimal_home's now-playing line reads the TV's media sessions, which Android shares only with an enabled
 * notification listener. This one does nothing else: it never reads or touches a notification. The owner turns it
 * on in Settings > Apps > Special app access > Notification access; until then the line stays hidden.
 */
public class NowPlayingListener extends NotificationListenerService {
}
