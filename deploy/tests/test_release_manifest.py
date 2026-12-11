import importlib.util
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch


script = Path(__file__).resolve().parents[1] / "scripts" / "release-manifest.py"
spec = importlib.util.spec_from_file_location("release_manifest", script)
release_manifest = importlib.util.module_from_spec(spec)
spec.loader.exec_module(release_manifest)


class ReleaseManifestTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.bundle = self.root / "release"
        self.bundle.mkdir()
        (self.bundle / "release.json").write_text(
            json.dumps({"commit": "a" * 40, "ciRunId": "123", "builtAt": "2026-12-11T12:00:00Z"}),
            encoding="utf-8",
        )
        for name in release_manifest.ARTIFACTS:
            (self.bundle / name).write_bytes(b"fixture")
        for name in release_manifest.RUNTIME_FILES:
            path = self.root / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(b"fixture")
        self.image = "sha256:" + "1" * 64
        model = {"mode": "shadow", "clinicalValidation": False, "modelVersion": "v1", "modelChecksum": "2" * 64}
        with patch.object(release_manifest, "image_id", return_value=self.image):
            locked = release_manifest.capture(self.bundle, self.root, model)
        (self.bundle / "runtime.json").write_text(json.dumps(locked), encoding="utf-8")
        self.digest = locked["configurationSha256"]

    def container(self, name, field):
        if field == "{{.Image}}":
            return self.image
        if field == "{{.State.Running}}":
            return "true"
        if "org.smartcare.runtime-config" in field:
            return self.digest
        return str(self.root / "deploy/docker-compose.yml")

    def verify(self, running=""):
        with patch.object(release_manifest, "inspect", side_effect=self.container), patch.object(
            release_manifest.subprocess, "check_output", return_value=running
        ):
            release_manifest.verify(self.bundle, self.root)

    def test_exact_runtime_passes(self):
        self.verify()

    def test_separate_iam_runtime_is_required(self):
        def iam_stopped(name, field):
            if name == "smartcare-wildfly-iam" and field == "{{.State.Running}}":
                return "false"
            return self.container(name, field)

        with patch.object(release_manifest, "inspect", side_effect=iam_stopped), patch.object(
            release_manifest.subprocess, "check_output", return_value=""
        ):
            with self.assertRaisesRegex(ValueError, "wildfly-iam must run"):
                release_manifest.verify(self.bundle, self.root)

    def test_mismatching_image_is_refused(self):
        self.image = "sha256:" + "3" * 64
        with self.assertRaisesRegex(ValueError, "must run the image"):
            self.verify()

    def test_mismatching_config_is_refused(self):
        (self.root / "deploy/docker-compose.yml").write_bytes(b"changed")
        with self.assertRaisesRegex(ValueError, "runtime configuration differs"):
            self.verify()

    def test_mismatching_war_is_refused(self):
        (self.bundle / "api-1.0.war").write_bytes(b"changed")
        with self.assertRaisesRegex(ValueError, "different CI artifact"):
            self.verify()

    def test_running_ml_image_without_approval_is_refused(self):
        with self.assertRaisesRegex(ValueError, "optional ML"):
            self.verify("smartcare-ml-api\n")
