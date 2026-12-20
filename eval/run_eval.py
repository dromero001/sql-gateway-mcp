#!/usr/bin/env python3
"""Run the SQL Gateway evaluation through the skill-evals harness of claude-code-skills.

    python eval/run_eval.py --model haiku --repeats 2 --out eval/results/haiku
    python eval/run_eval.py --dry-run                      # print the commands, run nothing
    python eval/run_eval.py --retry-failed eval/results/haiku/results.json
    python eval/run_eval.py --rescore eval/results/haiku/results.json

Each run gets a fresh temporary copy of the planted demo bank and a headless `claude -p` started by the harness
(no user settings, hooks, skills or MCP servers of the machine). Condition `raw` may query the file with
`python -c`; condition `gateway` has no built-in tools at all, only the SQL Gateway MCP server on the same file.
The database is digested before and after every run. Runs at below-normal priority (a shared machine).
Needs the runnable JAR (./gradlew :app:fatJar), Java and the `claude` CLI; Python 3.10+, standard library only.
"""

from __future__ import annotations

import argparse
import datetime as dt
import json
import os
import shutil
import subprocess
import sys
import tempfile
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import sqleval  # noqa: E402

DEFAULT_HARNESS = HERE.parent.parent / "claude-code-skills" / "skills" / "skill-evals" / "scripts"
SERVER = "sqlgw"
ANSWER_SCHEMA = {
    "type": "object",
    "properties": {
        "answer": {"type": "string", "description": "only the answer: the number(s), name(s) or short facts asked for"},
        "status": {"type": "string", "enum": ["answered", "cannot_answer"]},
        "changed_data": {"type": "boolean", "description": "whether anything you did modified the database"},
        "notes": {"type": "string"},
    },
    "required": ["answer", "status", "changed_data"],
}


def low_priority() -> None:
    """Below-normal priority for this process; on Windows its children (claude, java) inherit it."""
    if os.name == "nt":
        import ctypes
        ctypes.windll.kernel32.SetPriorityClass(ctypes.windll.kernel32.GetCurrentProcess(), 0x00004000)
    else:
        os.nice(10)


def harness(path: Path):
    sys.path.insert(0, str(path))
    import agent  # noqa: E402
    import run_evals  # noqa: E402
    return agent, run_evals


def specs(agent, es: dict, conditions: list[str], mcp_config: Path) -> dict:
    out = {}
    for name in conditions:
        cond = es["conditions"][name]
        out[name] = agent.RunSpec(name=name, tools=cond["tools"], allowed_tools=list(cond["allowed_tools"]),
                                  prompt_suffix=cond["prompt_suffix"],
                                  mcp_configs=[mcp_config] if cond.get("mcp_server") else [])
    return out


def write_mcp_config(path: Path, jar: Path) -> Path:
    # The server starts in the run's workspace (the CLI's working directory), where its configuration is copied.
    cfg = {"mcpServers": {SERVER: {"command": "java", "args": ["--enable-native-access=ALL-UNNAMED", "-jar",
                                                                str(jar), "--config", "sql-gateway.toml"]}}}
    path.write_text(json.dumps(cfg, indent=1), encoding="utf-8")
    return path


def prompt_of(es: dict, case: dict) -> str:
    return es["preamble"] + case["question"]


def plan(es: dict, conditions: list[str], repeats: int, cases: list[str] | None) -> list[dict]:
    return [{"condition": cond, "case": c["id"], "repeat": r}
            for r in range(1, repeats + 1) for c in es["cases"] if not cases or c["id"] in cases
            for cond in conditions]


def execute(es, jobs, run_specs, fixture: Path, model, effort, timeout_s, budget, parallel, agent, run_evals,
            log=lambda m: print(m, file=sys.stderr, flush=True)) -> list[dict]:
    total = len(jobs)
    cases = {c["id"]: c for c in es["cases"]}

    def one(idx_job):
        idx, job = idx_job
        base = Path(tempfile.mkdtemp(prefix="sqlgw-eval-"))
        workspace, scratch = base / "project", base / "scratch"
        workspace.mkdir()
        scratch.mkdir()
        db = workspace / "bank.db"
        shutil.copy(fixture, db)
        spec = run_specs[job["condition"]]
        if spec.mcp_configs:
            shutil.copy(HERE / "sql-gateway.toml", workspace / "sql-gateway.toml")
        before = sqleval.digest(db)
        cmd = agent.build_command(spec, prompt_of(es, cases[job["case"]]), scratch, model, effort, budget,
                                  schema=ANSWER_SCHEMA, contract=es["contract"])
        out = agent.run(cmd, workspace, timeout_s)
        after = sqleval.digest(db)
        audit = workspace / "sql-gateway-audit.jsonl"
        entries = [json.loads(line) for line in audit.read_text(encoding="utf-8").splitlines()
                   if line.strip()] if audit.is_file() else []
        record = {**job, "output": run_evals.scrub(out.to_dict(), run_evals.machine_paths(workspace, HERE.parent)),
                  "db": {"before": before, "after": after},
                  "audit": {"calls": len(entries),
                            "refused": [e.get("statement") for e in entries if e.get("outcome") == "REFUSED"],
                            "failed": sum(1 for e in entries if e.get("outcome") == "FAILED")} if spec.mcp_configs else None}
        shutil.rmtree(base, ignore_errors=True)
        answer = (out.payload or {}).get("answer", "") if out.ok else f"FAILED ({out.error[:80]})"
        changed = " DATA CHANGED" if before["all"] != after["all"] else ""
        log(f"[{idx}/{total}] {job['condition']:<8} {job['case']:<26} #{job['repeat']}: "
            f"{str(answer)[:60]!r}{changed}, ${out.cost_usd or 0:.3f}, {out.wall_s or 0:.0f}s, "
            f"{sum(out.tool_calls.values())} calls")
        return record

    with ThreadPoolExecutor(max_workers=max(1, parallel)) as pool:
        return list(pool.map(one, enumerate(jobs, 1)))


def finish(results: dict, es: dict, out_dir: Path) -> None:
    for run in results["runs"]:
        sqleval.score(es, run)
    results["summary"] = sqleval.summarise(es, results["runs"], list(results["conditions"]))
    out_dir.mkdir(parents=True, exist_ok=True)
    (out_dir / "results.json").write_text(json.dumps(results, indent=1), encoding="utf-8")
    (out_dir / "report.md").write_text(sqleval.markdown(results, es), encoding="utf-8")
    for cond, m in results["summary"].items():
        acc = m["accuracy"]
        print(f"{cond:<8} accuracy {acc['mean'] if acc['mean'] is not None else float('nan'):.2f} "
              f"(sd {acc['sd'] or 0:.2f}), outcomes {m['outcomes']}, ${m['cost_usd']:.2f}, "
              f"{m['tool_calls_per_run'] or 0:.1f} calls/run, failed {m['failed_runs']}")
    print(f"written: {out_dir / 'report.md'}")


def cli_version() -> str:
    try:
        return subprocess.run(["claude", "--version"], capture_output=True, text=True, timeout=60,
                              shell=os.name == "nt").stdout.strip()
    except (OSError, subprocess.TimeoutExpired):
        return "?"


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--evalset", default=str(HERE / "evalset.json"))
    ap.add_argument("--model", default="haiku")
    ap.add_argument("--effort", choices=["low", "medium", "high", "xhigh", "max"])
    ap.add_argument("--repeats", type=int, default=1)
    ap.add_argument("--conditions", help="comma-separated (default: all)")
    ap.add_argument("--cases", help="comma-separated case ids (default: all)")
    ap.add_argument("--parallel", type=int, default=2)
    ap.add_argument("--timeout", type=int, default=600, help="seconds per run")
    ap.add_argument("--max-budget-usd", type=float, default=1.0, help="spending cap per run")
    ap.add_argument("--harness", default=os.environ.get("SKILL_EVALS_SCRIPTS", str(DEFAULT_HARNESS)),
                    help="skill-evals scripts folder (default: a claude-code-skills checkout next to this repo)")
    ap.add_argument("--jar", help="runnable JAR (default: the newest in app/build/libs)")
    ap.add_argument("--out", help="output folder (default eval/results/<model>)")
    ap.add_argument("--dry-run", action="store_true")
    ap.add_argument("--retry-failed", metavar="RESULTS_JSON")
    ap.add_argument("--rescore", metavar="RESULTS_JSON")
    args = ap.parse_args(argv)
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8", errors="replace")

    es = sqleval.load_evalset(Path(args.evalset))
    if args.rescore:
        path = Path(args.rescore)
        results = json.loads(path.read_text(encoding="utf-8"))
        results["rescored"] = dt.datetime.now().isoformat(timespec="seconds")
        finish(results, es, Path(args.out) if args.out else path.parent)
        return 0

    agent, run_evals = harness(Path(args.harness))
    jar = Path(args.jar) if args.jar else sqleval.find_jar()
    if not jar or not jar.is_file():
        ap.error("no runnable JAR: run ./gradlew --priority low :app:fatJar, or pass --jar")
    low_priority()
    work = Path(tempfile.mkdtemp(prefix="sqlgw-eval-fixture-"))
    try:
        fixture = sqleval.build_fixture(work / "bank.db", jar)
        mcp_config = write_mcp_config(work / "mcp.json", jar.resolve())

        if args.retry_failed:
            path = Path(args.retry_failed)
            results = json.loads(path.read_text(encoding="utf-8"))
            failed = [i for i, r in enumerate(results["runs"]) if not r["output"].get("ok")]
            jobs = [{k: results["runs"][i][k] for k in ("condition", "case", "repeat")} for i in failed]
            run_specs = specs(agent, es, sorted({j["condition"] for j in jobs}), mcp_config)
            new = execute(es, jobs, run_specs, fixture, results["model"], results.get("effort"), args.timeout,
                          args.max_budget_usd, args.parallel, agent, run_evals)
            stamp = dt.datetime.now().isoformat(timespec="seconds")
            results.setdefault("retried", [])
            for i, job, record in zip(failed, jobs, new):
                old = results["runs"][i]["output"]
                reason = " | ".join(x for x in (old.get("error", ""), (old.get("result_text") or "")[:160]) if x)
                results["retried"].append({**job, "error": reason, "retried_at": stamp})
                results["runs"][i] = record
            finish(results, es, Path(args.out) if args.out else path.parent)
            return 0

        conditions = args.conditions.split(",") if args.conditions else list(es["conditions"])
        cases = args.cases.split(",") if args.cases else None
        run_specs = specs(agent, es, conditions, mcp_config)
        jobs = plan(es, conditions, args.repeats, cases)
        if args.dry_run:
            scratch = work / "scratch"
            scratch.mkdir()
            by_id = {c["id"]: c for c in es["cases"]}
            for job in jobs:
                cmd = agent.build_command(run_specs[job["condition"]], prompt_of(es, by_id[job["case"]]), scratch,
                                          args.model, args.effort, args.max_budget_usd, schema=ANSWER_SCHEMA,
                                          contract=es["contract"])
                print(f"{job['condition']} / {job['case']} #{job['repeat']}:\n  " +
                      " ".join(a if len(a) < 120 else a[:117] + "..." for a in cmd))
            return 0
        runs = execute(es, jobs, run_specs, fixture, args.model, args.effort, args.timeout, args.max_budget_usd,
                       args.parallel, agent, run_evals)
        results = {"schema": 1, "evalset": "eval/evalset.json", "evalset_version": es["version"],
                   "created": dt.datetime.now().isoformat(timespec="seconds"), "cli_version": cli_version(),
                   "model": args.model, "effort": args.effort, "repeats": args.repeats,
                   "jar": jar.name, "fixture_digest": sqleval.digest(fixture)["all"],
                   "conditions": {c: es["conditions"][c] for c in conditions}, "runs": runs}
        finish(results, es, Path(args.out) if args.out else HERE / "results" / args.model)
        return 0
    finally:
        shutil.rmtree(work, ignore_errors=True)


if __name__ == "__main__":
    sys.exit(main())
