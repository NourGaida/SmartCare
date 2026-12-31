#!/usr/bin/env python3
"""Fail on HIGH or CRITICAL vulnerabilities with an available fix."""

import json
import sys
from pathlib import Path


def actionable_vulnerabilities(report):
    return [
        vulnerability
        for result in report.get("Results", [])
        for vulnerability in result.get("Vulnerabilities") or []
        if vulnerability.get("Severity") in {"HIGH", "CRITICAL"} and vulnerability.get("FixedVersion")
    ]


def main():
    report_path = Path(sys.argv[1])
    report = json.loads(report_path.read_text(encoding="utf-8"))
    vulnerabilities = actionable_vulnerabilities(report)
    if vulnerabilities:
        for vulnerability in vulnerabilities:
            print(
                f"{vulnerability['Severity']} {vulnerability['VulnerabilityID']} "
                f"{vulnerability['PkgName']} fixed in {vulnerability['FixedVersion']}",
                file=sys.stderr,
            )
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
