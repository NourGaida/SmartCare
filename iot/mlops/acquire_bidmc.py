"""Acquire the 53 official PhysioNet BIDMC 1.0.0 numeric CSV files."""

import argparse
import hashlib
from pathlib import Path
from urllib.request import urlopen

BIDMC_URL = "https://physionet.org/files/bidmc/1.0.0/bidmc_csv/"
CHECKSUMS = Path(__file__).with_name("config") / "bidmc-1.0.0-sha256.txt"


def bidmc_checksums():
    return {
        Path(path).name: checksum
        for checksum, path in (
            line.split() for line in CHECKSUMS.read_text(encoding="utf-8").splitlines()
        )
    }


def acquire(output):
    output.mkdir(parents=True, exist_ok=True)
    for name, expected in sorted(bidmc_checksums().items()):
        path = output / name
        if path.exists():
            if hashlib.sha256(path.read_bytes()).hexdigest() != expected:
                raise ValueError(
                    f"Existing input differs from official BIDMC bytes: {name}"
                )
            continue
        with urlopen(BIDMC_URL + name, timeout=15) as response:
            content = response.read(65537)
        if len(content) > 65536 or hashlib.sha256(content).hexdigest() != expected:
            raise ValueError(f"Downloaded BIDMC checksum mismatch: {name}")
        with path.open("xb") as target:
            target.write(content)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    acquire(args.output)
    print(f"Verified {len(bidmc_checksums())} numeric files")


if __name__ == "__main__":
    main()
