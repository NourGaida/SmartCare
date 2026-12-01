"""§16 least-privilege contract for the production Mosquitto broker.

Parses deploy/mosquitto/{acl,mosquitto.conf} and pins the deny-by-default,
per-identity permissions so a regression that widens a credential's reach (and
could let an ML score become a clinical alert) fails the build. This checks the
static policy only; runtime enforcement must be exercised against a live broker.
"""
from pathlib import Path

DEPLOY = Path(__file__).resolve().parents[1]
ACL = (DEPLOY / "mosquitto" / "acl").read_text(encoding="utf-8")
CONF = (DEPLOY / "mosquitto" / "mosquitto.conf").read_text(encoding="utf-8")


def parse(text):
    users, patterns, globals_ = {}, [], []
    current = None
    for raw in text.splitlines():
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        parts = line.split()
        kind = parts[0]
        if kind == "user":
            current = parts[1]
            users.setdefault(current, [])
        elif kind in ("topic", "pattern"):
            if parts[1] in ("read", "write", "readwrite"):
                access, topic = parts[1], " ".join(parts[2:])
            else:
                access, topic = "readwrite", " ".join(parts[1:])
            if kind == "pattern":
                patterns.append((access, topic))
            elif current is None:
                globals_.append((access, topic))
            else:
                users[current].append((access, topic))
    return users, patterns, globals_


USERS, PATTERNS, GLOBALS = parse(ACL)


def writes(user):
    return {t for a, t in USERS.get(user, []) if a in ("write", "readwrite")}


def reads(user):
    return {t for a, t in USERS.get(user, []) if a in ("read", "readwrite")}


def test_anonymous_access_is_disabled_and_auth_files_are_configured():
    assert "allow_anonymous false" in CONF
    assert "password_file" in CONF
    assert "acl_file" in CONF


def test_no_global_grant_bypasses_per_identity_rules():
    assert GLOBALS == []


def test_ml_worker_can_only_publish_experimental_predictions():
    # The safety invariant: ML may read persisted measurements and publish ONLY predictions.
    assert writes("smartcare-ml") == {"smartcare/v1/ml/predictions"}
    assert "smartcare/v1/persisted/#" in reads("smartcare-ml")
    for forbidden in ("smartcare/v1/raw/#", "smartcare/v1/persisted/#", "smartcare/v1/detection/events"):
        assert forbidden not in writes("smartcare-ml")


def test_only_the_detector_publishes_rule_events():
    assert writes("smartcare-detector") == {"smartcare/v1/detection/events"}
    assert "smartcare/v1/detection/events" not in writes("smartcare-api")
    assert "smartcare/v1/detection/events" not in writes("smartcare-ml")


def test_api_ingestion_does_not_publish_raw_or_rule_events():
    assert writes("smartcare-api") == {"smartcare/v1/persisted/#", "smartcare/v1/rejected/#"}
    assert "smartcare/v1/raw/#" in reads("smartcare-api")


def test_devices_may_only_publish_their_own_raw_topic():
    assert ("write", "smartcare/v1/raw/%u") in PATTERNS
    # No pattern may let a device write persisted, rule-event or prediction topics.
    for access, topic in PATTERNS:
        if access in ("write", "readwrite"):
            assert topic == "smartcare/v1/raw/%u"
