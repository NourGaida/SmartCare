package com.smartcare.api.push;

/** The only push operation allowed on the MQTT callback thread. */
public interface AlertPushQueue {
    boolean offer(String alertId);
}
