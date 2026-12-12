"""All Git operations here use fresh local test remotes. No GitHub access."""
import importlib.util
import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from types import SimpleNamespace

def call(cwd,*args):
    return subprocess.check_output(["git",*args],cwd=cwd,stderr=subprocess.STDOUT,text=True).strip()

class SyncTests(unittest.TestCase):
    def setUp(self):
        spec=importlib.util.spec_from_file_location("sync",Path(__file__).with_name("plus-sync.py"))
        self.s=importlib.util.module_from_spec(spec)
        self.d=tempfile.TemporaryDirectory()
        self.addCleanup(self.d.cleanup)
        self.root=Path(self.d.name)
        self.up=self.root/"source"
        self.local=self.root/"fork"
        self.remote=self.root/"fork.git"
        self.state=self.root/"state"
        self.s.ROOT=self.local
        # Bind the default cwd of the git helper at module load.
        spec.loader.exec_module(self.s)
        self.s.ROOT=self.local
        git=self.s.git
        self.s.git=lambda *a,**kw:git(*a,**{"cwd":self.local,**kw})
        self.s.UP=str(self.up)
        self.s.FORK=str(self.remote)
        self.s.gate=lambda *_:None
        call(self.root,"init","-b","main",str(self.up))
        self.identity(self.up)
        self.change(self.up,"readme","v1")
        call(self.root,"clone",str(self.up),str(self.local))
        self.identity(self.local)
        call(self.local,"remote","rename","origin","upstream")
        call(self.local,"switch","-c","plus/maint")
        self.change(self.local,"android-chat/app/src/main/java/com/collie/client/data/LocalCacheDb.kt","cache")
        call(self.root,"clone","--bare",str(self.local),str(self.remote))
        call(self.local,"remote","add","origin",str(self.remote))
        self.base=call(self.local,"rev-parse","HEAD")
        self.state.mkdir()
        self.receipt=self.state/"READY.json"
        self.ready={"ready":True,"sha":self.base,"tree":call(self.local,"rev-parse","HEAD^{tree}"),
                    "fork":self.s.OWNER,"branch":self.s.BRANCH}
        self.receipt.write_text(json.dumps(self.ready))

    def identity(self,d):
        call(d,"config","user.name","Fixture")
        call(d,"config","user.email","fixture@example.com")

    def change(self,d,path,value):
        (d/path).parent.mkdir(exist_ok=True,parents=True)
        (d/path).write_text(value)
        call(d,"add","--",path)
        call(d,"commit","-m","fixture")

    def run_sync(self,**kw):
        self.s.sync(SimpleNamespace(**{"accept":None,"push":False,"dry_run":False,**kw}),self.state)

    def test_missing_receipt_all_writes_stop(self):
        self.receipt.unlink()
        self.run_sync(dry_run=True)
        for how in ({},{"push":True},{"accept":self.base}):
            with self.assertRaisesRegex(RuntimeError,"NOT_READY"):
                self.run_sync(**how)
        self.assertFalse(self.receipt.exists())
        self.assertEqual(call(self.remote,"rev-parse","plus/maint"),self.base)

    def test_bad_receipt(self):
        for key,val in (("fork","other/fork"),("branch","main"),("tree","0"*40),("ready",False)):
            self.receipt.write_text(json.dumps({**self.ready,key:val}))
            with self.assertRaisesRegex(RuntimeError,"NOT_READY"):
                self.run_sync()
        self.change(self.up,"unrelated","future")
        call(self.local,"fetch","upstream")
        self.receipt.write_text(json.dumps({**self.ready,"sha":call(self.up,"rev-parse","HEAD"),
                                           "tree":call(self.up,"rev-parse","HEAD^{tree}")}))
        with self.assertRaisesRegex(RuntimeError,"not descended"):
            self.run_sync()

    def test_accepted_descendant_keeps_initial_anchor(self):
        self.change(self.up,"readme","v2")
        self.run_sync(push=True)
        self.change(self.up,"readme","v3")
        self.run_sync(push=True)
        self.assertEqual(json.loads(self.receipt.read_text()),self.ready)
        self.assertEqual(call(self.local,"rev-parse","HEAD~2"),self.base)

    def test_noop_dry_and_push(self):
        self.run_sync()
        self.change(self.up,"readme","v2")
        self.run_sync(dry_run=True)
        self.assertEqual(list(self.state.iterdir()),[self.receipt])
        self.run_sync(push=True)
        now=call(self.local,"rev-parse","HEAD")
        self.assertEqual(call(self.remote,"rev-parse","plus/maint"),now)
        self.assertEqual(call(self.local,"show","-s","--format=%P","HEAD"),self.base+" "+call(self.up,"rev-parse","HEAD"))
        self.run_sync(push=True)
        self.assertEqual(call(self.local,"rev-parse","HEAD"),now)

    def test_failed_gate(self):
        self.change(self.up,"readme","v2")
        def fail(*_):
            raise RuntimeError("fixture failure")
        self.s.gate=fail
        with self.assertRaisesRegex(RuntimeError,"fixture failure"):
            self.run_sync(push=True)
        self.assertEqual(call(self.local,"rev-parse","HEAD"),self.base)
        self.assertEqual(call(self.remote,"rev-parse","plus/maint"),self.base)
        self.assertFalse((self.state/self.base/"approved.json").exists())

    def test_conflict(self):
        self.change(self.local,"readme","local")
        call(self.local,"push","origin","plus/maint")
        base=call(self.local,"rev-parse","HEAD")
        self.change(self.up,"readme","v2")
        with self.assertRaises(subprocess.CalledProcessError):
            self.run_sync(push=True)
        self.assertIn("UU readme",next(self.state.rglob("status.txt")).read_text())
        self.assertEqual(call(self.remote,"rev-parse","plus/maint"),base)
        self.assertEqual(call(self.local,"rev-parse","HEAD"),base)

    def test_reject_keys(self):
        self.change(self.up,"key.jks","fake")
        with self.assertRaisesRegex(RuntimeError,"manual review"):
            self.run_sync(push=True)

    def test_connector_accept(self):
        self.change(self.up,"readme","v2")
        self.run_sync()
        plan=json.loads((self.state/self.base/"approved.json").read_text())
        sha=call(self.local,"commit-tree",plan["tree"],"-p",self.base,"-p",plan["upstream"],"-m","connector mirror")
        call(self.local,"push","origin",sha+":refs/heads/plus/maint")
        self.run_sync(accept=sha)
        self.assertEqual(call(self.local,"rev-parse","HEAD"),sha)

if __name__=="__main__":
    unittest.main()
