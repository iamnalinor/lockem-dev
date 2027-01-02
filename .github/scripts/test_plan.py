import os
import subprocess
import tempfile
import unittest
from pathlib import Path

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
        self.assertFalse(chosen["daemon"])
        self.assertTrue(chosen["combo"])
        self.assertFalse(chosen["codeql"])
        self.assertEqual(chosen["fuzz_seconds"], 10)
        self.assertEqual(apis(chosen["e2e_matrix"]), ["30", "37.0"])
        self.assertTrue(chosen["e2e_magisk"])

    def test_context_only_change_runs_nothing_heavy(self):
        chosen = select(["context/plan.md", "context/design/motion/a.webp"])
        for name in ("app", "daemon", "combo", "codeql", "e2e_magisk"):
            self.assertFalse(chosen[name], name)

    def test_full_ci_label_runs_everything(self):
        chosen = select(["context/plan.md"], labels=["full-ci"])
        for name in ("app", "daemon", "combo", "codeql"):
            self.assertTrue(chosen[name], name)
        self.assertEqual(chosen["fuzz_seconds"], 60)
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
        self.assertFalse(chosen["daemon"])

    def test_code_push_after_a_green_run_still_runs(self):
        chosen = select(
            ["app/build.gradle.kts", "context/plan.md"],
            since_green=["context/plan.md", "app/build.gradle.kts"],
        )
        self.assertTrue(chosen["app"])

    def test_full_ci_label_ignores_the_last_green_run(self):
        chosen = select(["app/x"], labels=["full-ci"], since_green=["context/plan.md"])
        self.assertTrue(chosen["app"])
        self.assertTrue(chosen["daemon"])

    def test_rerun_of_a_green_commit_runs_again(self):
        chosen = select(["app/x"], since_green=[])
        self.assertTrue(chosen["app"])

    def test_daemon_source_change_runs_daemon_and_app(self):
        chosen = select(["daemon/src/pattern.c"])
        self.assertTrue(chosen["daemon"])
        self.assertTrue(chosen["app"])
        self.assertFalse(chosen["codeql"])

    def test_daemon_test_change_runs_daemon_and_combo_only(self):
        chosen = select(["daemon/tests/test_pattern.c"])
        self.assertFalse(chosen["e2e_magisk"])
        self.assertTrue(chosen["daemon"])
        self.assertTrue(chosen["combo"])
        self.assertFalse(chosen["app"])

    def test_workflow_change_runs_app_and_daemon(self):
        chosen = select([".github/workflows/ci.yml"])
        self.assertTrue(chosen["app"])
        self.assertTrue(chosen["daemon"])

    def test_unknown_file_counts_for_the_app(self):
        self.assertTrue(select(["some/new/dir/file.txt"])["app"])

    def test_documents_alone_run_nothing_heavy(self):
        chosen = select(["README.md", "docs/RISKS.md", "LICENSE", "CHANGELOG.md"])
        self.assertFalse(chosen["app"])
        self.assertFalse(chosen["daemon"])

    def test_push_to_main_and_schedule_run_everything(self):
        for event in ("push", "schedule"):
            chosen = select([], event=event)
            for name in ("app", "daemon", "combo", "codeql"):
                self.assertTrue(chosen[name], f"{event} {name}")
            self.assertEqual(chosen["fuzz_seconds"], 60)
            self.assertEqual(len(chosen["e2e_matrix"]["include"]), 9)

    def test_manual_run_without_the_full_matrix(self):
        chosen = select([], event="workflow_dispatch", full_dispatch=False)
        self.assertTrue(chosen["app"])
        self.assertTrue(chosen["daemon"])
        self.assertTrue(chosen["combo"])
        self.assertEqual(chosen["fuzz_seconds"], 10)
        self.assertEqual(apis(chosen["e2e_matrix"]), ["30", "37.0"])


class SinceTest(unittest.TestCase):
    """The shortcut for notes is valid only if the green run tested the same base branch."""

    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.addCleanup(os.chdir, os.getcwd())
        os.chdir(directory.name)
        self.git("init", "-q", "-b", "main")
        self.base = self.commit("app.txt")
        self.git("switch", "-q", "-c", "feature")
        self.green = self.commit("feature.txt")
        self.head = self.commit("notes.txt")

    def git(self, *args):
        identity = ("-c", "user.name=t", "-c", "user.email=t@example.invalid", "-c", "commit.gpgsign=false")
        return subprocess.run(["git", *identity, *args], check=True, capture_output=True, text=True).stdout.strip()

    def commit(self, name):
        Path(name).write_text(name, encoding="utf-8")
        self.git("add", name)
        self.git("commit", "-q", "-m", name)
        return self.git("rev-parse", "HEAD")

    def test_lists_what_changed_since_the_green_run(self):
        self.assertEqual(plan._since(self.green, self.head, self.base), ["notes.txt"])

    def test_a_moved_base_cancels_the_shortcut(self):
        self.git("switch", "-q", "main")
        moved = self.commit("dependency.txt")
        self.assertIsNone(plan._since(self.green, self.head, moved))

    def test_a_green_run_outside_this_history_does_not_count(self):
        self.git("switch", "-q", "-c", "other", self.base)
        other = self.commit("other.txt")
        self.assertIsNone(plan._since(other, self.head, self.base))

    def test_no_green_run(self):
        self.assertIsNone(plan._since("", self.head, self.base))


class LastGreenRunTest(unittest.TestCase):
    """A green run counts only if it tested this PR, head repository, and exact base commit."""

    BASE = "ef49725adaea6ad07f03cda435287ca69073eb38"
    OTHER_BASE = "1111111111111111111111111111111111111111"
    REPO = "iamnalinor/lockem-dev"

    def _run(self, head_sha="aaaa", pr=10, base_ref="main", base_sha=BASE, head_repo=REPO, title=None):
        if title is None:
            title = f"ci pr {pr} base {base_sha}"
        return {
            "head_sha": head_sha,
            "display_title": title,
            "head_repository": {"full_name": head_repo},
            "pull_requests": [{"number": pr, "base": {"ref": base_ref}}],
        }

    def test_accepts_matching_pr_repo_and_base(self):
        payload = {"workflow_runs": [self._run(head_sha="good123")]}
        self.assertEqual(
            plan._last_green_sha(payload, 10, self.REPO, "main", self.BASE),
            "good123",
        )

    def test_rejects_green_run_from_another_pr_on_same_branch(self):
        payload = {"workflow_runs": [self._run(head_sha="other_pr", pr=11, base_ref="other", base_sha=self.OTHER_BASE)]}
        self.assertEqual(plan._last_green_sha(payload, 10, self.REPO, "main", self.BASE), "")

    def test_rejects_green_run_from_another_pr_even_with_same_base(self):
        payload = {"workflow_runs": [self._run(head_sha="other_pr", pr=11, base_ref="main", base_sha=self.BASE)]}
        self.assertEqual(plan._last_green_sha(payload, 10, self.REPO, "main", self.BASE), "")

    def test_rejects_same_pr_when_base_sha_changed(self):
        payload = {"workflow_runs": [self._run(head_sha="old_base", base_sha=self.OTHER_BASE)]}
        self.assertEqual(plan._last_green_sha(payload, 10, self.REPO, "main", self.BASE), "")

    def test_rejects_fork_with_same_branch_name(self):
        payload = {"workflow_runs": [self._run(head_sha="fork_sha", head_repo="someone/lockem-dev")]}
        self.assertEqual(plan._last_green_sha(payload, 10, self.REPO, "main", self.BASE), "")

    def test_rejects_run_without_verified_title_or_pr_link(self):
        no_title = {"workflow_runs": [self._run(title="plain commit message")]}
        self.assertEqual(plan._last_green_sha(no_title, 10, self.REPO, "main", self.BASE), "")
        no_pr = {"workflow_runs": [{**self._run(), "pull_requests": []}]}
        self.assertEqual(plan._last_green_sha(no_pr, 10, self.REPO, "main", self.BASE), "")

    def test_skips_unrelated_pr_run_and_finds_older_matching_run(self):
        payload = {
            "workflow_runs": [
                self._run(head_sha="other_pr", pr=11, base_ref="other", base_sha=self.OTHER_BASE),
                self._run(head_sha="mine_older", pr=10, base_ref="main", base_sha=self.BASE),
            ]
        }
        self.assertEqual(
            plan._last_green_sha(payload, 10, self.REPO, "main", self.BASE),
            "mine_older",
        )


if __name__ == "__main__":
    unittest.main()
