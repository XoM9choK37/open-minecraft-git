"""Discover and tail Activity Logger files."""

from __future__ import annotations

from datetime import timedelta
from pathlib import Path

from omg.parser import Event, normalize_command, parse_line
from omg.sessions import event_belongs_to_world, load_world_sessions


LOG_KINDS = {
    "block_place.txt": "place",
    "block_break.txt": "break",
    "commands.txt": "command",
    "console.txt": "command",
}


def default_minecraft_saves() -> Path:
    return Path.home() / "AppData" / "Roaming" / ".minecraft" / "saves"


def discover_activity_logs(explicit: str | None = None) -> Path | None:
    if explicit:
        path = Path(explicit).expanduser()
        return path if path.exists() else None

    saves = default_minecraft_saves()
    if not saves.exists():
        return None
    candidates = sorted(
        saves.glob("*/activity_logs"),
        key=lambda path: path.stat().st_mtime,
        reverse=True,
    )
    return candidates[0] if candidates else None


def iter_log_files(logs_root: Path) -> list[tuple[Path, str, str | None]]:
    files: list[tuple[Path, str, str | None]] = []
    if not logs_root.exists():
        return files

    # Sample layout: the three files sit directly in the folder.
    for name, kind in LOG_KINDS.items():
        direct = logs_root / name
        if direct.exists():
            files.append((direct, kind, None))

    # Player commands.txt often stores only "fill". The full command is in server/console.txt.
    for name, kind in LOG_KINDS.items():
        for path in logs_root.rglob(name):
            player = None
            if path.parent.name not in {logs_root.name, "players", "samples", "server"}:
                player = path.parent.name
            item = (path, kind, player)
            if item not in files and (path, kind, None) not in files:
                files.append(item)
    files.sort(key=lambda item: str(item[0]))
    return files


def sibling_log_roots(world_path: Path | None) -> list[Path]:
    if world_path is None:
        return []
    saves = world_path.parent
    if saves.name != "saves" or not saves.exists():
        return []
    roots = []
    for candidate in saves.iterdir():
        logs = candidate / "activity_logs"
        if candidate.resolve() == world_path.resolve():
            continue
        if logs.exists():
            roots.append(logs)
    return roots


def read_new_events(path: Path, kind: str, player: str | None, cursor: dict) -> tuple[list[Event], dict]:
    key = str(path.resolve())
    offset = int(cursor.get(key, 0))
    if not path.exists():
        return [], cursor

    size = path.stat().st_size
    if size < offset:
        offset = 0

    events: list[Event] = []
    with path.open("r", encoding="utf-8") as handle:
        handle.seek(offset)
        while True:
            line_start = handle.tell()
            line = handle.readline()
            if not line:
                break
            if not line.endswith("\n") and handle.tell() == path.stat().st_size:
                handle.seek(line_start)
                break
            event = parse_line(kind, line, str(path), player)
            if event:
                events.append(event)
        cursor[key] = handle.tell()
    return events, cursor


def event_identity(event: Event) -> tuple:
    return (
        event.timestamp,
        event.kind,
        event.pos.as_tuple() if event.pos else None,
        event.block,
        normalize_command(event.command or ""),
    )


def dedupe_events(events: list[Event]) -> list[Event]:
    seen: set[tuple] = set()
    unique: list[Event] = []
    for event in events:
        key = event_identity(event)
        if key in seen:
            continue
        seen.add(key)
        unique.append(event)
    return unique


def drop_superseded_incomplete_fills(events: list[Event]) -> list[Event]:
    complete = [event for event in events if event.kind == "fill"]
    kept: list[Event] = []
    for event in events:
        if event.kind == "unsupported" and (event.command or "").lower().startswith("fill"):
            superseded = any(
                timedelta(0) <= (filled.timestamp - event.timestamp) <= timedelta(seconds=30)
                for filled in complete
            )
            if superseded:
                continue
        kept.append(event)
    return kept


def collect_new_events(
    logs_root: Path,
    cursors: dict,
    world_name: str | None = None,
    world_path: Path | None = None,
    minecraft_dir: Path | None = None,
) -> tuple[list[Event], dict]:
    roots = [logs_root]
    sessions = []
    if world_name and world_path and minecraft_dir:
        sessions = load_world_sessions(minecraft_dir)
        if sessions:
            roots.extend(sibling_log_roots(world_path))

    collected: list[Event] = []
    for root in roots:
        for path, kind, player in iter_log_files(root):
            events, cursors = read_new_events(path, kind, player, cursors)
            collected.extend(events)

    if world_name and sessions:
        collected = [
            event
            for event in collected
            if event_belongs_to_world(
                event.timestamp,
                event.source_file,
                world_name,
                logs_root,
                sessions,
            )
        ]

    collected = dedupe_events(collected)
    collected = drop_superseded_incomplete_fills(collected)
    collected.sort(key=event_sort_key)
    return collected, cursors


def event_sort_key(event: Event) -> tuple:
    # New logger lines carry a sequence number, so same-second place and break
    # keep the order in which they actually happened.
    # Older lines have only second precision. For those, break stays before
    # place so a same-second replacement is not undone by the earlier break.
    sequence = event.extra.get("seq")
    kind_order = {
        "fill": 0,
        "setblock": 0,
        "clone": 0,
        "place_structure": 0,
        "worldedit_select": 0,
        "worldedit_brush": 0,
        "worldedit": 0,
        "break": 1,
        "place": 2,
    }
    if sequence is not None:
        return (event.timestamp, 0, int(sequence), 0, event.source_file, event.raw)
    return (
        event.timestamp,
        1,
        0,
        kind_order.get(event.kind, 3),
        event.source_file,
        event.raw,
    )
