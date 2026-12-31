"""High-level OMG operations: init, ingest, commit, branch, load."""

from __future__ import annotations

import shutil
from pathlib import Path

from omg.datapack import (
    branch_storage_lines,
    ensure_datapack,
    reset_functions,
    restore_function_name,
    write_action_function,
    write_dispatch_function,
    write_load_function,
    write_restore_function,
)
from omg.export import origin_of, write_schematic
from omg.parser import (
    Event,
    blocks_equal,
    is_air,
    is_omg_restore_function,
    normalize_block,
    parse_omg_action,
)
from omg.globalcfg import minecraft_dir_from_global
from omg.paths import (
    build_world_config,
    default_worldedit_schematics,
    find_world_root,
    merge_apply_function_name,
    merge_function_name,
    rebase_apply_function_name,
    rebase_function_name,
    schematic_stem,
    slugify,
    switch_function_name,
    validate_world_for_init,
    world_from_logs,
)
from omg.store import RepoError, Store, utc_now
from omg.watcher import collect_new_events
from omg.world import WorldState


def worldedit_selection_text(state: WorldState) -> str | None:
    parts = []
    for player, session in sorted(state.we_sessions.items()):
        if not session.get("complete") or not session.get("pos1") or not session.get("pos2"):
            continue
        pos1 = session["pos1"]
        pos2 = session["pos2"]
        label = player if player != "local" else "player"
        parts.append(
            f"{label} {pos1[0]},{pos1[1]},{pos1[2]} -> {pos2[0]},{pos2[1]},{pos2[2]}"
        )
    return "; ".join(parts) if parts else None


def worldedit_brush_text(state: WorldState) -> str | None:
    parts = []
    for player, session in sorted(state.we_sessions.items()):
        details = []
        if session.get("brush"):
            details.append(str(session["brush"]))
        if session.get("mask"):
            details.append("mask " + str(session["mask"]))
        if not details:
            continue
        label = player if player != "local" else "player"
        parts.append(f"{label} {'; '.join(details)}")
    return "; ".join(parts) if parts else None


PROGRAM_ROOT = Path(__file__).resolve().parents[1]


def event_to_record(event: Event) -> dict:
    return {
        "timestamp": event.timestamp.isoformat(sep=" "),
        "kind": event.kind,
        "player": event.player,
        "raw": event.raw,
        "command": event.command,
        "block": event.block,
        "pos": event.pos.as_tuple() if event.pos else None,
        "extra": event.extra,
        "source_file": event.source_file,
    }


def changes_to_blocks(changes: list[dict]) -> dict[str, str]:
    return {f"{item['x']},{item['y']},{item['z']}": normalize_block(item["new"]) for item in changes}


class Repository:
    def __init__(self, store: Store) -> None:
        self.store = store

    @classmethod
    def init(
        cls,
        root: Path,
        logs: str | None = None,
        samples: bool = False,
        world: str | None = None,
        world_path: str | None = None,
        minecraft_dir: str | Path | None = None,
        force: bool = False,
    ) -> "Repository":
        root = root.resolve()
        world_dir = None
        logs_path = None
        install = False
        repo_root = root

        resolved_minecraft = Path(minecraft_dir).resolve() if minecraft_dir else None

        if samples:
            logs_path = (root / "samples").resolve()
        else:
            resolved_minecraft = resolved_minecraft or minecraft_dir_from_global()
            world_dir = find_world_root(root)
            if world_dir is None:
                raise RepoError(
                    "Current folder is not a Minecraft world. "
                    "Open the world folder that contains level.dat and run `omg init`."
                )
            validate_world_for_init(world_dir, resolved_minecraft)
            logs_path = world_dir / "activity_logs"
            logs_path.mkdir(parents=True, exist_ok=True)
            install = True
            repo_root = world_dir

        if (repo_root / ".omg" / "config.json").exists() and not force:
            raise RepoError("OMG repository already exists. Use --force to reinitialize.")

        config = build_world_config(
            world_dir=world_dir,
            logs_path=Path(logs_path) if logs_path else None,
            minecraft_dir=resolved_minecraft,
            install_to_minecraft=install,
        )
        config["created_at"] = utc_now()
        store = Store.create(repo_root, config)
        repo = cls(store)
        repo.prepare_minecraft_targets()
        return repo

    @classmethod
    def open(cls, root: Path | None = None, world: str | None = None) -> "Repository":
        migrate_legacy_repo()
        repo = cls(Store.open(root, world=world))
        repo.ensure_world_config()
        return repo

    def config(self) -> dict:
        return self.store.load_config()

    def logs_path(self) -> Path:
        config = self.config()
        path = Path(config.get("logs_path") or "")
        if not path.exists():
            raise RepoError(
                "Log folder is not configured or does not exist. "
                "Re-run init inside the world folder, or edit .omg/config.json."
            )
        return path

    def prepare_minecraft_targets(self) -> None:
        config = self.config()
        if not config.get("install_to_minecraft"):
            return
        schem_dir = config.get("schematics_dir") or str(self.store.repo / "schematics")
        worldedit_dir = config.get("worldedit_schematics_dir")
        datapack_dir = config.get("datapack_dir")
        world_name = config.get("world_name") or "world"
        Path(schem_dir).mkdir(parents=True, exist_ok=True)
        if worldedit_dir:
            Path(worldedit_dir).mkdir(parents=True, exist_ok=True)
        if datapack_dir:
            ensure_datapack(Path(datapack_dir), world_name)
        logs_path = Path(config.get("logs_path") or "")
        if logs_path:
            logs_path.mkdir(parents=True, exist_ok=True)

    def ensure_world_config(self) -> None:
        config = self.config()
        logs = Path(config.get("logs_path") or "")
        world_dir = Path(config["world_path"]) if config.get("world_path") else None
        if world_dir is None and logs.exists():
            world_dir = world_from_logs(logs)
        if not world_dir:
            return
        updated = build_world_config(
            world_dir=world_dir,
            logs_path=world_dir / "activity_logs",
            minecraft_dir=Path(config["minecraft_dir"]) if config.get("minecraft_dir") else None,
            install_to_minecraft=True,
        )
        updated["created_at"] = config.get("created_at") or utc_now()
        if updated != {**config, "created_at": updated["created_at"]}:
            self.store.save_config(updated)
        self.prepare_minecraft_targets()

    def ingest(self) -> dict:
        state = self.store.load_state()
        cursors = self.store.load_cursors()
        config = self.config()
        world_path = Path(config["world_path"]) if config.get("world_path") else None
        minecraft_dir = Path(config["minecraft_dir"]) if config.get("minecraft_dir") else None
        events, cursors = collect_new_events(
            self.logs_path(),
            cursors,
            world_name=config.get("world_name"),
            world_path=world_path,
            minecraft_dir=minecraft_dir,
        )
        records = []
        writes = 0
        skipped = 0
        warnings = []
        state.prune_status_noise()
        for index, event in enumerate(events):
            action = parse_omg_action(event.command) if event.kind == "function" else None
            if action and action["kind"] == "internal":
                skipped += 1
                records.append(event_to_record(event))
                continue
            if action and self._omg_function_missed_world_changes(state, action, events, index):
                warning = (
                    f"{event.raw} [world did not change; run /reload and repeat this function]"
                )
                state.warnings.append(warning)
                warnings.append(warning)
                skipped += 1
                records.append(event_to_record(event))
                continue
            restored = self._apply_omg_function(state, event)
            if restored:
                skipped += 1
                records.append(event_to_record(event))
                continue
            if event.kind == "function" and is_omg_restore_function(event.command or ""):
                skipped += 1
                records.append(event_to_record(event))
                continue
            result = state.apply_event(event)
            writes += result.writes
            skipped += result.skipped
            warnings.extend(result.warnings)
            records.append(event_to_record(event))
        self.store.append_alf(records)
        self.store.save_cursors(cursors)
        self.store.save_state(state)
        return {
            "events": len(events),
            "writes": writes,
            "skipped": skipped,
            "warnings": warnings,
            "dirty": len(state.dirty_positions()),
        }

    def status(self) -> dict:
        ingest = self.ingest()
        state = self.store.load_state()
        dirty = state.snapshot_against_head()
        config = self.config()
        return {
            "head": self.store.read_head() or "(no commits)",
            "branch": self.store.current_branch() or "(detached)",
            "repo": str(self.store.repo),
            "logs_path": str(self.logs_path()),
            "world_name": config.get("world_name"),
            "world_path": config.get("world_path"),
            "ingested_now": ingest["events"],
            "dirty_blocks": len(dirty),
            "known_blocks": len(state.current),
            "warnings": state.warnings[-10:],
            "unsupported": len(state.unsupported),
            "changes": dirty,
            "selection": worldedit_selection_text(state),
            "brush": worldedit_brush_text(state),
        }

    def compact(self) -> dict:
        self.ingest()
        state = self.store.load_state()
        removed = state.compact()
        self.store.save_state(state)
        return {"removed": removed, "dirty": len(state.dirty_positions())}

    def _apply_omg_function(self, state: WorldState, event: Event, update_head: bool = True) -> bool:
        if event.kind != "function" or not event.command:
            return False
        action = parse_omg_action(event.command)
        if not action:
            return False
        try:
            return self._apply_parsed_omg_action(state, action, update_head)
        except RepoError as exc:
            state.warnings.append(f"{event.raw} [{exc}]")
            return True

    def _apply_parsed_omg_action(self, state: WorldState, action: dict, update_head: bool) -> bool:
        if action["kind"] == "internal":
            return True
        if action["kind"] == "restore":
            commit_id = action["commit_id"]
            if not self.store.commit_path(commit_id).exists():
                return False
            self._restore_working_tree(state, commit_id)
            if update_head:
                previous = self.store.current_branch()
                self._move_head_to_commit(commit_id)
                if self.store.current_branch() != previous:
                    self.sync()
            return True
        if not update_head:
            if action["kind"] == "switch":
                tip = self._branch_tip(action["branch"])
                if tip:
                    self._restore_working_tree(state, tip)
                return True
            return True
        if action["kind"] == "switch":
            self._switch_branch(state, action["branch"])
            return True
        if action["kind"] == "merge":
            if action.get("into"):
                self._merge_into(state, action["branch"], action["into"])
            else:
                self._merge_branch(state, action["branch"])
            return True
        if action["kind"] == "rebase":
            if action.get("branch"):
                self._rebase_branch_onto(state, action["branch"], action["onto"])
            else:
                self._rebase_onto(state, action["onto"])
            return True
        return False

    def _apply_restore_function(self, state: WorldState, event: Event, update_head: bool = True) -> bool:
        return self._apply_omg_function(state, event, update_head=update_head)

    def _branch_tip(self, branch: str) -> str:
        branches = self.store.list_branches()
        if branch not in branches:
            raise RepoError(f"Branch not found: {branch}")
        return branches[branch]

    def _move_head_to_commit(self, commit_id: str) -> None:
        for name, tip in self.store.list_branches().items():
            if tip == commit_id:
                self.store.attach_branch(name)
                return
        self.store.detach_head(commit_id)

    def _switch_branch(self, state: WorldState, branch: str) -> None:
        tip = self._branch_tip(branch)
        if tip:
            self._restore_working_tree(state, tip)
        else:
            state.head = {}
        self.store.attach_branch(branch)
        self.sync()

    def _commit_branch_name(self, commit: dict) -> str:
        return slugify(commit.get("branch") or "main")

    def _head_branch_for_commit(self, commit_id: str) -> str | None:
        tips = [name for name, tip in self.store.list_branches().items() if tip == commit_id]
        if not tips:
            return None
        recorded = None
        try:
            recorded = self._commit_branch_name(self.store.load_commit(commit_id))
        except RepoError:
            recorded = None
        if recorded in tips:
            return recorded
        current = self.store.current_branch()
        if current in tips:
            return current
        return tips[0]

    def _preview_restored_current(self, state: WorldState, target: dict[str, str]) -> dict[str, str]:
        restored = dict(target)
        for key, block in state.current.items():
            if key not in target:
                restored[key] = block
        return restored

    def _maps_differ(self, left: dict[str, str], right: dict[str, str]) -> bool:
        keys = set(left) | set(right)
        for key in keys:
            old = left.get(key, "minecraft:air")
            new = right.get(key, "minecraft:air")
            if not blocks_equal(old, new):
                return True
        return False

    def _omg_action_result_blocks(self, state: WorldState, action: dict) -> dict[str, str] | None:
        try:
            if action["kind"] == "restore":
                if not self.store.commit_path(action["commit_id"]).exists():
                    return None
                return self._preview_restored_current(state, self.restore_blocks(action["commit_id"]))
            if action["kind"] == "switch":
                tip = self._branch_tip(action["branch"])
                target = self.restore_blocks(tip) if tip else {}
                return self._preview_restored_current(state, target)
            if action["kind"] == "merge":
                target_branch = action.get("into") or self.store.current_branch()
                if not target_branch:
                    return None
                blocks, _text = self._preview_merge_into(action["branch"], target_branch)
                if blocks is None:
                    return None
                return self._preview_restored_current(state, blocks)
            if action["kind"] == "rebase":
                branch = action.get("branch") or self.store.current_branch()
                if not branch:
                    return None
                blocks, _text = self._preview_rebase_branch(branch, action["onto"])
                if blocks is None:
                    return None
                return self._preview_restored_current(state, blocks)
        except RepoError:
            return None
        return None

    def _omg_function_missed_world_changes(
        self,
        state: WorldState,
        action: dict,
        events: list[Event],
        index: int,
    ) -> bool:
        if action["kind"] not in {"switch", "merge", "rebase"}:
            return False
        result = self._omg_action_result_blocks(state, action)
        if result is None or not self._maps_differ(state.current, result):
            return False
        for event in events[index + 1 :]:
            if event.kind in {"place", "break"}:
                return False
            if event.kind in {
                "function",
                "fill",
                "setblock",
                "clone",
                "place_structure",
                "worldedit",
            }:
                return True
        return True

    def _restore_working_tree(self, state: WorldState, commit_id: str) -> dict[str, str]:
        """Move HEAD blocks to a commit and keep edits the restore does not touch.

        A restore function rewrites only coordinates stored in commit history.
        Uncommitted blocks on every other coordinate stay in the world, so they
        stay in the working tree and remain dirty against the restored HEAD.
        """
        previous = dict(state.current)
        target = self.restore_blocks(commit_id)
        restored = dict(target)
        for key, block in previous.items():
            if key not in target:
                restored[key] = block
        state.current = restored
        state.head = dict(target)
        return target

    def commit_delta(self, commit_id: str) -> dict[str, str]:
        commit = self.store.load_commit(commit_id)
        return changes_to_blocks(commit["changes"])

    def all_history(self) -> list[dict]:
        head = self.store.read_head()
        if not head:
            return []
        return self.store.history(head)

    def restore_blocks(self, commit_id: str) -> dict[str, str]:
        target_history = self.store.history(commit_id)
        known_commits = self.store.list_commits() or target_history
        origin: dict[str, str] = {}
        for commit in known_commits:
            for change in commit["changes"]:
                key = f"{change['x']},{change['y']},{change['z']}"
                origin.setdefault(key, normalize_block(change["old"]))
        current = dict(origin)
        for commit in target_history:
            for change in commit["changes"]:
                key = f"{change['x']},{change['y']},{change['z']}"
                current[key] = normalize_block(change["new"])
        return current

    def snapshot_for(self, commit_id: str | None = None) -> dict[str, str]:
        target = commit_id or self.store.read_head()
        if not target:
            return {}
        restored = self.restore_blocks(target)
        target_history = self.store.history(target)
        origin: dict[str, str] = {}
        for commit in target_history:
            for change in commit["changes"]:
                key = f"{change['x']},{change['y']},{change['z']}"
                origin.setdefault(key, normalize_block(change["old"]))
        cleaned = {}
        for key, block in restored.items():
            if key not in origin:
                continue
            if normalize_block(block) != origin.get(key) or is_air(block):
                cleaned[key] = normalize_block(block)
        return cleaned

    def commit(self, message: str) -> dict:
        if not message.strip():
            raise RepoError("Commit message is required.")
        self.ingest()
        state = self.store.load_state()
        state.compact()
        changes = state.snapshot_against_head()
        if not changes:
            raise RepoError("Nothing to commit.")
        payload = {
            "parent": self.store.read_head(),
            "message": message.strip(),
            "created_at": utc_now(),
            "branch": self.store.current_branch() or "detached",
            "changes": changes,
        }
        commit = self.store.save_commit(payload)
        state.mark_committed()
        self.store.save_state(state)
        artifacts = self.sync()
        return {"commit": commit, "artifacts": artifacts, "export": self.describe_commit(commit)}

    def log(self) -> list[dict]:
        self.ingest()
        commits = self.store.list_commits()
        head_ids = {commit["id"] for commit in self.store.history()} if self.store.read_head() else set()
        for commit in commits:
            commit["on_head"] = commit["id"] in head_ids
            commit["branch"] = self._commit_branch_name(commit)
        commits.sort(key=lambda item: item.get("created_at", ""), reverse=True)
        return commits

    def describe_commit(self, commit: dict) -> dict:
        delta = changes_to_blocks(commit["changes"])
        origin = origin_of(delta)
        branch = self._commit_branch_name(commit)
        schem_name = schematic_stem(commit["id"], commit["message"], origin, branch)
        config = self.config()
        schem_dir = config.get("schematics_dir") or str(self.store.repo / "schematics")
        schematic = str(Path(schem_dir) / f"{schem_name}.schem") if schem_dir else None
        function = restore_function_name(commit["id"], commit["message"], branch)
        worldedit_dir = config.get("worldedit_schematics_dir")
        return {
            "id": commit["id"],
            "message": commit["message"],
            "origin": origin,
            "delta_blocks": len(delta),
            "restore_blocks": len(self.restore_blocks(commit["id"])),
            "schematic": schematic,
            "schematic_name": schem_name,
            "function": f"omg:{function}",
            "worldedit_folder": Path(worldedit_dir).name if worldedit_dir else None,
            "branch": branch,
        }

    def load(self, commit_id: str | None = None) -> dict:
        target = commit_id or self.store.read_head()
        if not target:
            raise RepoError("No commits to load.")
        commit = self.store.load_commit(target)
        self.sync()
        return self.describe_commit(commit)

    def create_branch(self, name: str) -> dict:
        self.ingest()
        branch = slugify(name)
        if not branch:
            raise RepoError("Branch name is required.")
        if branch in self.store.list_branches():
            raise RepoError(f"Branch already exists: {branch}")
        self.store.write_branch(branch, self.store.read_head())
        self.sync()
        return {
            "branch": branch,
            "tip": self.store.read_head(),
            "switch": f"omg:{switch_function_name(branch)}",
            "merge": f"omg:{merge_function_name(branch)}",
            "rebase": f"omg:{rebase_function_name(branch)}",
        }

    def list_branch_info(self) -> list[dict]:
        current = self.store.current_branch()
        rows = []
        for name, tip in self.store.list_branches().items():
            rows.append(
                {
                    "name": name,
                    "tip": tip,
                    "current": name == current,
                    "switch": f"omg:{switch_function_name(name)}",
                    "merge": f"omg:{merge_function_name(name)}",
                    "rebase": f"omg:{rebase_function_name(name)}",
                }
            )
        return rows

    def merge_base(self, left: str, right: str) -> str:
        if not left or not right:
            return ""
        left_ancestors = self.store.ancestors(left)
        queue = [right]
        seen = set()
        while queue:
            current = queue.pop(0)
            if not current or current in seen:
                continue
            seen.add(current)
            if current in left_ancestors:
                return current
            commit = self.store.load_commit(current)
            if commit.get("parent"):
                queue.append(commit["parent"])
            if commit.get("parent2"):
                queue.append(commit["parent2"])
        return ""

    def _snapshot_or_empty(self, commit_id: str) -> dict[str, str]:
        if not commit_id:
            return {}
        return self.restore_blocks(commit_id)

    def _three_way_merge(self, base_id: str, ours_id: str, theirs_id: str) -> tuple[dict[str, str], list[str]]:
        base = self._snapshot_or_empty(base_id)
        ours = self._snapshot_or_empty(ours_id)
        theirs = self._snapshot_or_empty(theirs_id)
        keys = set(base) | set(ours) | set(theirs)
        merged = {}
        conflicts = []
        for key in keys:
            base_block = base.get(key)
            our_block = ours.get(key)
            their_block = theirs.get(key)
            if our_block == their_block or (
                our_block is not None and their_block is not None and blocks_equal(our_block, their_block)
            ):
                if our_block is not None:
                    merged[key] = our_block
                continue
            if our_block == base_block or (
                our_block is not None and base_block is not None and blocks_equal(our_block, base_block)
            ) or (our_block is None and base_block is None):
                if their_block is not None:
                    merged[key] = their_block
                continue
            if their_block == base_block or (
                their_block is not None and base_block is not None and blocks_equal(their_block, base_block)
            ) or (their_block is None and base_block is None):
                if our_block is not None:
                    merged[key] = our_block
                continue
            conflicts.append(key)
        return merged, conflicts

    def _preview_merge(self, other: str) -> tuple[dict[str, str] | None, str]:
        current = self.store.current_branch()
        if not current:
            return None, "Cannot merge while HEAD is detached"
        return self._preview_merge_into(other, current)

    def _preview_merge_into(self, other: str, current: str) -> tuple[dict[str, str] | None, str]:
        if other == current:
            return None, "Cannot merge a branch into itself"
        try:
            theirs = self._branch_tip(other)
            ours = self._branch_tip(current)
        except RepoError as exc:
            return None, str(exc)
        if not theirs:
            return None, f"Branch {other} has no commits"
        if ours and theirs in self.store.ancestors(ours):
            return self._snapshot_or_empty(ours), f"Already up to date with {other}"
        if not ours or ours in self.store.ancestors(theirs):
            return self.restore_blocks(theirs), f"Fast-forwarded to {other}"
        merged, conflicts = self._three_way_merge(self.merge_base(ours, theirs), ours, theirs)
        if conflicts:
            return None, f"Merge conflict at {', '.join(conflicts[:8])}"
        return merged, f"Merged {other} into {current}"

    def _preview_rebase(self, onto: str) -> tuple[dict[str, str] | None, str]:
        current = self.store.current_branch()
        if not current:
            return None, "Cannot rebase while HEAD is detached"
        return self._preview_rebase_branch(current, onto)

    def _preview_rebase_branch(self, current: str, onto: str) -> tuple[dict[str, str] | None, str]:
        if onto == current:
            return None, "Cannot rebase a branch onto itself"
        try:
            target = self._branch_tip(onto)
            ours = self._branch_tip(current)
        except RepoError as exc:
            return None, str(exc)
        if not target:
            return None, f"Branch {onto} has no commits"
        if not ours:
            return self.restore_blocks(target), f"Rebased {current} onto {onto}"
        if ours == target or target in self.store.ancestors(ours) or ours in self.store.ancestors(target):
            return self._snapshot_or_empty(ours), f"Already based on {onto}"
        base = self.merge_base(ours, target)
        replay = []
        cursor = ours
        while cursor and cursor != base:
            commit = self.store.load_commit(cursor)
            if commit.get("parent2"):
                return None, "Cannot rebase a branch that contains a merge commit"
            replay.append(commit)
            cursor = commit.get("parent") or ""
        replay.reverse()
        snapshot = self._snapshot_or_empty(target)
        for commit in replay:
            for change in commit["changes"]:
                key = f"{change['x']},{change['y']},{change['z']}"
                current_block = snapshot.get(key, "minecraft:air")
                expected_old = normalize_block(change["old"])
                new_block = normalize_block(change["new"])
                if not blocks_equal(current_block, expected_old) and not blocks_equal(current_block, new_block):
                    return None, f"Rebase conflict at {key}"
                snapshot[key] = new_block
        return snapshot, f"Rebased {current} onto {onto}"

    def _changes_between(self, old_state: dict[str, str], new_state: dict[str, str]) -> list[dict]:
        changes = []
        for key in sorted(set(old_state) | set(new_state)):
            old = old_state.get(key, "minecraft:air")
            new = new_state.get(key, "minecraft:air")
            if blocks_equal(old, new):
                continue
            x, y, z = (int(part) for part in key.split(","))
            changes.append({"x": x, "y": y, "z": z, "old": old, "new": new})
        return changes

    def _merge_branch(self, state: WorldState, other: str) -> None:
        current = self.store.current_branch()
        if not current:
            raise RepoError("Cannot merge while HEAD is detached. Switch to a branch first.")
        if other == current:
            raise RepoError("Cannot merge a branch into itself.")
        ours = self.store.read_head()
        theirs = self._branch_tip(other)
        if not theirs:
            raise RepoError(f"Branch {other} has no commits.")
        if ours and theirs in self.store.ancestors(ours):
            return
        if not ours or ours in self.store.ancestors(theirs):
            self._restore_working_tree(state, theirs)
            self.store.write_branch(current, theirs)
            state.mark_committed()
            self.sync()
            return
        base = self.merge_base(ours, theirs)
        merged, conflicts = self._three_way_merge(base, ours, theirs)
        if conflicts:
            preview = ", ".join(conflicts[:8])
            raise RepoError(f"Merge conflict at {preview}")
        ours_state = self._snapshot_or_empty(ours)
        previous = dict(state.current)
        restored = dict(merged)
        for key, block in previous.items():
            if key not in restored:
                restored[key] = block
        state.current = restored
        state.head = dict(merged)
        payload = {
            "parent": ours,
            "parent2": theirs,
            "message": f"merge {other}",
            "created_at": utc_now(),
            "branch": current,
            "merge": True,
            "changes": self._changes_between(ours_state, merged),
        }
        commit = self.store.save_commit(payload)
        state.mark_committed()
        self.store.save_state(state)
        self.sync()
        return commit

    def _merge_into(self, state: WorldState, source: str, target: str) -> None:
        if target not in self.store.list_branches():
            raise RepoError(f"Branch not found: {target}")
        if self.store.current_branch() != target:
            tip = self._branch_tip(target)
            if tip:
                self._restore_working_tree(state, tip)
            else:
                state.head = {}
            self.store.attach_branch(target)
        self._merge_branch(state, source)

    def _rebase_onto(self, state: WorldState, onto: str) -> None:
        current = self.store.current_branch()
        if not current:
            raise RepoError("Cannot rebase while HEAD is detached. Switch to a branch first.")
        if onto == current:
            raise RepoError("Cannot rebase a branch onto itself.")
        ours = self.store.read_head()
        target = self._branch_tip(onto)
        if not target:
            raise RepoError(f"Branch {onto} has no commits.")
        if not ours:
            self.store.write_branch(current, target)
            self._restore_working_tree(state, target)
            self.sync()
            return
        if ours == target or target in self.store.ancestors(ours) or ours in self.store.ancestors(target):
            return
        base = self.merge_base(ours, target)
        replay = []
        cursor = ours
        while cursor and cursor != base:
            commit = self.store.load_commit(cursor)
            if commit.get("parent2"):
                raise RepoError("Cannot rebase a branch that contains a merge commit.")
            replay.append(commit)
            cursor = commit.get("parent") or ""
        replay.reverse()
        snapshot = self._snapshot_or_empty(target)
        parent = target
        for commit in replay:
            new_changes = []
            for change in commit["changes"]:
                key = f"{change['x']},{change['y']},{change['z']}"
                current_block = snapshot.get(key, "minecraft:air")
                expected_old = normalize_block(change["old"])
                new_block = normalize_block(change["new"])
                if not blocks_equal(current_block, expected_old) and not blocks_equal(current_block, new_block):
                    raise RepoError(f"Rebase conflict at {key}")
                if blocks_equal(current_block, new_block):
                    continue
                new_changes.append(
                    {
                        "x": change["x"],
                        "y": change["y"],
                        "z": change["z"],
                        "old": current_block,
                        "new": new_block,
                    }
                )
                snapshot[key] = new_block
            payload = {
                "parent": parent,
                "message": commit["message"],
                "created_at": utc_now(),
                "branch": current,
                "rebased_from": commit["id"],
                "changes": new_changes,
            }
            saved = self.store.save_commit(payload)
            parent = saved["id"]
        self._restore_working_tree(state, parent)
        state.mark_committed()
        self.store.save_state(state)
        self.sync()

    def _rebase_branch_onto(self, state: WorldState, branch: str, onto: str) -> None:
        if branch not in self.store.list_branches():
            raise RepoError(f"Branch not found: {branch}")
        if self.store.current_branch() != branch:
            tip = self._branch_tip(branch)
            if tip:
                self._restore_working_tree(state, tip)
            else:
                state.head = {}
            self.store.attach_branch(branch)
        self._rebase_onto(state, onto)

    def rebuild_history_from_logs(self) -> dict:
        """Replay assigned log events and rewrite existing commits in place.

        Commit ids, messages, parents, and timestamps stay the same. This is
        used when earlier commits missed fill or place lines that the logger
        wrote into another world's folder.
        """
        history = self.all_history()
        if not history:
            raise RepoError("No commits to rebuild.")

        cursors: dict = {}
        config = self.config()
        world_path = Path(config["world_path"]) if config.get("world_path") else None
        minecraft_dir = Path(config["minecraft_dir"]) if config.get("minecraft_dir") else None
        events, cursors = collect_new_events(
            self.logs_path(),
            cursors,
            world_name=config.get("world_name"),
            world_path=world_path,
            minecraft_dir=minecraft_dir,
        )

        state = WorldState()
        records = []
        index = 0
        rebuilt = []
        for commit in history:
            cutoff = _commit_local_time(commit["created_at"])
            while index < len(events) and events[index].timestamp <= cutoff:
                if not self._apply_restore_function(state, events[index], update_head=False):
                    state.apply_event(events[index])
                records.append(event_to_record(events[index]))
                index += 1
            state.compact()
            changes = state.snapshot_against_head()
            payload = {
                "id": commit["id"],
                "parent": commit.get("parent") or "",
                "message": commit["message"],
                "created_at": commit["created_at"],
                "changes": changes,
            }
            self.store.write_json(self.store.commit_path(commit["id"]), payload)
            state.mark_committed()
            rebuilt.append({"id": commit["id"], "blocks": len(changes)})

        while index < len(events):
            if not self._apply_restore_function(state, events[index], update_head=False):
                state.apply_event(events[index])
            records.append(event_to_record(events[index]))
            index += 1

        self.store.alf_path.write_text("", encoding="utf-8")
        self.store.append_alf(records)
        self.store.save_cursors(cursors)
        self.store.save_state(state)
        artifacts = self.sync()
        return {"commits": rebuilt, "dirty": len(state.dirty_positions()), "artifacts": artifacts}

    def sync(self) -> dict:
        self.cleanup_legacy_artifacts()
        self.prepare_minecraft_targets()
        config = self.config()
        written_schematics = []
        written_functions = []

        if config.get("install_to_minecraft"):
            schem_dir = Path(config.get("schematics_dir") or (self.store.repo / "schematics"))
            worldedit_dir = Path(config["worldedit_schematics_dir"]) if config.get("worldedit_schematics_dir") else None
            for folder in [schem_dir, worldedit_dir]:
                if folder is None:
                    continue
                if folder.exists():
                    for path in folder.glob("*"):
                        if path.is_file():
                            path.unlink()
                else:
                    folder.mkdir(parents=True, exist_ok=True)

            datapack_dir = Path(config["datapack_dir"])
            functions = reset_functions(datapack_dir)
            ensure_datapack(datapack_dir, config.get("world_name") or "world")

            for commit in self.store.list_commits():
                delta = changes_to_blocks(commit["changes"])
                origin = origin_of(delta)
                branch = self._commit_branch_name(commit)
                schem_name = schematic_stem(commit["id"], commit["message"], origin, branch)
                schem_path = write_schematic(schem_dir, schem_name, delta)
                if schem_path:
                    written_schematics.append(str(schem_path))
                    if worldedit_dir:
                        shutil.copy2(schem_path, worldedit_dir / schem_path.name)

                restore = self.restore_blocks(commit["id"])
                fn_name = restore_function_name(commit["id"], commit["message"], branch)
                write_restore_function(
                    functions / f"{fn_name}.mcfunction",
                    restore,
                    commit["id"],
                    commit["message"],
                    branch,
                    self._head_branch_for_commit(commit["id"]),
                )
                written_functions.append(f"omg:{fn_name}")

            current = self.store.current_branch() or "detached"
            write_load_function(functions / "load.mcfunction", current)
            written_functions.append("omg:load")
            branches = self.store.list_branches()
            apply_dir = functions / "apply"
            apply_dir.mkdir(parents=True, exist_ok=True)
            for name, tip in branches.items():
                switch_name = switch_function_name(name)
                switch_blocks = self.restore_blocks(tip) if tip else {}
                write_action_function(
                    functions / f"{switch_name}.mcfunction",
                    switch_blocks,
                    f"Switching to branch {name}",
                    f"Switched to branch {name}",
                    prelude=branch_storage_lines(name),
                )
                written_functions.append(f"omg:{switch_name}")

                merge_name = merge_function_name(name)
                merge_cases = []
                for current_name in branches:
                    if current_name == name:
                        merge_cases.append((current_name, None, "Cannot merge a branch into itself"))
                        continue
                    apply_name = merge_apply_function_name(name, current_name)
                    merge_blocks, merge_text = self._preview_merge_into(name, current_name)
                    write_action_function(
                        functions / f"{apply_name}.mcfunction",
                        merge_blocks,
                        f"Merging {name} into {current_name}",
                        merge_text,
                        prelude=branch_storage_lines(current_name),
                        reload_after=merge_text.startswith(("Merged ", "Fast-forwarded ")),
                    )
                    merge_cases.append((current_name, f"omg:{apply_name}", ""))
                write_dispatch_function(
                    functions / f"{merge_name}.mcfunction",
                    f"Merging {name}",
                    "Cannot merge while HEAD is detached",
                    merge_cases,
                )
                written_functions.append(f"omg:{merge_name}")

                rebase_name = rebase_function_name(name)
                rebase_cases = []
                for current_name in branches:
                    if current_name == name:
                        rebase_cases.append((current_name, None, "Cannot rebase a branch onto itself"))
                        continue
                    apply_name = rebase_apply_function_name(current_name, name)
                    rebase_blocks, rebase_text = self._preview_rebase_branch(current_name, name)
                    write_action_function(
                        functions / f"{apply_name}.mcfunction",
                        rebase_blocks,
                        f"Rebasing {current_name} onto {name}",
                        rebase_text,
                        prelude=branch_storage_lines(current_name),
                        reload_after=rebase_text.startswith("Rebased "),
                    )
                    rebase_cases.append((current_name, f"omg:{apply_name}", ""))
                write_dispatch_function(
                    functions / f"{rebase_name}.mcfunction",
                    f"Rebasing onto {name}",
                    "Cannot rebase while HEAD is detached",
                    rebase_cases,
                )
                written_functions.append(f"omg:{rebase_name}")

        return {
            "schematics": written_schematics,
            "functions": written_functions,
            "head": self.store.read_head(),
        }

    def cleanup_legacy_artifacts(self) -> None:
        config = self.config()
        minecraft_dir = Path(config["minecraft_dir"]) if config.get("minecraft_dir") else None
        world_name = config.get("world_name")
        leftovers = [PROGRAM_ROOT / "exports"]
        if minecraft_dir and world_name:
            leftovers.append(
                default_worldedit_schematics(minecraft_dir) / f"{world_name} - omg"
            )
            leftovers.append(default_worldedit_schematics(minecraft_dir) / "commit.schem")
            leftovers.append(default_worldedit_schematics(minecraft_dir) / "load.schem")
        for path in leftovers:
            if path.is_dir():
                shutil.rmtree(path, ignore_errors=True)
            elif path.is_file():
                path.unlink(missing_ok=True)

        datapack_dir = config.get("datapack_dir")
        if datapack_dir:
            functions = Path(datapack_dir) / "data" / "omg" / "function"
            if functions.exists():
                for path in functions.glob("*.mcfunction"):
                    name = path.stem
                    if name.startswith(("commit_", "load_", "checkout", "undo_after_")):
                        path.unlink(missing_ok=True)


def _commit_local_time(created_at: str):
    from datetime import datetime

    parsed = datetime.fromisoformat(created_at)
    if parsed.tzinfo is not None:
        parsed = parsed.astimezone().replace(tzinfo=None)
    return parsed


def migrate_legacy_repo() -> None:
    legacy = PROGRAM_ROOT / ".omg"
    if not (legacy / "config.json").exists():
        return
    config = Store(PROGRAM_ROOT).load_config()
    world_path = config.get("world_path")
    if not world_path:
        logs = Path(config.get("logs_path") or "")
        world = world_from_logs(logs) if logs.exists() else None
        world_path = str(world) if world else None
    if not world_path:
        return
    destination = Path(world_path) / ".omg"
    if destination.exists():
        shutil.rmtree(legacy, ignore_errors=True)
        return
    shutil.move(str(legacy), str(destination))
