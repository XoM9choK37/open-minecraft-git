"""On-disk OMG repository: config, cursors, working state, commits."""

from __future__ import annotations

import json
import os
from datetime import datetime, timezone
from hashlib import sha1
from pathlib import Path

from omg.world import WorldState


REPO_DIRNAME = ".omg"


class RepoError(RuntimeError):
    pass


def utc_now() -> str:
    return datetime.now(timezone.utc).replace(microsecond=0).isoformat()


def find_repo(start: Path | None = None, world: str | None = None) -> Path:
    from omg.paths import find_world_root

    current = (start or Path.cwd()).resolve()
    for candidate in [current, *current.parents]:
        if (candidate / REPO_DIRNAME / "config.json").exists():
            return candidate
        if candidate.name == "saves":
            break

    world_dir = find_world_root(current)
    if world_dir and (world_dir / REPO_DIRNAME / "config.json").exists():
        return world_dir

    raise RepoError(
        "OMG repository not found. Open the Minecraft world folder and run `omg init`."
    )


class Store:
    def __init__(self, root: Path) -> None:
        self.root = root.resolve()
        self.repo = self.root / REPO_DIRNAME
        self.config_path = self.repo / "config.json"
        self.state_path = self.repo / "state.json"
        self.cursors_path = self.repo / "cursors.json"
        self.alf_path = self.repo / "alf.jsonl"
        self.head_path = self.repo / "HEAD"
        self.commits_dir = self.repo / "commits"
        self.refs_dir = self.repo / "refs" / "heads"

    @classmethod
    def create(cls, root: Path, config: dict) -> "Store":
        store = cls(root)
        store.repo.mkdir(parents=True, exist_ok=True)
        store.commits_dir.mkdir(parents=True, exist_ok=True)
        (store.repo / "schematics").mkdir(parents=True, exist_ok=True)
        store.write_json(store.config_path, config)
        store.write_json(store.state_path, WorldState().to_dict())
        store.write_json(store.cursors_path, {})
        store.refs_dir.mkdir(parents=True, exist_ok=True)
        store.write_branch("main", "")
        store.head_path.write_text("ref: refs/heads/main", encoding="utf-8")
        store.alf_path.write_text("", encoding="utf-8")
        return store

    @classmethod
    def open(cls, root: Path | None = None, world: str | None = None) -> "Store":
        repo_root = find_repo(root)
        store = cls(repo_root)
        if not store.config_path.exists():
            raise RepoError("OMG repository is incomplete.")
        store.ensure_branches()
        return store

    def read_json(self, path: Path, default):
        if not path.exists():
            return default
        return json.loads(path.read_text(encoding="utf-8"))

    def write_json(self, path: Path, data) -> None:
        path.parent.mkdir(parents=True, exist_ok=True)
        tmp = path.with_suffix(path.suffix + ".tmp")
        tmp.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")
        os.replace(tmp, path)

    def load_config(self) -> dict:
        return self.read_json(self.config_path, {})

    def save_config(self, config: dict) -> None:
        self.write_json(self.config_path, config)

    def load_state(self) -> WorldState:
        return WorldState.from_dict(self.read_json(self.state_path, {}))

    def save_state(self, state: WorldState) -> None:
        self.write_json(self.state_path, state.to_dict())

    def load_cursors(self) -> dict:
        return self.read_json(self.cursors_path, {})

    def save_cursors(self, cursors: dict) -> None:
        self.write_json(self.cursors_path, cursors)

    def append_alf(self, records: list[dict]) -> None:
        if not records:
            return
        with self.alf_path.open("a", encoding="utf-8") as handle:
            for record in records:
                handle.write(json.dumps(record, ensure_ascii=False) + "\n")

    def ensure_branches(self) -> None:
        self.refs_dir.mkdir(parents=True, exist_ok=True)
        raw = self.head_path.read_text(encoding="utf-8").strip() if self.head_path.exists() else ""
        if raw.startswith("ref: refs/heads/"):
            branch = raw.split("/", 2)[-1]
            if branch and not self.branch_path(branch).exists():
                self.write_branch(branch, "")
            return
        if any(path.is_file() for path in self.refs_dir.iterdir()):
            return
        self.write_branch("main", raw)
        self.head_path.write_text("ref: refs/heads/main", encoding="utf-8")

    def branch_path(self, name: str) -> Path:
        return self.refs_dir / name

    def write_branch(self, name: str, commit_id: str) -> None:
        self.refs_dir.mkdir(parents=True, exist_ok=True)
        self.branch_path(name).write_text(commit_id, encoding="utf-8")

    def read_branch(self, name: str) -> str:
        path = self.branch_path(name)
        if not path.exists():
            raise RepoError(f"Branch not found: {name}")
        return path.read_text(encoding="utf-8").strip()

    def list_branches(self) -> dict[str, str]:
        self.ensure_branches()
        branches = {}
        if not self.refs_dir.exists():
            return branches
        for path in sorted(self.refs_dir.iterdir()):
            if path.is_file():
                branches[path.name] = path.read_text(encoding="utf-8").strip()
        return branches

    def current_branch(self) -> str | None:
        self.ensure_branches()
        raw = self.head_path.read_text(encoding="utf-8").strip() if self.head_path.exists() else ""
        if raw.startswith("ref: refs/heads/"):
            return raw.split("/", 2)[-1]
        return None

    def read_head(self) -> str:
        self.ensure_branches()
        if not self.head_path.exists():
            return ""
        raw = self.head_path.read_text(encoding="utf-8").strip()
        if raw.startswith("ref: refs/heads/"):
            branch = raw.split("/", 2)[-1]
            return self.read_branch(branch) if branch else ""
        return raw

    def write_head(self, commit_id: str) -> None:
        self.ensure_branches()
        branch = self.current_branch()
        if branch:
            self.write_branch(branch, commit_id)
            self.head_path.write_text(f"ref: refs/heads/{branch}", encoding="utf-8")
            return
        self.head_path.write_text(commit_id, encoding="utf-8")

    def attach_branch(self, name: str) -> None:
        if name not in self.list_branches():
            raise RepoError(f"Branch not found: {name}")
        self.head_path.write_text(f"ref: refs/heads/{name}", encoding="utf-8")

    def detach_head(self, commit_id: str) -> None:
        self.head_path.write_text(commit_id, encoding="utf-8")

    def commit_path(self, commit_id: str) -> Path:
        return self.commits_dir / f"{commit_id}.json"

    def load_commit(self, commit_id: str) -> dict:
        path = self.commit_path(commit_id)
        if not path.exists():
            matches = sorted(self.commits_dir.glob(f"{commit_id}*.json"))
            if len(matches) == 1:
                path = matches[0]
            else:
                raise RepoError(f"Commit not found: {commit_id}")
        return json.loads(path.read_text(encoding="utf-8"))

    def list_commits(self) -> list[dict]:
        commits = []
        for path in self.commits_dir.glob("*.json"):
            commits.append(json.loads(path.read_text(encoding="utf-8")))
        commits.sort(key=lambda item: item.get("created_at", ""))
        return commits

    def history(self, commit_id: str | None = None) -> list[dict]:
        current = commit_id if commit_id is not None else self.read_head()
        chain = []
        seen = set()
        while current:
            if current in seen:
                raise RepoError("Commit history cycle detected.")
            seen.add(current)
            commit = self.load_commit(current)
            chain.append(commit)
            current = commit.get("parent") or ""
        chain.reverse()
        return chain

    def ancestors(self, commit_id: str | None) -> set[str]:
        found: set[str] = set()
        stack = [commit_id] if commit_id else []
        while stack:
            current = stack.pop()
            if not current or current in found:
                continue
            found.add(current)
            commit = self.load_commit(current)
            parent = commit.get("parent") or ""
            parent2 = commit.get("parent2") or ""
            if parent:
                stack.append(parent)
            if parent2:
                stack.append(parent2)
        return found

    def save_commit(self, payload: dict) -> dict:
        body = json.dumps(payload, ensure_ascii=False, sort_keys=True)
        commit_id = sha1(body.encode("utf-8")).hexdigest()[:12]
        payload = dict(payload)
        payload["id"] = commit_id
        self.write_json(self.commit_path(commit_id), payload)
        branch = self.current_branch()
        if branch:
            self.write_branch(branch, commit_id)
            self.head_path.write_text(f"ref: refs/heads/{branch}", encoding="utf-8")
        else:
            self.head_path.write_text(commit_id, encoding="utf-8")
        return payload
