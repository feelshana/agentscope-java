"""Run the Linux deployer and its real shell entry with private HTTP, local Git and a fake Docker CLI."""
import fcntl
import json
import os
from pathlib import Path
import shutil
import subprocess
import time
import unittest
import urllib.error
import urllib.request

import test_deploy_formal as fixture


@unittest.skipUnless(os.environ.get("TEST_DEPLOYER"), "needs TEST_DEPLOYER JAR on Linux")
class WorkerTest(unittest.TestCase):
    def setUp(self):
        f = self.f = fixture.DeploymentTest()
        f.setUp()
        self.addCleanup(f.tearDown)
        control = f.root / "control"
        shutil.copytree(f.module, control)
        f.publish()
        docker = fixture.DOCKER.replace("if a[0]=='inspect':", """
if a[0]=='logs':
 assert '--until' in a
 if '--since' not in a:
  start=202 if '--tail' in a else 1
  for n in range(start,1203): print(n)
  sys.exit(0)
 if a[a.index('--since')+1]=='2025-12-01T01:00:00Z':
  assert '--tail' not in a and a[a.index('--until')+1]=='2025-12-01T01:30:00.999999999Z'
  print('older range');sys.exit(0)
 print("ERROR test",flush=True)
 print("    at test.Stack",file=sys.stderr,flush=True)
 sys.exit(0)
if a[0]=='restart':
 event("restart");(r/'started').touch();sys.exit(0)
if a[0]=='inspect' and 'StartedAt' in a[2]:
 started='new' if (r/'started').exists() else 'old'
 if '.Image' not in a[2]: print(started)
 else: print(r/'formal',state['image'],state['health'],started,(r/('old' if state['image']==old else 'target')).read_text().strip())
 sys.exit(0)
if a[0]=='inspect':""").replace("assert a[indexes[0]+2]=='dataagent/app:fixture-release'", """
 (r/'formal/previous-image.txt').write_text(state['image'])
 if a[indexes[0]+2]==old:
  old,new=new,old
 else: assert a[indexes[0]+2]=='dataagent/app:fixture-release'""")
        fixture.executable(f.bin / "docker", docker)
        binary = ["java", "-jar", os.environ["TEST_DEPLOYER"]]
        self.secret = "d"*64
        (f.root / "secret").write_text(self.secret)
        build = f.root / "build"
        build.mkdir()
        cfg = dict(Listen="127.0.0.1:18090", SecretFile=str(f.root / "secret"),
                   State=str(f.root / "state"), Repo=str(f.repo), Origin=str(f.root / "origin.git"),
                   Control=str(control), Branches=["develop-2.0", "feature/*"],
                   Base=str(f.base), Build=str(build), DockerRoot=str(f.root), Write=True,
                   MinFreeMiB=1, Users=["developer"])
        (f.root / "config.json").write_text(json.dumps(cfg))
        proc = subprocess.Popen([*binary, "config.json"], cwd=f.root, env=f.env)
        self.addCleanup(proc.wait, 5)
        self.addCleanup(proc.terminate)
        for _ in range(140):
            try:
                self.post("status")
                break
            except urllib.error.URLError:
                time.sleep(.05)
        else:
            self.fail("worker unavailable")

    def post(self, path, code=200, secret=None, user="developer", **kw):
        request = urllib.request.Request("http://127.0.0.1:18090/" + path,
            data=json.dumps(kw).encode(), headers={"X-Operator":user, "X-Release-Secret":secret or self.secret})
        try:
            response = urllib.request.urlopen(request, timeout=10)
        except urllib.error.HTTPError as exc:
            response = exc
        with response:
            data = json.load(response)
            self.assertEqual(response.status, code, data)
            return data

    def preview(self):
        p = self.post("preview", 202, branch="develop-2.0")
        for _ in range(100):
            p = self.post("preview", preview=p["ID"])
            if p["Ready"]:
                self.assertTrue(p["Approved"], p)
                return p
            time.sleep(.05)
        self.fail("preview timed out")

    def finish(self, key, status="SUCCESS"):
        for _ in range(100):
            a = self.post("status")
            if not a["busy"]:
                self.assertEqual(a["latest"]["ID"], key)
                self.assertEqual(a["latest"]["Result"], status, a)
                return a["app"]
            time.sleep(.05)
        self.fail("task timed out")

    def test_pinned_release_restart_rollback_and_cli_lock(self):
        p = self.preview()
        params = dict(key="1"*32, image=fixture.OLD, confirm=True,
                      preview=p["ID"], action="DEPLOY")
        with (self.f.base / ".deploy.lock").open("w") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            self.post("tasks", 409, **params)
        self.post("tasks", 202, **params)
        self.post("tasks", 202, **params)
        self.assertEqual(self.finish(params["key"])["Previous"], fixture.OLD)
        batch = self.f.base / "logs/releases" / ("web-" + params["key"])
        stored = (batch / "deploy.log").read_bytes().decode()
        self.assertTrue(stored)
        self.assertEqual(self.post("logs", stream="deploy", id=params["key"])["text"], stored)
        self.assertEqual(self.f.root.joinpath("events").read_text().count("upgrade"), 1)
        params.update(key="2"*32, image=fixture.NEW, action="RESTART", preview="")
        self.post("tasks", 202, **params)
        self.assertEqual(self.finish(params["key"])["Image"], fixture.NEW)
        params.update(key="3"*32, action="ROLLBACK", previous=fixture.OLD)
        self.post("tasks", 202, **params)
        self.assertEqual(self.finish(params["key"])["Image"], fixture.OLD)
        self.assertEqual(len(self.post("history")["items"]), 3)
        self.assertNotIn(self.secret, (self.f.root / "state/history.json").read_text())

    def test_logs_are_verbatim(self):
        raw = "  报错 λ\r\n\tat test.Main\n\nCaused by: test\nselect {user} from example\n" + "x"*4096
        for stream, name in [('question', 'LLM'), ('modeling', 'LLM-modeling'),
                             ('timing', 'execution-timing'), ('sql', 'sql-window-gate')]:
            (self.f.base / "logs").mkdir(exist_ok=True)
            (self.f.base / "logs" / (name+".log")).write_bytes(raw.encode())
            self.assertEqual(self.post("logs", stream=stream)["text"], raw)
        self.assertEqual(self.post("logs", stream="app", minutes=5)["text"],
                         "ERROR test\n    at test.Stack\n")
        questions = self.f.base / "logs/LLM.log"
        questions.unlink()
        questions.symlink_to(self.f.root / "config.json")
        self.assertFalse(self.post("logs", stream="question")["available"])
        self.post("logs", 400, stream="../other")
        self.post("status", 403, secret="wrong")
        self.post("tasks", 403, user="other")

    def test_service_log_windows(self):
        first = self.post("logs", stream="app")
        self.assertEqual(first["lineCount"], 500)
        self.assertEqual(first["text"].splitlines()[0], "703")
        second = self.post("logs", stream="app", window=first["older"])
        third = self.post("logs", stream="app", window=second["older"])
        self.assertNotIn("older", third)
        self.assertEqual(third["text"] + second["text"] + first["text"],
                         "".join(f"{n}\n" for n in range(1, 1203)))
        again = self.post("logs", stream="app", window=first["window"])
        self.assertEqual(again["text"], first["text"])
        self.post("logs", 409, stream="app", window=dict(first["older"], container="changed"))
        dates = {"from": "2025-12-01T09:00:00+08:00", "to": "2025-12-01T09:30:00+08:00"}
        self.assertEqual(self.post("logs", stream="app", **dates)["text"], "older range\n")
        dates["to"] = "2025-12-01T08:59:59+08:00"
        self.post("logs", 422, stream="app", **dates)

    def test_moved_branch_builds_confirmed_commit(self):
        p = self.preview()
        writer = self.f.root / "writer"
        fixture.git(writer, "commit", "--allow-empty", "-m", "later")
        fixture.git(writer, "push", "origin", "develop-2.0")
        self.post("tasks", 202, key="4"*32, image=fixture.OLD,
                  confirm=True, preview=p["ID"], action="DEPLOY")
        self.assertEqual(self.finish("4"*32)["Revision"], p["Target"])

    def test_branch_policy_and_verbatim_preview(self):
        writer = self.f.root / "writer"
        sql = writer / "agentscope-dataagent-standalone/docs/migrations/example.sql"
        sql.parent.mkdir(parents=True)
        sql.write_text("INSERT INTO demo VALUES ('token');\n")
        fixture.git(writer, "add", ".")
        fixture.git(writer, "commit", "-m", "fix token validation")
        fixture.git(writer, "push", "origin", "HEAD:feature/example", "HEAD:other")
        self.assertEqual(self.post("branches")["branches"], ["develop-2.0","feature/example"])
        self.post("preview", 422, branch="other")
        p = self.post("preview", 202, branch="feature/example")
        for _ in range(100):
            p = self.post("preview", preview=p["ID"])
            if p["Ready"]:
                break
            time.sleep(.05)
        self.assertTrue(p["Approved"] and p["Risk"])
        self.assertIn("fix token validation", p["Added"][0])
        self.assertEqual(list(p["SQL"].values()), [sql.read_text()])
        self.post("tasks", 409, key="5"*32, image=fixture.OLD, action="DEPLOY",
                  confirm=True, preview=p["ID"])


if __name__ == "__main__":
    unittest.main(verbosity=2)
