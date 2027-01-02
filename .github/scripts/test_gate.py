import unittest

import gate

SELECTION = {"app": True, "module": False, "module_android": False, "codeql": False}


def needs(**results):
    jobs = {
        "plan": "success",
        "lint": "success",
        "kotlin": "success",
        "build": "success",
        "e2e": "success",
        "module-test": "skipped",
        "webui-browser": "skipped",
        "module-build": "skipped",
        "android-emulator": "skipped",
        "android-arm64": "skipped",
        "magisk-upgrade": "skipped",
        "codeql": "skipped",
    }
    jobs.update({name.replace("_", "-"): result for name, result in results.items()})
    return {name: {"result": result} for name, result in jobs.items()}


class FailuresTest(unittest.TestCase):
    def test_passes_when_every_selected_job_succeeded(self):
        self.assertEqual(gate.failures(needs(), SELECTION, checksums=True), [])

    def test_fails_on_a_failed_or_cancelled_job(self):
        self.assertEqual(len(gate.failures(needs(lint="failure"), SELECTION, checksums=True)), 1)
        self.assertEqual(len(gate.failures(needs(e2e="cancelled"), SELECTION, checksums=True)), 1)

    def test_fails_when_a_selected_job_was_skipped(self):
        self.assertEqual(len(gate.failures(needs(e2e="skipped"), SELECTION, checksums=True)), 1)

    def test_fails_when_a_job_has_no_rule(self):
        self.assertEqual(len(gate.failures(needs(new_job="success"), SELECTION, checksums=True)), 1)

    def test_fails_when_a_job_is_missing(self):
        results = needs()
        del results["e2e"]
        self.assertEqual(len(gate.failures(results, SELECTION, checksums=True)), 1)

    def test_fails_when_the_plan_produced_nothing(self):
        results = needs(plan="failure", kotlin="skipped", build="skipped", e2e="skipped")
        self.assertGreater(len(gate.failures(results, {}, checksums=True)), 1)

    def test_fails_without_dependency_checksums(self):
        self.assertEqual(len(gate.failures(needs(), SELECTION, checksums=False)), 1)


class TimingTest(unittest.TestCase):
    def test_lists_each_job_and_the_time_from_first_start_to_last_end(self):
        jobs = [
            {
                "name": "lint",
                "conclusion": "success",
                "started_at": "2027-01-02T10:00:00Z",
                "completed_at": "2027-01-02T10:01:05Z",
            },
            {
                "name": "build",
                "conclusion": "failure",
                "started_at": "2027-01-02T10:00:30Z",
                "completed_at": "2027-01-02T10:04:00Z",
            },
            {"name": "e2e", "conclusion": "skipped", "started_at": None, "completed_at": None},
            {"name": "ci-ok", "conclusion": None, "started_at": "2027-01-02T10:04:05Z", "completed_at": None},
        ]
        self.assertEqual(
            gate.timing(jobs),
            "| Job | Result | Time |\n"
            "| --- | --- | --- |\n"
            "| build | failure | 3m 30s |\n"
            "| lint | success | 1m 05s |\n"
            "\nFrom first start to last end: 4m 00s.\n",
        )


if __name__ == "__main__":
    unittest.main()
