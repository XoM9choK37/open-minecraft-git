"""Assign Activity Logger lines to the world that was actually open."""

from __future__ import annotations

import gzip
import re
from dataclasses import dataclass
from datetime import datetime
from pathlib import Path


LOG_STAMP_RE = re.compile(
    r"^\[(?P<stamp>[^\]]+)\]"
)
SERVER_LEVEL_RE = re.compile(r"ServerLevel\[(?P<world>.+?)\]")
TIME_RE = re.compile(r"(?P<time>\d{2}:\d{2}:\d{2})")
ISO_DATE_RE = re.compile(r"(?P<year>\d{4})-(?P<month>\d{2})-(?P<day>\d{2})")
LOCAL_DATE_RE = re.compile(
    r"(?P<day>\d{1,2})\s*(?P<month>[^\d\s.]+)\.?\s*(?P<year>\d{4})"
)

MONTHS = {
    "jan": 1,
    "january": 1,
    "янв": 1,
    "feb": 2,
    "february": 2,
    "фев": 2,
    "mar": 3,
    "march": 3,
    "мар": 3,
    "apr": 4,
    "april": 4,
    "апр": 4,
    "may": 5,
    "май": 5,
    "мая": 5,
    "jun": 6,
    "june": 6,
    "июн": 6,
    "jul": 7,
    "july": 7,
    "июл": 7,
    "aug": 8,
    "august": 8,
    "авг": 8,
    "sep": 9,
    "sept": 9,
    "september": 9,
    "сен": 9,
    "oct": 10,
    "october": 10,
    "окт": 10,
    "nov": 11,
    "november": 11,
    "ноя": 11,
    "dec": 12,
    "december": 12,
    "дек": 12,
}


@dataclass(frozen=True)
class WorldSession:
    world_name: str
    start: datetime
    end: datetime | None


def parse_log_timestamp(stamp: str) -> datetime | None:
    stamp = stamp.strip()
    iso = ISO_DATE_RE.search(stamp)
    time_match = TIME_RE.search(stamp)
    if not time_match:
        return None
    hour, minute, second = (int(part) for part in time_match.group("time").split(":"))
    if iso:
        return datetime(
            int(iso.group("year")),
            int(iso.group("month")),
            int(iso.group("day")),
            hour,
            minute,
            second,
        )
    local = LOCAL_DATE_RE.search(stamp)
    if not local:
        return None
    month_token = local.group("month").strip(".").lower()
    month = MONTHS.get(month_token)
    if month is None:
        month = MONTHS.get(month_token[:3])
    if month is None:
        return None
    return datetime(
        int(local.group("year")),
        month,
        int(local.group("day")),
        hour,
        minute,
        second,
    )


def _read_log_lines(path: Path) -> list[str]:
    if path.suffix == ".gz":
        with gzip.open(path, "rt", encoding="utf-8", errors="replace") as handle:
            return handle.readlines()
    return path.read_text(encoding="utf-8", errors="replace").splitlines()


def iter_minecraft_log_files(minecraft_dir: Path) -> list[Path]:
    logs_dir = minecraft_dir / "logs"
    if not logs_dir.exists():
        return []
    files = [
        path
        for path in logs_dir.iterdir()
        if path.is_file()
        and (
            path.name == "latest.log"
            or path.name.endswith(".log")
            or path.name.endswith(".log.gz")
        )
        and not path.name.startswith("debug")
    ]
    files.sort(key=lambda path: (path.stat().st_mtime, path.name))
    return files


def load_world_sessions(minecraft_dir: Path | None) -> list[WorldSession]:
    if minecraft_dir is None:
        return []
    sessions: list[WorldSession] = []
    current_world: str | None = None
    current_start: datetime | None = None

    def close(at: datetime | None) -> None:
        nonlocal current_world, current_start
        if current_world and current_start:
            sessions.append(WorldSession(current_world, current_start, at))
        current_world = None
        current_start = None

    for path in iter_minecraft_log_files(minecraft_dir):
        try:
            lines = _read_log_lines(path)
        except OSError:
            continue
        for line in lines:
            stamp_match = LOG_STAMP_RE.match(line)
            if not stamp_match:
                continue
            timestamp = parse_log_timestamp(stamp_match.group("stamp"))
            if timestamp is None:
                continue
            level = SERVER_LEVEL_RE.search(line)
            if level:
                world_name = level.group("world")
                if current_world != world_name:
                    close(timestamp)
                    current_world = world_name
                    current_start = timestamp
                continue
            if "Stopping singleplayer server" in line or line.endswith("Stopping server"):
                close(timestamp)
    if current_world and current_start:
        sessions.append(WorldSession(current_world, current_start, None))
    sessions.sort(key=lambda item: item.start)
    return sessions


def world_at(sessions: list[WorldSession], timestamp: datetime) -> str | None:
    matched = None
    for session in sessions:
        if timestamp < session.start:
            continue
        if session.end is not None and timestamp > session.end:
            continue
        matched = session.world_name
    return matched


def event_belongs_to_world(
    timestamp: datetime,
    source_file: str,
    world_name: str,
    own_logs_root: Path,
    sessions: list[WorldSession],
) -> bool:
    active = world_at(sessions, timestamp) if sessions else None
    if active is not None:
        return active == world_name
    try:
        Path(source_file).resolve().relative_to(own_logs_root.resolve())
        return True
    except ValueError:
        return False
