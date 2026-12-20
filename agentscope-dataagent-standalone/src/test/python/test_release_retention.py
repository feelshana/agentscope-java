"""Retention checks use only new temporary directories and a simulated Docker function."""
import os
from pathlib import Path
import subprocess
import tempfile
import time
import unittest

SCRIPT = Path(__file__).resolve().parents[3] / "docker/release-retention.sh"


class RetentionTest(unittest.TestCase):
    def setUp(self):
        root = tempfile.TemporaryDirectory()
        self.addCleanup(root.cleanup)
        self.root = Path(root.name)
        self.jobs = self.root / "jobs"
        self.jobs.mkdir()
        self.outside = self.root / "unmanaged"
        self.outside.write_text("keep")

    def shell(self, code):
        subprocess.run(["bash", "-eu", "-c", 'source "$1"\n' + code, "test", str(SCRIPT)],
                       check=True, cwd=self.root, timeout=10)

    def batch(self, name, age, status="FAILED"):
        folder = self.jobs / ("123456789abc." + name)
        folder.mkdir()
        (folder / ".managed-v1").write_text(str(folder))
        (folder / "source.tar").touch()
        (folder / ".finished").write_text(status)
        when = time.time() - age * 86400
        os.utime(folder / ".finished", (when, when))
        return folder

    def test_grace_period_missing_markers_links_and_expiry(self):
        old = self.batch("abcdef", 31)
        recent = self.batch("abcdeg", .5)
        failed = self.batch("abcdeh", 2)
        unmanaged = self.batch("abcdei", 35)
        (unmanaged / ".managed-v1").unlink()
        active = self.batch("abcdej", 35)
        (active / ".finished").unlink()
        linked = self.batch("abcdek", 32)
        (linked / "source").symlink_to(self.outside)
        self.shell('trim_batches "$PWD/jobs" build')
        self.assertFalse(old.exists())
        self.assertTrue(failed.exists())
        self.assertFalse((failed / "source.tar").exists())
        for p in (recent, unmanaged, active, linked):
            self.assertTrue((p / "source.tar").is_file())
        self.assertEqual(self.outside.read_text(), "keep")

    def test_only_registered_unused_older_tag(self):
        self.shell(r"""
base="$PWD"
image_id=sha256:$(printf 'a%.0s' {1..64})
old_image=sha256:$(printf 'b%.0s' {1..64})
echo "$old_image" > previous-image.txt
mkdir managed-images
for letter in a b c d e; do
    rev=$(printf "$letter%.0s" {1..40})
    printf 'sha256:%s %s\n' "$(printf "$letter%.0s" {1..64})" "$rev" > "managed-images/${rev:0:12}-20261220120000-aaaaaa"
done
d(){
    if [[ "$1 $2" == "image inspect" ]]; then
        if [[ "$ref" == *eeeeeeeeeeee* ]]; then echo "wrong"; else echo "$id true $rev"; fi
    elif [[ "$1" == ps ]]; then
        if [[ "$id" == sha256:dddd* ]]; then echo running; fi
    elif [[ "$1 $2" == "image rm" ]]; then
        echo "$3" >> removed
    else exit 1; fi
}
record_release "$PWD"
""")
        self.assertEqual((self.root / "removed").read_text().strip(),
                         "dataagent/app:cccccccccccc-20261220120000-aaaaaa")
        self.assertEqual(len(list((self.root / "managed-images").iterdir())), 4)

    def test_release_log_cleanup_protects_incomplete_and_active(self):
        self.shell(r"""
mkdir releases
for letter in a b c; do
    dir="$PWD/releases/web-$(printf "$letter%.0s" {1..32})"
    mkdir "$dir"
    echo "$dir" > "$dir/.managed-v1"
    echo status=SUCCESS > "$dir/status.env"
    touch -d '35 days ago' "$dir/.finished"
    if [[ "$letter" == b ]]; then echo status=RUNNING > "$dir/status.env"; fi
done
run_dir="$dir"
trim_batches "$PWD/releases" release
""")
        self.assertEqual({p.name[-1] for p in (self.root / "releases").iterdir()}, {"b","c"})


if __name__ == "__main__":
    unittest.main(verbosity=2)
