"""CLI and interactive terminal for OMG."""

from __future__ import annotations

import argparse
import sys
import time
from pathlib import Path

from omg import __version__
from omg.globalcfg import global_config_path, load_global_config, set_minecraft_dir
from omg.repo import Repository
from omg.store import RepoError


HELP_TEXT = """
Commands:
  status                 Show dirty blocks and recent warnings
  ingest                 Read new log lines now
  compact                Drop no-op working changes
  commit <message>       Save current changes as a commit
  branch [name]          List branches or create a branch from current HEAD
  log                    Show all commits; * marks the current HEAD chain
  load [commit]          Show schematic and restore function for a commit
  sync                   Rebuild schematics and restore functions
  watch [seconds]        Keep tailing logs until Ctrl+C
  config                 Show global OMG config
  help
  quit
""".strip()


def print_branches(rows: list[dict]) -> None:
    if not rows:
        print("No branches yet.")
        return
    for row in rows:
        mark = "*" if row.get("current") else " "
        tip = row.get("tip") or "(no commits)"
        print(f"{mark} {row['name']}  {tip}")
        print(f"    switch: /function {row['switch']}")
        if not row.get("current"):
            print(f"    merge:  /function {row['merge']}")
            print(f"    rebase: /function {row['rebase']}")


def print_created_branch(info: dict) -> None:
    print(f"Created branch {info['branch']} at {info['tip'] or '(no commits)'}")
    print("Stay on the current branch until you switch in game:")
    print(f"  /reload")
    print(f"  /function {info['switch']}")


def print_log(history: list[dict]) -> None:
    if not history:
        print("No commits yet.")
        return
    for commit in history:
        mark = "*" if commit.get("on_head") else " "
        branch = commit.get("branch") or "main"
        extra = " merge" if commit.get("parent2") else ""
        print(f"{mark} {commit['id']}  {commit['created_at']}  [{branch}{extra}]  {commit['message']}")


def print_status(data: dict) -> None:
    print(f"HEAD: {data['head']}")
    print(f"Branch: {data.get('branch') or '(detached)'}")
    print(f"Repo: {data['repo']}")
    if data.get("world_name"):
        print(f"World: {data['world_name']}")
    if data.get("world_path"):
        print(f"World path: {data['world_path']}")
    print(f"Logs: {data['logs_path']}")
    print(f"New events: {data['ingested_now']}")
    print(f"Dirty blocks: {data['dirty_blocks']}")
    print(f"Known touched blocks: {data['known_blocks']}")
    if data.get("unsupported"):
        print(f"Unsupported commands: {data['unsupported']}")
    if data.get("selection"):
        print(f"WorldEdit selection: {data['selection']}")
    if data.get("brush"):
        print(f"WorldEdit brush: {data['brush']}")
    if data["warnings"]:
        print("Recent warnings:")
        for warning in data["warnings"]:
            print(f"  - {warning}")
    if data["changes"]:
        print("Uncommitted changes:")
        for change in data["changes"][:30]:
            print(
                f"  {change['x']} {change['y']} {change['z']}: "
                f"{change['old']} -> {change['new']}"
            )
        extra = len(data["changes"]) - 30
        if extra > 0:
            print(f"  ... and {extra} more")


def print_commit_artifacts(info: dict) -> None:
    print(f"Commit: {info['id']}  {info['message']}")
    if info.get("branch"):
        print(f"Branch: {info['branch']}")
    print(f"Schematic blocks: {info['delta_blocks']}")
    print(f"Restore blocks: {info['restore_blocks']}")
    print(f"Origin: {info['origin']}")
    if info.get("schematic"):
        print(f"Schematic: {info['schematic']}")
        print(f"In game: //schem load {info['worldedit_folder']}/{info['schematic_name']}")
        print("Then stand at the origin and run //paste -a so empty gaps are not pasted.")
    print("In game: /reload")
    print("Then switch and merge like Git: /function omg:switch_<branch> and /function omg:merge_<branch>")
    print(f"Restore full state: /function {info['function']}")
    if info.get("origin"):
        x, y, z = info["origin"]
        print(f"Schematic paste origin: {x} {y} {z}")
        print("The function restores absolute coordinates and does not need /tp.")


def print_init(repo: Repository) -> None:
    config = repo.config()
    print(f"Initialized OMG in {repo.store.root}")
    print(f"Repo: {repo.store.repo}")
    print(f"Logs: {config.get('logs_path') or '(not found)'}")
    if config.get("world_name"):
        print(f"World: {config['world_name']}")
        print(f"World path: {config['world_path']}")
    if config.get("schematics_dir"):
        print(f"World schematics: {config['schematics_dir']}")
    if config.get("worldedit_schematics_dir"):
        print(f"WorldEdit schematics: {config['worldedit_schematics_dir']}")
    if config.get("datapack_dir"):
        print(f"Datapack: {config['datapack_dir']}")


def print_global_config() -> None:
    config = load_global_config()
    print(f"Global config: {global_config_path()}")
    print(f"minecraft_dir: {config.get('minecraft_dir')}")


def run_watch(repo: Repository, interval: float = 1.0) -> None:
    print(f"Watching {repo.logs_path()}  (Ctrl+C to stop)")
    try:
        while True:
            result = repo.ingest()
            if result["events"]:
                print(
                    f"+{result['events']} events, "
                    f"{result['writes']} writes, "
                    f"dirty={result['dirty']}"
                )
                for warning in result["warnings"]:
                    print(f"  warning: {warning}")
            time.sleep(interval)
    except KeyboardInterrupt:
        print("\nWatch stopped.")


def run_repl(repo: Repository) -> None:
    print("OMG REPL. Type help. Logs are ingested before every command.")
    print(f"Repo: {repo.store.repo}")
    while True:
        try:
            raw = input("omg> ").strip()
        except (EOFError, KeyboardInterrupt):
            print()
            return
        if not raw:
            continue
        parts = raw.split()
        cmd = parts[0].lower()
        try:
            if cmd in {"quit", "exit"}:
                return
            if cmd == "help":
                print(HELP_TEXT)
            elif cmd == "status":
                print_status(repo.status())
            elif cmd == "ingest":
                print(repo.ingest())
            elif cmd == "compact":
                print(repo.compact())
            elif cmd == "commit":
                message = raw[len("commit") :].strip()
                result = repo.commit(message)
                print_commit_artifacts(result["export"])
            elif cmd == "log":
                print_log(repo.log())
            elif cmd == "load":
                commit_id = parts[1] if len(parts) > 1 else None
                print_commit_artifacts(repo.load(commit_id))
            elif cmd == "branch":
                if len(parts) == 1:
                    print_branches(repo.list_branch_info())
                else:
                    print_created_branch(repo.create_branch(parts[1]))
            elif cmd == "sync":
                print(repo.sync())
            elif cmd == "watch":
                seconds = float(parts[1]) if len(parts) > 1 else 1.0
                run_watch(repo, seconds)
            else:
                print("Unknown command. Type help.")
        except RepoError as exc:
            print(f"error: {exc}")


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(prog="omg", description="Open Minecraft Git")
    parser.add_argument("--version", action="version", version=f"OMG {__version__} prototype")
    sub = parser.add_subparsers(dest="command")

    init = sub.add_parser("init", help="Create an OMG repository in the current world folder")
    init.add_argument("--samples", action="store_true", help="Use ./samples as the log source")
    init.add_argument("--force", action="store_true", help="Reinitialize an existing repository")

    sub.add_parser("status")
    sub.add_parser("ingest")
    sub.add_parser("compact")
    sub.add_parser("log")
    sub.add_parser("repl")
    sub.add_parser("sync")

    commit = sub.add_parser("commit")
    commit.add_argument("-m", "--message", required=True)

    load = sub.add_parser("load")
    load.add_argument("commit", nargs="?")

    branch = sub.add_parser("branch")
    branch.add_argument("name", nargs="?")

    watch = sub.add_parser("watch")
    watch.add_argument("--interval", type=float, default=1.0)

    config = sub.add_parser("config", help="Show or change global OMG settings")
    config.add_argument("key", nargs="?")
    config.add_argument("value", nargs="?")
    return parser


def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    if not args.command:
        parser.print_help()
        return 1

    try:
        if args.command == "config":
            if args.key is None:
                print_global_config()
                return 0
            if args.key != "minecraft_dir" or not args.value:
                raise RepoError("Usage: omg config minecraft_dir <path>")
            path = set_minecraft_dir(args.value)
            print(f"minecraft_dir = {path}")
            return 0

        if args.command == "init":
            repo = Repository.init(
                Path.cwd(),
                samples=args.samples,
                force=args.force,
            )
            print_init(repo)
            return 0

        repo = Repository.open(Path.cwd())
        if args.command == "status":
            print_status(repo.status())
        elif args.command == "ingest":
            print(repo.ingest())
        elif args.command == "compact":
            print(repo.compact())
        elif args.command == "commit":
            result = repo.commit(args.message)
            print_commit_artifacts(result["export"])
        elif args.command == "log":
            print_log(repo.log())
        elif args.command == "load":
            print_commit_artifacts(repo.load(args.commit))
        elif args.command == "branch":
            if args.name:
                print_created_branch(repo.create_branch(args.name))
            else:
                print_branches(repo.list_branch_info())
        elif args.command == "sync":
            print(repo.sync())
        elif args.command == "watch":
            run_watch(repo, args.interval)
        elif args.command == "repl":
            run_repl(repo)
        return 0
    except RepoError as exc:
        print(f"error: {exc}", file=sys.stderr)
        return 2
