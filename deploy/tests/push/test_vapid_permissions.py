"""Linux permission/refusal check using only the standard library and a temporary env file."""
import os
from pathlib import Path
import re
import subprocess
import tempfile
import unittest


@unittest.skipUnless(os.name == "posix", "0600 requires POSIX file-mode semantics")
class VapidPermissionsTest(unittest.TestCase):
    def test_owner_only_mode_and_partial_pair_refusal(self):
        script = Path(__file__).resolve().parents[3] / "deploy/scripts/vapid-keys.sh"
        with tempfile.TemporaryDirectory(prefix="smartcare-vapid-permissions-") as directory:
            env_file = Path(directory) / "smartcare.env"
            env_file.write_text("UNRELATED=preserved\nVAPID_PUBLIC_KEY=\nVAPID_PRIVATE_KEY=\n", encoding="utf-8")

            def run():
                return subprocess.run(["bash", str(script), str(env_file)], capture_output=True, check=False)

            result = run()
            self.assertEqual(result.returncode, 0, "generation must succeed")
            self.assertEqual(env_file.stat().st_mode & 0o777, 0o600)
            generated = env_file.read_bytes()
            public = re.findall(rb"^VAPID_PUBLIC_KEY=([A-Za-z0-9_-]+)$", generated, re.M)[-1]
            private = re.findall(rb"^VAPID_PRIVATE_KEY=([A-Za-z0-9_-]+)$", generated, re.M)[-1]
            self.assertEqual(len(public), 87)
            self.assertEqual(len(private), 43)
            for value in (public, private):
                self.assertTrue(value not in result.stdout + result.stderr, "key output is forbidden")
            self.assertNotEqual(run().returncode, 0)
            self.assertTrue(env_file.read_bytes() == generated, "existing pair must remain unchanged")
            for half in (b"VAPID_PUBLIC_KEY=" + public, b"VAPID_PRIVATE_KEY=" + private):
                env_file.write_bytes(half + b"\n")
                rejected = run()
                self.assertNotEqual(rejected.returncode, 0)
                self.assertTrue(env_file.read_bytes() == half + b"\n", "partial pair must remain unchanged")
                self.assertTrue(public not in rejected.stdout + rejected.stderr)
                self.assertTrue(private not in rejected.stdout + rejected.stderr)


if __name__ == "__main__":
    unittest.main(verbosity=2)
