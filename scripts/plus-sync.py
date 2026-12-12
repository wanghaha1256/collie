#!/usr/bin/env python3
"""Fast-forward only the reviewed Plus ref after a real two-parent trial merge."""
import argparse
import datetime
import fcntl
import json
import os
from pathlib import Path
import re
import subprocess as sub
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1]
BRANCH = "plus/maint"
OWNER = "wanghaha1256/collie"
UP = "https://github.com/TaoSama/duomu.git"
FORK = "https://github.com/" + OWNER + ".git"
REF = "refs/heads/" + BRANCH
DENY = re.compile(r"(^|/)(\.private|\.validation|\.env(\..*)?|local\.properties|\.gradle|\.kotlin|\.collie|id_rsa|credentials|\.ssh)(/|$)|\.(jks|p12|pfx|pem|keystore|apk|aab|key)$", re.I)
SECRET = re.compile(rb"-----BEGIN (?:[A-Z ]+ )?PRIVATE KEY|gh[pousr]_[A-Za-z0-9]{30}|github_pat_[\w]{30}|AKIA[A-Z0-9]{16}|(?:storePassword|keyPassword|api_key|access_token)\s*[:=]\s*[\"'][^\"']{6,}|/Users/[^/\s]+/\.(?:ssh|collie|config)/", re.I)


def require(ok, why):
    if not ok:
        raise RuntimeError(why)


def git(*args, cwd=ROOT, binary=False):
    b = sub.check_output(["git", *args], cwd=cwd, env={**os.environ, "GIT_TERMINAL_PROMPT":"0"})
    return b if binary else b.decode().strip()


def remote_tip(remote, ref):
    fields = git("ls-remote", "--exit-code", remote, ref).split()
    require(len(fields) == 2 and fields[1] == ref and re.fullmatch("[0-9a-f]{40}",fields[0]), "unexpected remote ref")
    return fields[0]


def inspect(base, head, cwd=ROOT):
    changed = git("diff","--name-only","-z",base,head,"--",cwd=cwd).strip("\0").split("\0")
    for path in filter(None,changed):
        require(not DENY.search(path), "excluded path: "+path)
        row = git("ls-tree",head,"--",path,cwd=cwd)
        if not row:
            continue
        mode,kind,oid = row.split()[:3]
        require(kind=="blob" and mode in ("100644","100755"), "review special file: "+path)
        data = git("cat-file","blob",oid,cwd=cwd,binary=True)
        require(not SECRET.search(data), "review suspected secret: "+path)
    return list(filter(None,changed))


def clean(base):
    require(git("symbolic-ref","HEAD")==REF and git("rev-parse","HEAD")==base, "maintenance ref moved")
    require(not git("status","--porcelain","--untracked-files=all"), "dirty checkout")
    require(not (Path(git("rev-parse","--absolute-git-dir"))/"MERGE_HEAD").exists(),"unfinished merge")


def gate(work, run):
    # Do not inherit any worker credentials, production endpoints or real sockets.
    home = run/"home"
    home.mkdir()
    env = {"HOME":str(home), "PATH":os.environ["PATH"], "LANG":"en_US.UTF-8",
           "TMPDIR":"/private/tmp" if sys.platform=="darwin" else "/tmp",
           "GIT_CONFIG_COUNT":"1", "GIT_CONFIG_KEY_0":"init.defaultBranch", "GIT_CONFIG_VALUE_0":"master",
           "GIT_TERMINAL_PROMPT":"0","COLLIE_HOME":str(home/"collie"),
           "HERDR_SOCKET_PATH":str(home/"absent.sock"),"GOMAXPROCS":"4",
           "GOWORK":"off", "GOFLAGS":"-mod=readonly"}
    for key in ("GOCACHE","GOPATH"):
        env[key] = sub.check_output(["go","env",key],text=True).strip()
    for key in ("JAVA_HOME","ANDROID_HOME"):
        env[key] = os.environ[key]
    env["GRADLE_USER_HOME"] = str(Path.home()/".gradle")
    commands = [["sh","scripts/check.sh","--component",c] for c in ("build","internal","other","frontend")]
    commands += [["go","test","-race","./internal/collie","-run","^(TestRouterFallback|TestMobile|TestMainChatRead|TestMainChatHistoryWindow|TestSuperSay)","-count=1"],
                 ["./gradlew","--offline","--no-daemon","--max-workers=2",":app:testReleaseUnitTest",":app:assembleRelease",":app:assembleReleaseAndroidTest"]]
    for i,cmd in enumerate(commands):
        log = run/("test-%02d.log"%i)
        with log.open("wb") as f:
            sub.run(cmd,cwd=work/"android-chat" if cmd[0]=="./gradlew" else work,
                    env=env,stdout=f,stderr=sub.STDOUT,check=True,timeout=2400)
        if i in (1,2):
            require(b"flaky Go tests passed on retry" not in log.read_bytes(),"transient test failure, review "+str(log))


def promote(plan, sha):
    base,up = plan["base"],plan["upstream"]
    clean(base)
    require(remote_tip("origin",REF)==sha, "fork moved")
    git("fetch","--no-tags","origin",REF)
    require(git("show","-s","--format=%T %P",sha)==" ".join([plan["tree"],base,up]),"unexpected tree or parents")
    git("merge","--ff-only",sha)
    git("update-ref","refs/plus/success/"+sha,sha)
    print("VERIFIED",sha)


def require_bootstrap(state, base):
    # Only an independent post-publication verifier writes this receipt.
    # Its SHA is an anchor, not the expected tip of a moving branch.
    receipt = state/"READY.json"
    require(receipt.is_file() and not receipt.is_symlink(), "NOT_READY: missing first-publish receipt")
    try:
        ready = json.loads(receipt.read_text())
    except (OSError,ValueError) as exc:
        raise RuntimeError("NOT_READY: invalid receipt") from exc
    require(isinstance(ready,dict) and ready.get("ready") is True and
            ready.get("fork")==OWNER and ready.get("branch")==BRANCH,
            "NOT_READY: wrong repository or branch")
    sha, tree = ready.get("sha"), ready.get("tree")
    require(all(isinstance(v,str) and re.fullmatch("[0-9a-f]{40}",v) for v in (sha,tree)),
            "NOT_READY: malformed initial commit or tree")
    require(git("show","-s","--format=%T",sha)==tree, "NOT_READY: wrong initial tree")
    try:
        git("merge-base","--is-ancestor",sha,base)
    except sub.CalledProcessError as exc:
        raise RuntimeError("NOT_READY: current tip is not descended from verified commit") from exc


def sync(args, state):
    require(git("remote","get-url","upstream")==UP, "wrong upstream")
    require(git("remote","get-url","origin")==FORK and git("remote","get-url","--push","--all","origin")==FORK,"wrong fork")
    base = git("rev-parse","HEAD")
    clean(base)
    try:
        require_bootstrap(state,base)
    except (RuntimeError,sub.CalledProcessError) as exc:
        if args.dry_run:
            print("NOT_READY",str(exc))
            return
        raise
    if args.accept:
        require(re.fullmatch("[0-9a-f]{40}",args.accept),"bad SHA")
        plan = json.loads((state/base/"approved.json").read_text())
        require(plan["base"]==base,"obsolete review")
        promote(plan,args.accept)
        return
    up = remote_tip("upstream","refs/heads/main")
    fork = remote_tip("origin",REF)
    require(fork==base,"fork/local divergence, review manually")
    parents = git("log","--first-parent","--merges","-1","--format=%P",base).split()
    old = parents[1] if len(parents)==2 else git("merge-base",base,"upstream/main")
    print(json.dumps(dict(base=base,upstream=up,previous=old,fork=fork)))
    if up==old:
        print("UNCHANGED")
        return
    if args.dry_run:
        print("UPDATE AVAILABLE (no ref or tree changes)")
        return
    # Keep the entire trial checkout, including conflict stages, on failure.
    folder = state/base
    folder.mkdir(exist_ok=True,parents=True)
    run = Path(tempfile.mkdtemp(dir=folder,prefix="run-"))
    print("EVIDENCE",run,flush=True)
    prior = folder/"approved.json"
    require(not prior.exists(),"pending tested candidate, review "+str(prior))
    git("fetch","--no-tags","upstream","refs/heads/main:refs/remotes/upstream/main")
    require(git("rev-parse","upstream/main")==up,"upstream moved during fetch")
    git("merge-base","--is-ancestor",old,up)
    paths = git("diff","--name-only",old,up).splitlines()
    (run/"upstream.txt").write_text(up+"\n"+"\n".join(paths)+"\n")
    # Unknown automation, build recipes and local-layer changes require review.
    for p in paths:
        require(not DENY.search(p) and not p.startswith((".github/workflows/","android-chat/","scripts/plus-","internal/collie/mobile_","internal/collie/router_fallback")),"manual review: "+p)
    work = run/"trial"
    git("worktree","add","--detach",str(work),base)
    try:
        git("merge","--no-ff","--no-commit",up,cwd=work)
    finally:
        (run/"status.txt").write_text(git("status","--porcelain",cwd=work)+"\n")
    tree = git("write-tree",cwd=work)
    patch = inspect(up,tree,work)
    (run/"plus.patch").write_bytes(git("diff","--binary",up,tree,cwd=work,binary=True))
    require("android-chat/app/src/main/java/com/collie/client/data/LocalCacheDb.kt" in patch,"chat layer missing")
    require(not re.search(rb"(?i)ORDER BY seq ASC LIMIT 600",git("show",tree+":android-chat/app/src/main/java/com/collie/client/data/LocalCacheDb.kt",cwd=work,binary=True)), "cache regression")
    gate(work,run)
    require(tree==git("write-tree",cwd=work) and not git("diff","--name-only",cwd=work),"test changed sources")
    git("commit","-m","Merge TaoSama/duomu "+up+" into "+BRANCH,cwd=work)
    sha = git("rev-parse","HEAD",cwd=work)
    require(git("show","-s","--format=%T %P",sha)==" ".join([tree,base,up]),"candidate changed")
    clean(base)
    require(remote_tip("origin",REF)==base and remote_tip("upstream","refs/heads/main")==up,"remote moved during validation")
    plan = dict(base=base,upstream=up,tree=tree,candidate=sha,files=patch,run=str(run),branch=BRANCH,repo=OWNER)
    git("update-ref","refs/plus/review/"+sha,sha)
    (run/"approved.json").write_text(json.dumps(plan,indent=2)+"\n")
    os.link(run/"approved.json",prior)
    print("TESTED",prior,flush=True)
    if args.push:
        git("push","--no-follow-tags","origin",sha+":"+REF)
        promote(plan,sha)


def main():
    parser=argparse.ArgumentParser()
    how=parser.add_mutually_exclusive_group(required=True)
    how.add_argument("--dry-run",action="store_true")
    how.add_argument("--prepare",action="store_true")
    how.add_argument("--push",action="store_true")
    how.add_argument("--accept",metavar="VERIFIED_REMOTE_SHA")
    args=parser.parse_args()
    os.umask(0o077)
    state=Path(git("rev-parse","--absolute-git-dir"))/"plus-sync"
    state.mkdir(exist_ok=True)
    with (state/"lock").open("a") as lock:
        fcntl.flock(lock,fcntl.LOCK_EX|fcntl.LOCK_NB)
        print(datetime.datetime.now().astimezone().isoformat())
        sync(args,state)


if __name__=="__main__":
    try:
        main()
    except (OSError,RuntimeError,sub.SubprocessError,KeyError) as exc:
        sys.exit("STOP: "+str(exc))
