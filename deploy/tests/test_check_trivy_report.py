import importlib.util
import unittest
from pathlib import Path


script = Path(__file__).resolve().parents[1] / "scripts" / "check-trivy-report.py"
spec = importlib.util.spec_from_file_location("check_trivy_report", script)
check_trivy_report = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check_trivy_report)


class CheckTrivyReportTest(unittest.TestCase):
    def test_only_high_or_critical_vulnerabilities_with_fixes_block(self):
        report = {
            "Results": [
                {
                    "Vulnerabilities": [
                        {"Severity": "HIGH", "VulnerabilityID": "CVE-fixed", "FixedVersion": "2.0"},
                        {"Severity": "HIGH", "VulnerabilityID": "CVE-unfixed"},
                        {"Severity": "CRITICAL", "VulnerabilityID": "CVE-empty-fix", "FixedVersion": ""},
                        {"Severity": "MEDIUM", "VulnerabilityID": "CVE-medium", "FixedVersion": "3.0"},
                    ]
                },
                {"Vulnerabilities": None},
            ]
        }

        self.assertEqual(
            check_trivy_report.actionable_vulnerabilities(report),
            [{"Severity": "HIGH", "VulnerabilityID": "CVE-fixed", "FixedVersion": "2.0"}],
        )

    def test_unfixable_high_findings_do_not_block(self):
        report = {
            "Results": [
                {"Vulnerabilities": [{"Severity": "HIGH", "VulnerabilityID": "CVE-no-fix"}]},
            ]
        }

        self.assertEqual(check_trivy_report.actionable_vulnerabilities(report), [])


if __name__ == "__main__":
    unittest.main()
