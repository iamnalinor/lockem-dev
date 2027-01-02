import unittest

import plan

PR = "pull_request"


def select(files, event=PR, labels=(), since_green=None, full_dispatch=False):
    return plan.select(event, files, list(labels), since_green, full_dispatch)


def apis(matrix):
    return [image["api"] for image in matrix["include"]]


class SelectTest(unittest.TestCase):
    def test_app_change_runs_the_oldest_and_newest_android(self):
        chosen = select(["app/src/main/AndroidManifest.xml"])
        self.assertTrue(chosen["app"])
        self.assertFalse(chosen["module"])
        self.assertFalse(chosen["module_android"])
        self.assertFalse(chosen["codeql"])
        self.assertEqual(apis(chosen["e2e_matrix"]), ["30", "37.0"])

    def test_context_only_change_runs_nothing_heavy(self):
        chosen = select(["context/plan.md", "context/design/motion/a.webp"])
        for name in ("app", "module", "module_android", "codeql"):
            self.assertFalse(chosen[name], name)

    def test_full_ci_label_runs_everything(self):
        chosen = select(["context/plan.md"], labels=["full-ci"])
        for name in ("app", "module", "module_android", "codeql"):
            self.assertTrue(chosen[name], name)
        self.assertEqual(
            [(i["api"], i["target"]) for i in chosen["e2e_matrix"]["include"]],
            [
                ("30", "default"),
                ("31", "default"),
                ("32", "default"),
                ("33", "default"),
                ("34", "default"),
                ("35", "default"),
                ("36", "default"),
                ("37.0", "default"),
                ("37.0", "google_apis_ps16k"),
            ],
        )

    def test_context_push_after_a_green_run_runs_nothing_heavy(self):
        chosen = select(["app/build.gradle.kts", "context/plan.md"], since_green=["context/plan.md"])
        self.assertFalse(chosen["app"])

    def test_code_push_after_a_green_run_still_runs(self):
        chosen = select(
            ["app/build.gradle.kts", "context/plan.md"],
            since_green=["context/plan.md", "app/build.gradle.kts"],
        )
        self.assertTrue(chosen["app"])

    def test_full_ci_label_ignores_the_last_green_run(self):
        chosen = select(["app/x"], labels=["full-ci"], since_green=["context/plan.md"])
        self.assertTrue(chosen["app"])

    def test_rerun_of_a_green_commit_runs_again(self):
        chosen = select(["app/x"], since_green=[])
        self.assertTrue(chosen["app"])

    def test_old_daemon_change_runs_the_module_jobs_only(self):
        chosen = select(["src/pattern.c"])
        self.assertTrue(chosen["module"])
        self.assertTrue(chosen["module_android"])
        self.assertFalse(chosen["app"])
        self.assertEqual(
            [(i["api"], i["target"]) for i in chosen["module_matrix"]["include"]],
            [(29, "default"), (35, "default")],
        )

    def test_old_module_unit_tests_do_not_boot_emulators(self):
        chosen = select(["tests/test_pattern.c"])
        self.assertTrue(chosen["module"])
        self.assertFalse(chosen["module_android"])

    def test_workflow_change_runs_both_parts_with_every_module_image(self):
        chosen = select([".github/workflows/ci.yml"])
        self.assertTrue(chosen["app"])
        self.assertTrue(chosen["module_android"])
        self.assertEqual(len(chosen["module_matrix"]["include"]), 4)

    def test_unknown_file_counts_for_the_app(self):
        self.assertTrue(select(["daemon/src/main.c"])["app"])

    def test_documents_alone_run_nothing_heavy(self):
        chosen = select(["README.md", "docs/RISKS.md", "LICENSE", "CHANGELOG.md"])
        self.assertFalse(chosen["app"])
        self.assertFalse(chosen["module_android"])

    def test_push_to_main_and_schedule_run_everything(self):
        for event in ("push", "schedule"):
            chosen = select([], event=event)
            for name in ("app", "module", "module_android", "codeql"):
                self.assertTrue(chosen[name], f"{event} {name}")
            self.assertEqual(len(chosen["module_matrix"]["include"]), 4)
            self.assertEqual(len(chosen["e2e_matrix"]["include"]), 9)

    def test_manual_run_without_the_full_matrix(self):
        chosen = select([], event="workflow_dispatch", full_dispatch=False)
        self.assertTrue(chosen["app"])
        self.assertEqual(apis(chosen["e2e_matrix"]), ["30", "37.0"])
        self.assertEqual(len(chosen["module_matrix"]["include"]), 2)


if __name__ == "__main__":
    unittest.main()
