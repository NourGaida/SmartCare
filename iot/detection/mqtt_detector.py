from pathlib import Path
import json
import logging
import os
from threading import Thread

import paho.mqtt.client as mqtt

from duration_detector import DurationDetector
from event_manager import EventManager
from event_serializer import serialize_event


logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s | %(levelname)s | %(message)s",
)

logger = logging.getLogger("smartcare.detector")

MQTT_HOST = os.getenv("MQTT_HOST", "127.0.0.1")
MQTT_PORT = int(os.getenv("MQTT_PORT", "1883"))
MQTT_USERNAME = os.getenv("MQTT_USERNAME") or None
MQTT_PASSWORD = os.getenv("MQTT_PASSWORD") or None
# The API WAR publishes smartcare/v1/persisted/<deviceId> after each successful MongoDB
# write; the Node-RED "validated" topic no longer exists.
MQTT_PREFIX = os.getenv("SMARTCARE_DETECTION_INPUT", "smartcare/v1/persisted").rstrip("/")
MQTT_TOPIC = f"{MQTT_PREFIX}/+"
MQTT_EVENTS_TOPIC = "smartcare/v1/detection/events"

detector = DurationDetector(
    required_consecutive=3,
    required_duration_seconds=10,
    max_gap_seconds=3,
)

event_manager = EventManager()


def on_connect(client, userdata, flags, reason_code, properties):
    if reason_code != 0:
        logger.error("MQTT connection failed: %s", reason_code)
        return

    logger.info("Connected to Mosquitto")
    if userdata is not None:
        userdata.set("rule_detector_mqtt_connected", 1)
    client.subscribe(MQTT_TOPIC, qos=1)
    logger.info("Subscribed to %s", MQTT_TOPIC)


def on_disconnect(client, userdata, flags, reason_code, properties):
    if userdata is not None:
        userdata.set("rule_detector_mqtt_connected", 0)


def on_message(client, userdata, msg):
    try:
        measurement = json.loads(msg.payload.decode("utf-8"))

        if not isinstance(measurement, dict):
            raise ValueError("Expected a JSON object")

        expected_topic = (
            f"{MQTT_PREFIX}/{measurement['deviceId']}"
        )

        if msg.topic != expected_topic:
            raise ValueError("MQTT topic/deviceId mismatch")

        result = detector.detect(measurement)

        if userdata is not None:
            userdata.increment("rule_detector_processed_total")

        event = event_manager.process(
            result,
            measurement["bootId"],
        )

        if event is not None:
            payload = serialize_event(
                event,
                measurement["bootId"],
            )

            message = json.dumps(payload)

            publish_info = client.publish(
                MQTT_EVENTS_TOPIC,
                payload=message,
                qos=1,
                retain=False,
            )

            if publish_info.rc != mqtt.MQTT_ERR_SUCCESS:
                logger.error(
                    "MQTT event publish failed: rc=%s",
                    publish_info.rc,
                )
            else:
                if userdata is not None:
                    userdata.increment("rule_detector_events_total")

    except (ValueError, KeyError, TypeError, UnicodeDecodeError) as exc:
        logger.warning("Rejected detector message: %s", type(exc).__name__)
    except Exception as exc:
        logger.error("Unexpected detection error: %s", type(exc).__name__)



def acquire_instance_lock(lock_path=None):
    """Prevent two detector instances on the same host (Windows and Linux/Ubuntu)."""
    import tempfile

    if lock_path is None:
        lock_path = Path(
            os.getenv("SMARTCARE_DETECTOR_LOCK")
            or Path(tempfile.gettempdir()) / "smartcare-duration-detector.lock"
        )
    lock_file = open(lock_path, "a+b")

    try:
        if os.name == "nt":
            import msvcrt

            lock_file.seek(0)
            lock_file.write(b"0")
            lock_file.flush()
            lock_file.seek(0)
            msvcrt.locking(lock_file.fileno(), msvcrt.LK_NBLCK, 1)
        else:
            import fcntl

            fcntl.flock(lock_file.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
    except OSError:
        lock_file.close()
        raise RuntimeError(
            "Another SmartCare detector instance is already running"
        )

    return lock_file


def main():
    lock_file = acquire_instance_lock()

    try:
        run_detector()
    finally:
        lock_file.close()


def run_detector():
    client = mqtt.Client(
        callback_api_version=mqtt.CallbackAPIVersion.VERSION2,
        client_id="smartcare-duration-detector",
    )

    client.on_connect = on_connect
    client.on_disconnect = on_disconnect
    client.on_message = on_message
    if MQTT_USERNAME:
        client.username_pw_set(MQTT_USERNAME, MQTT_PASSWORD)

    logger.info(
        "Connecting to MQTT broker %s:%s",
        MQTT_HOST,
        MQTT_PORT,
    )

    client.connect_async(MQTT_HOST, MQTT_PORT, keepalive=30)
    host = os.getenv("SMARTCARE_RULE_METRICS_HOST")
    if host:
        from iot.mlops.observability import Metrics, metrics_server

        metrics = Metrics()
        metrics.set("rule_detector_mqtt_connected", 0)
        client.user_data_set(metrics)
        with metrics_server(metrics, host, 9102, "rule_detector_rss_bytes") as server:
            exporter = Thread(target=server.serve_forever, daemon=True)
            exporter.start()
            try:
                run_loop(client)
            finally:
                server.shutdown()
                exporter.join()
        return
    run_loop(client)


def run_loop(client):

    try:
        client.loop_forever(retry_first_connection=True)
    except KeyboardInterrupt:
        logger.info("Stopping detector")
    finally:
        client.disconnect()


if __name__ == "__main__":
    try:
        main()
    except RuntimeError as exc:
        logger.error("%s", exc)
        raise SystemExit(1) from None
