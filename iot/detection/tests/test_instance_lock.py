import pytest

import mqtt_detector


def test_second_detector_instance_is_refused_on_this_platform(tmp_path):
    lock_path = tmp_path / "detector.lock"
    first = mqtt_detector.acquire_instance_lock(lock_path)
    try:
        with pytest.raises(RuntimeError, match="already running"):
            mqtt_detector.acquire_instance_lock(lock_path)
    finally:
        first.close()

    # Released locks can be taken again (e.g. after a container restart).
    again = mqtt_detector.acquire_instance_lock(lock_path)
    again.close()


def test_default_input_is_the_post_persistence_topic():
    assert mqtt_detector.MQTT_TOPIC == "smartcare/v1/persisted/+"
