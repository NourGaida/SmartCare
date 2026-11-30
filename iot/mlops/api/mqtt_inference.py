"""Experimental shadow-mode consumer: scores measurement windows and only logs them.

It never publishes to the rule-event topic and has no path to clinical alerts.
By default it reads the API's post-persistence notifications
(smartcare/v1/persisted/<deviceId>, SmartCare message contract V1), so it only sees
measurements that passed Java validation and were stored. The legacy prototype schema
(deviceId/patientId/timestamp/valid/quality="GOOD") is still accepted for the tests and
the offline demo.
"""

import json
import os
from collections import defaultdict, deque
from datetime import datetime, timezone

import paho.mqtt.client as mqtt
import requests

BROKER = os.getenv("MQTT_HOST", "127.0.0.1")
PORT = int(os.getenv("MQTT_PORT", "1883"))
MQTT_USERNAME = os.getenv("MQTT_USERNAME") or None
MQTT_PASSWORD = os.getenv("MQTT_PASSWORD") or None
TOPIC = os.getenv("SMARTCARE_ML_INPUT_TOPIC", "smartcare/v1/persisted/+")
API_URL = os.getenv("SMARTCARE_ML_API_URL", "http://127.0.0.1:8001/predict")
REQUEST_TIMEOUT_SECONDS = 10

WINDOW_SIZE = 5

# One independent window per device and patient.
buffers = defaultdict(lambda: deque(maxlen=WINDOW_SIZE))


def parse_timestamp(value):
    dt = datetime.fromisoformat(value.replace("Z", "+00:00"))
    if dt.tzinfo is None:
        raise ValueError("Timestamp must include a timezone")
    return int(dt.astimezone(timezone.utc).timestamp())


def on_connect(client, userdata, flags, reason_code, properties):
    if reason_code == 0:
        print("Connected to MQTT")
        client.subscribe(TOPIC, qos=1)
        print("Subscribed to:", TOPIC)
    else:
        print("MQTT connection failed:", reason_code)


def normalise(data):
    """Map a V1 persisted measurement or a legacy reading to one internal shape.

    Windows are keyed by (deviceId, bootId) for V1 messages: the raw contract carries no
    patientId, and a reboot restarts the sequence, so samples must never be mixed across boots.
    """
    if not isinstance(data, dict):
        raise TypeError("Expected a JSON object")
    if data.get("schemaVersion") == 1 and "acquiredAtUtc" in data:
        # Window identity is device + boot + assignment (§14). The API adds a trusted opaque
        # assignmentId after resolving ownership from the database; a reassignment changes it
        # mid-boot, so samples from two patients can never land in the same window.
        owner = "boot:" + str(data["bootId"])
        assignment = data.get("assignmentId")
        if assignment:
            owner += "|asg:" + str(assignment)
        return {
            "deviceId": data["deviceId"],
            "windowOwner": owner,
            "timestamp": data["acquiredAtUtc"],
            "valid": data.get("quality") == "good",
            "heartRate": data.get("heartRate"),
            "spo2": data.get("spo2"),
        }
    return {
        "deviceId": data["deviceId"],
        "windowOwner": data["patientId"],
        "timestamp": data["timestamp"],
        "valid": data.get("valid") is True and data.get("quality") == "GOOD",
        "heartRate": data.get("heartRate"),
        "spo2": data.get("spo2"),
    }


def on_message(client, userdata, msg):
    try:
        data = normalise(json.loads(msg.payload.decode("utf-8")))

        device_id = data["deviceId"]
        patient_id = data["windowOwner"]
        timestamp = parse_timestamp(data["timestamp"])

        if not data["valid"]:
            buffers.pop((device_id, patient_id), None)
            print("Invalid measurement ignored")
            return

        hr = float(data["heartRate"])
        spo2 = float(data["spo2"])

        if not (30 <= hr <= 220 and 50 <= spo2 <= 100):
            buffers.pop((device_id, patient_id), None)
            print("Out-of-range measurement ignored")
            return

        key = (device_id, patient_id)
        buffer = buffers[key]

        # Require strictly consecutive 1-second samples.
        if buffer:
            last_timestamp = buffer[-1]["timestampSeconds"]

            if timestamp != last_timestamp + 1:
                buffer.clear()
                print("Timestamp gap or duplicate: window reset")

        buffer.append({
            "timestampSeconds": timestamp,
            "heartRate": hr,
            "spo2": spo2,
        })

        print(
            f"Device={device_id}, Patient={patient_id}, "
            f"Window={len(buffer)}/{WINDOW_SIZE}"
        )

        if len(buffer) < WINDOW_SIZE:
            return

        payload = {
            "deviceId": device_id,
            "measurements": list(buffer),
        }

        response = requests.post(
            API_URL,
            json=payload,
            timeout=REQUEST_TIMEOUT_SECONDS,
        )
        response.raise_for_status()

        result = response.json()

        print("\n--- ML PREDICTION ---")
        print("Device:", device_id)
        print("Patient:", patient_id)
        print("Score:", result["anomalyScore"])
        print("Flagged:", result["flagged"])
        print("Mode:", result["mode"])
        print("---------------------\n")

    except (ValueError, KeyError, TypeError) as exc:
        print("Invalid MQTT message:", exc)
    except requests.RequestException as exc:
        print("FastAPI request failed:", exc)


def main():
    # Entry point only: importing this module must never open a broker connection
    # or start the loop, so the handlers can be unit-tested in isolation.
    client = mqtt.Client(mqtt.CallbackAPIVersion.VERSION2)
    client.on_connect = on_connect
    client.on_message = on_message
    if MQTT_USERNAME:
        client.username_pw_set(MQTT_USERNAME, MQTT_PASSWORD)

    client.connect(BROKER, PORT, 60)
    print("SmartCare MQTT inference consumer started...")
    client.loop_forever()


if __name__ == "__main__":
    main()
