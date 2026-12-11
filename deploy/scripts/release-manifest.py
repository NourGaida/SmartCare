"""Record the tested runtime and refuse to deploy WARs against a different runtime."""

import argparse
import hashlib
import json
import re
import subprocess
import sys
from pathlib import Path


ARCHITECTURE = "wildfly-two-jvm-two-war"
ARTIFACTS = ("api-1.0.war", "iam-1.0.war", "core-1.0.jar")
SERVICES = {
    "wildfly": "smartcare-wildfly",
    "wildfly-iam": "smartcare-wildfly-iam",
    "mongodb": "smartcare-mongodb",
    "mosquitto": "smartcare-mosquitto",
    "detector": "smartcare-detector",
}
OPTIONAL_SERVICES = {"ml-api": "smartcare-ml-api", "ml-consumer": "smartcare-ml-consumer"}
RUNTIME_FILES = (
    "deploy/docker-compose.yml",
    "deploy/compose.ml-release.yml",
    "deploy/versions.env",
    "deploy/wildfly/Dockerfile",
    "deploy/wildfly/entrypoint.sh",
    "deploy/wildfly/edge.cli",
    "deploy/wildfly/iam.cli",
    "deploy/detector/Dockerfile",
    "deploy/mongo/01-create-app-user.js",
    "deploy/mongo/02-smartcare-accounts.js",
    "deploy/mongo/audit-events.json",
    "deploy/mongo/smartcare-roles.json",
    "deploy/mongo/user-directory.json",
    "deploy/mosquitto/acl",
    "deploy/mosquitto/mosquitto.conf",
)


def sha256(path):
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()


def inspect(name, field):
    result = subprocess.run(
        ["docker", "container", "inspect", "--format", field, name],
        text=True,
        capture_output=True,
        check=True,
    )
    return result.stdout.strip()


def image_id(name):
    return inspect(name, "{{.Image}}")


def configuration(root):
    return {name: sha256(root / name) for name in RUNTIME_FILES}


def configuration_digest(files):
    return hashlib.sha256(json.dumps(files, sort_keys=True).encode()).hexdigest()


def read_bundle(bundle):
    release = json.loads((bundle / "release.json").read_text(encoding="utf-8"))
    if not re.fullmatch(r"[0-9a-f]{40}", release["commit"]):
        raise ValueError("invalid source SHA")
    return {
        "commit": release["commit"],
        "ciRunId": release["ciRunId"],
        "builtAt": release["builtAt"],
        "artifacts": {name: sha256(bundle / name) for name in ARTIFACTS},
    }


def capture(bundle, root, model):
    if model.get("mode") != "shadow" or model.get("clinicalValidation") is not False:
        raise ValueError("tested model must be in experimental shadow mode")
    if not re.fullmatch(r"[0-9a-f]{64}", model.get("modelChecksum", "")):
        raise ValueError("missing tested model checksum")
    if not re.fullmatch(r"[a-z0-9_-]{1,96}", model.get("modelVersion", "")):
        raise ValueError("missing tested model version")
    files = configuration(root)
    return {
        **read_bundle(bundle),
        "architecture": ARCHITECTURE,
        "validationStatus": "passed-native-release-smoke",
        "configuration": files,
        "configurationSha256": configuration_digest(files),
        "images": {key: image_id(name) for key, name in (SERVICES | OPTIONAL_SERVICES).items()},
        "model": {
            "activation": "disabled",
            "testedVersion": model["modelVersion"],
            "testedArtifactSha256": model["modelChecksum"],
        },
    }


def verify(bundle, root):
    locked = json.loads((bundle / "runtime.json").read_text(encoding="utf-8"))
    if locked.get("architecture") != ARCHITECTURE:
        raise ValueError("runtime architecture does not match this release procedure")
    if locked.get("validationStatus") != "passed-native-release-smoke":
        raise ValueError("validated runtime manifest is required")
    if any(locked.get(key) != value for key, value in read_bundle(bundle).items()):
        raise ValueError("runtime manifest describes a different CI artifact")
    files = configuration(root)
    digest = configuration_digest(files)
    if locked.get("configuration") != files or locked.get("configurationSha256") != digest:
        raise ValueError("local runtime configuration differs from the tested release")
    compose_path = (root / RUNTIME_FILES[0]).resolve()
    for key, name in SERVICES.items():
        if inspect(name, "{{.State.Running}}") != "true" or image_id(name) != locked["images"][key]:
            raise ValueError(f"{key} must run the image verified in CI")
        source = inspect(name, '{{index .Config.Labels "com.docker.compose.project.config_files"}}')
        if Path(source).resolve() != compose_path:
            raise ValueError(f"{key} is not running from the verified production Compose file")
        if inspect(name, '{{index .Config.Labels "org.smartcare.runtime-config"}}') != digest:
            raise ValueError(f"{key} was started without the verified configuration digest")
    running = subprocess.check_output(["docker", "ps", "--format", "{{.Names}}"], text=True).splitlines()
    if locked.get("model", {}).get("activation") != "disabled" or any(
        name in running for name in OPTIONAL_SERVICES.values()
    ):
        raise ValueError("stop the optional ML runtime before deploying this baseline")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("operation", choices=("capture", "verify", "config-digest"))
    parser.add_argument("bundle", type=Path)
    parser.add_argument("root", type=Path)
    parser.add_argument("--tested-model", type=Path)
    args = parser.parse_args()
    try:
        if args.operation == "config-digest":
            print(configuration_digest(configuration(args.root)))
        elif args.operation == "capture":
            if args.tested_model is None:
                parser.error("capture requires --tested-model")
            model = json.loads(args.tested_model.read_text(encoding="utf-8"))
            manifest = capture(args.bundle, args.root, model)
            (args.bundle / "runtime.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
        else:
            verify(args.bundle, args.root)
    except (OSError, ValueError, KeyError, subprocess.CalledProcessError) as error:
        label = str(error) if type(error) is ValueError else type(error).__name__
        sys.exit(f"release manifest: {label}")


if __name__ == "__main__":
    main()
