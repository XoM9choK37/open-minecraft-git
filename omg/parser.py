"""Parse Activity Logger text lines into structured events."""

from __future__ import annotations

import json
import re
from dataclasses import dataclass, field
from datetime import datetime
from functools import lru_cache
from pathlib import Path
from typing import Iterable


TIMESTAMP_FORMATS = (
    "%Y-%m-%d %H:%M:%S.%f",
    "%Y-%m-%d %H:%M:%S",
)

PLACE_RE = re.compile(
    r"^\[(?P<ts>[^\]]+)\] PLACED (?P<block>\S+) at "
    r"(?P<x>-?\d+), (?P<y>-?\d+), (?P<z>-?\d+)"
    r"(?: replaced (?P<replaced>\S+))?\s*$"
)
BREAK_RE = re.compile(
    r"^\[(?P<ts>[^\]]+)\] BROKE (?P<block>\S+) at "
    r"(?P<x>-?\d+), (?P<y>-?\d+), (?P<z>-?\d+)"
    r"(?: replaced (?P<replaced>\S+))?\s*$"
)
COMMAND_RE = re.compile(r"^\[(?P<ts>[^\]]+)\] (?P<command>.+?)\s*$")

FILL_MODES = {"destroy", "hollow", "keep", "outline", "replace", "strict"}
SETBLOCK_MODES = {"destroy", "keep", "replace", "strict"}
CLONE_MASKS = {"replace", "masked", "filtered"}
CLONE_MODES = {"force", "move", "normal"}
PLACE_KINDS = {"feature", "jigsaw", "structure", "template"}
COORD_RE = re.compile(r"^(?P<rel>~)?(?P<num>-?\d+)?$")
EDIT_COMMAND_HEADS = {"fill", "setblock", "clone", "place", "structure"}
SELECT_RE = re.compile(
    r"^\[(?P<ts>[^\]]+)\] SELECT (?P<which>pos1|pos2) "
    r"(?P<x>-?\d+), (?P<y>-?\d+), (?P<z>-?\d+) "
    r"item (?P<item>\S+) at "
    r"(?P<px>-?\d+), (?P<py>-?\d+), (?P<pz>-?\d+)\s*$"
)
BRUSH_RE = re.compile(
    r"^\[(?P<ts>[^\]]+)\] BRUSH (?P<click>left|right) (?P<item>\S+) at "
    r"(?P<x>-?\d+), (?P<y>-?\d+), (?P<z>-?\d+) "
    r"\| at (?P<px>-?\d+), (?P<py>-?\d+), (?P<pz>-?\d+)"
    r"(?: \| dir (?P<dir>north|south|east|west|up|down))?"
    r"\s*$"
)
COMMAND_META_RE = re.compile(
    r"^(?P<command>.*?)"
    r"(?: \| at (?P<px>-?\d+), (?P<py>-?\d+), (?P<pz>-?\d+))"
    r"(?: \| dir (?P<dir>north|south|east|west|up|down))?"
    r"(?: \| schem (?P<schem>.+?))?"
    r"(?: \| pos1 (?P<x1>-?\d+), (?P<y1>-?\d+), (?P<z1>-?\d+))?"
    r"(?: \| pos2 (?P<x2>-?\d+), (?P<y2>-?\d+), (?P<z2>-?\d+))?"
    r"\s*$"
)

WORLDEDIT_HEADS = {
    "wand",
    "set",
    "replace",
    "re",
    "rep",
    "copy",
    "paste",
    "cut",
    "undo",
    "redo",
    "pos1",
    "pos2",
    "hpos1",
    "hpos2",
    "sel",
    "desel",
    "expand",
    "contract",
    "shift",
    "outset",
    "inset",
    "move",
    "stack",
    "walls",
    "faces",
    "outline",
    "overlay",
    "naturalize",
    "smooth",
    "deform",
    "forest",
    "flora",
    "drain",
    "fixwater",
    "fixlava",
    "snow",
    "thaw",
    "green",
    "pumpkins",
    "schem",
    "schematic",
    "scheme",
    "hcyl",
    "cyl",
    "sphere",
    "hsphere",
    "pyramid",
    "hpyramid",
    "line",
    "curve",
    "brush",
    "br",
    "mask",
    "tool",
    "none",
    "chunk",
    "distr",
    "count",
    "size",
    "regen",
    "rotate",
    "flip",
    "mirror",
    "clearclipboard",
    "toggleplace",
    "unstuck",
    "load",
    "save",
    "up",
    "ascend",
    "descend",
    "ceil",
    "thru",
    "jumpto",
}


@dataclass(frozen=True)
class Pos:
    x: int
    y: int
    z: int

    def as_tuple(self) -> tuple[int, int, int]:
        return (self.x, self.y, self.z)

    def key(self) -> str:
        return f"{self.x},{self.y},{self.z}"


@dataclass
class Event:
    timestamp: datetime
    kind: str
    source_file: str
    raw: str
    player: str | None = None
    pos: Pos | None = None
    block: str | None = None
    command: str | None = None
    extra: dict = field(default_factory=dict)


def parse_log_stamp(value: str) -> tuple[datetime, int | None]:
    stamp = value.strip()
    sequence = None
    if " #" in stamp:
        stamp, raw_sequence = stamp.rsplit(" #", 1)
        sequence = int(raw_sequence)
    for fmt in TIMESTAMP_FORMATS:
        try:
            return datetime.strptime(stamp, fmt), sequence
        except ValueError:
            continue
    raise ValueError(f"Unsupported log timestamp: {value}")


def parse_timestamp(value: str) -> datetime:
    return parse_log_stamp(value)[0]


def stamp_extra(value: str) -> tuple[datetime, dict]:
    timestamp, sequence = parse_log_stamp(value)
    extra = {}
    if sequence is not None:
        extra["seq"] = sequence
    return timestamp, extra


@lru_cache(maxsize=1)
def _block_defaults() -> dict[str, dict[str, str]]:
    path = Path(__file__).with_name("block_defaults.json")
    return json.loads(path.read_text(encoding="utf-8"))


def split_block(block: str) -> tuple[str, dict[str, str]]:
    name = block
    props: dict[str, str] = {}
    if "[" in block and block.endswith("]"):
        name, raw = block.split("[", 1)
        raw = raw[:-1]
        if raw:
            for part in raw.split(","):
                if "=" not in part:
                    continue
                key, value = part.split("=", 1)
                props[key.strip()] = value.strip()
    return name, props


def normalize_block(block: str) -> str:
    block = (block or "").strip()
    if not block:
        return "minecraft:air"
    name, props = split_block(block)
    if ":" not in name:
        name = f"minecraft:{name}"
    defaults = _block_defaults().get(name.split(":", 1)[1], {})
    merged = dict(defaults)
    merged.update(props)
    if not merged:
        return name
    inner = ",".join(f"{key}={merged[key]}" for key in sorted(merged))
    return f"{name}[{inner}]"


def blocks_equal(left: str | None, right: str | None) -> bool:
    if left is None or right is None:
        return left == right
    return normalize_block(left) == normalize_block(right)


def is_air(block: str | None) -> bool:
    return bool(block) and normalize_block(block) == "minecraft:air"


def normalize_command(command: str) -> str:
    command = command.strip()
    if command.startswith("/"):
        command = command[1:]
    return command.strip()


def omg_function_name(command: str) -> str | None:
    normalized = normalize_command(command)
    if command_head(normalized) != "function":
        return None
    parts = normalized.split()
    if len(parts) < 2:
        return None
    target = parts[1]
    if target.startswith("omg:"):
        return target[4:]
    if ":" in target:
        return None
    return target


def omg_restore_commit_id(command: str) -> str | None:
    target = omg_function_name(command)
    if not target:
        return None
    commit_id = target.rsplit("_", 1)[-1]
    if re.fullmatch(r"[0-9a-f]{12}", commit_id):
        return commit_id
    return None


def parse_omg_action(command: str) -> dict | None:
    target = omg_function_name(command)
    if not target:
        return None
    if target in {"load", "load_default"} or target.startswith("apply/"):
        return {"kind": "internal"}
    if target.startswith("switch_"):
        branch = target[len("switch_") :]
        return {"kind": "switch", "branch": branch} if branch else None
    if target.startswith("merge_"):
        rest = target[len("merge_") :]
        if "_into_" in rest:
            source, dest = rest.split("_into_", 1)
            if source and dest:
                return {"kind": "merge", "branch": source, "into": dest}
            return None
        return {"kind": "merge", "branch": rest} if rest else None
    if target.startswith("rebase_"):
        rest = target[len("rebase_") :]
        if "_onto_" in rest:
            branch, onto = rest.split("_onto_", 1)
            if branch and onto:
                return {"kind": "rebase", "branch": branch, "onto": onto}
            return None
        return {"kind": "rebase", "onto": rest} if rest else None
    commit_id = omg_restore_commit_id(command)
    if commit_id:
        return {"kind": "restore", "commit_id": commit_id}
    return None


def command_head(command: str) -> str:
    command = normalize_command(command)
    if not command:
        return ""
    head = command.split()[0].lower()
    if head.startswith("/"):
        head = head[1:]
    if ":" in head:
        head = head.split(":")[-1]
    return head


def is_worldedit_command(command: str) -> bool:
    raw = command.strip()
    if raw.startswith("//"):
        return True
    head = command_head(raw)
    if head in {"fill", "setblock", "clone", "place", "structure", "function"}:
        return False
    return head in WORLDEDIT_HEADS


def is_omg_restore_function(command: str) -> bool:
    normalized = normalize_command(command)
    if command_head(normalized) != "function":
        return False
    parts = normalized.split()
    return len(parts) >= 2 and parts[1].startswith("omg:")


def parse_place_line(line: str, source_file: str, player: str | None = None) -> Event | None:
    match = PLACE_RE.match(line.strip())
    if not match:
        return None
    timestamp, extra = stamp_extra(match.group("ts"))
    if match.group("replaced"):
        extra["replaced"] = normalize_block(match.group("replaced"))
    return Event(
        timestamp=timestamp,
        kind="place",
        source_file=source_file,
        raw=line.rstrip("\n"),
        player=player,
        pos=Pos(int(match.group("x")), int(match.group("y")), int(match.group("z"))),
        block=normalize_block(match.group("block")),
        extra=extra,
    )


def parse_break_line(line: str, source_file: str, player: str | None = None) -> Event | None:
    match = BREAK_RE.match(line.strip())
    if not match:
        return None
    timestamp, extra = stamp_extra(match.group("ts"))
    if match.group("replaced"):
        extra["replaced"] = normalize_block(match.group("replaced"))
    return Event(
        timestamp=timestamp,
        kind="break",
        source_file=source_file,
        raw=line.rstrip("\n"),
        player=player,
        pos=Pos(int(match.group("x")), int(match.group("y")), int(match.group("z"))),
        block=normalize_block(match.group("block")),
        extra=extra,
    )


def split_command_metadata(command: str) -> tuple[str, dict]:
    match = COMMAND_META_RE.match(command.strip())
    if not match or match.group("px") is None:
        return command.strip(), {}
    extra = {
        "player_pos": [
            int(match.group("px")),
            int(match.group("py")),
            int(match.group("pz")),
        ]
    }
    if match.group("dir"):
        extra["dir"] = match.group("dir")
    if match.group("schem"):
        extra["schematic"] = match.group("schem").strip()
    if match.group("x1") is not None:
        extra["pos1"] = [int(match.group("x1")), int(match.group("y1")), int(match.group("z1"))]
    if match.group("x2") is not None:
        extra["pos2"] = [int(match.group("x2")), int(match.group("y2")), int(match.group("z2"))]
    return match.group("command").strip(), extra


def split_args(text: str) -> list[str]:
    args: list[str] = []
    buf: list[str] = []
    square = 0
    curly = 0
    quote = ""
    escaped = False
    for char in text:
        if quote:
            buf.append(char)
            if escaped:
                escaped = False
            elif char == "\\":
                escaped = True
            elif char == quote:
                quote = ""
            continue
        if char in {'"', "'"}:
            quote = char
            buf.append(char)
            continue
        if char == "[":
            square += 1
            buf.append(char)
            continue
        if char == "]":
            square = max(square - 1, 0)
            buf.append(char)
            continue
        if char == "{":
            curly += 1
            buf.append(char)
            continue
        if char == "}":
            curly = max(curly - 1, 0)
            buf.append(char)
            continue
        if char.isspace() and square == 0 and curly == 0:
            if buf:
                args.append("".join(buf))
                buf = []
            continue
        buf.append(char)
    if buf:
        args.append("".join(buf))
    return args


def parse_coord(token: str, origin: int | None) -> int | None:
    match = COORD_RE.match(token)
    if not match:
        return None
    if match.group("rel"):
        if origin is None:
            return None
        delta = int(match.group("num") or 0)
        return origin + delta
    if match.group("num") is None:
        return None
    return int(match.group("num"))


def parse_pos(parts: list[str], index: int, origin: list[int | None]) -> tuple[tuple[int, int, int] | None, int]:
    if index + 2 >= len(parts):
        return None, index
    coords = [
        parse_coord(parts[index], origin[0]),
        parse_coord(parts[index + 1], origin[1]),
        parse_coord(parts[index + 2], origin[2]),
    ]
    if any(value is None for value in coords):
        return None, index
    return (coords[0], coords[1], coords[2]), index + 3


def command_origin(player_pos: list[int] | None) -> list[int | None]:
    return list(player_pos) if player_pos else [None, None, None]


def parse_fill_command(normalized: str, player_pos: list[int] | None) -> dict | None:
    parts = split_args(normalized)
    if len(parts) < 8 or parts[0].lower() != "fill":
        return None
    origin = command_origin(player_pos)
    start, index = parse_pos(parts, 1, origin)
    end, index = parse_pos(parts, index, origin)
    if start is None or end is None or index >= len(parts):
        return None
    block = parts[index]
    mode = "replace"
    filter_block = None
    rest = parts[index + 1 :]
    if rest:
        mode = rest[0].lower()
        if mode not in FILL_MODES:
            return None
        if mode == "replace" and len(rest) >= 2:
            filter_block = rest[1]
        elif len(rest) > 1:
            return None
    return {
        "x1": start[0],
        "y1": start[1],
        "z1": start[2],
        "x2": end[0],
        "y2": end[1],
        "z2": end[2],
        "block": normalize_block(block),
        "mode": "replace" if mode in {"strict", "destroy"} else mode,
        "filter": filter_block,
    }


def parse_setblock_command(normalized: str, player_pos: list[int] | None) -> dict | None:
    parts = split_args(normalized)
    if len(parts) < 5 or parts[0].lower() != "setblock":
        return None
    pos, index = parse_pos(parts, 1, command_origin(player_pos))
    if pos is None or index >= len(parts):
        return None
    mode = "replace"
    rest = parts[index + 1 :]
    if rest:
        if len(rest) != 1 or rest[0].lower() not in SETBLOCK_MODES:
            return None
        mode = rest[0].lower()
    return {
        "x": pos[0],
        "y": pos[1],
        "z": pos[2],
        "block": normalize_block(parts[index]),
        "mode": "replace" if mode in {"strict", "destroy"} else mode,
    }


def parse_clone_command(normalized: str, player_pos: list[int] | None) -> dict | None:
    parts = split_args(normalized)
    if not parts or parts[0].lower() != "clone":
        return None
    origin = command_origin(player_pos)
    index = 1
    source_dimension = None
    target_dimension = None
    if index < len(parts) and parts[index].lower() == "from":
        if index + 1 >= len(parts):
            return None
        source_dimension = parts[index + 1]
        index += 2
    begin, index = parse_pos(parts, index, origin)
    end, index = parse_pos(parts, index, origin)
    if begin is None or end is None:
        return None
    if index < len(parts) and parts[index].lower() == "to":
        if index + 1 >= len(parts):
            return None
        target_dimension = parts[index + 1]
        index += 2
    dest, index = parse_pos(parts, index, origin)
    if dest is None:
        return None
    mask = "replace"
    clone_mode = "normal"
    filter_block = None
    rest = [item.lower() if item.lower() in CLONE_MASKS | CLONE_MODES | {"strict"} else item for item in parts[index:]]
    cursor = 0
    if cursor < len(rest) and rest[cursor] == "strict":
        cursor += 1
    if cursor < len(rest) and rest[cursor] in {"replace", "masked"}:
        mask = rest[cursor]
        cursor += 1
    elif cursor < len(rest) and rest[cursor] == "filtered":
        if cursor + 1 >= len(rest):
            return None
        mask = "filtered"
        filter_block = rest[cursor + 1]
        cursor += 2
    if cursor < len(rest) and rest[cursor] in CLONE_MODES:
        clone_mode = rest[cursor]
        cursor += 1
    if cursor != len(rest):
        return None
    return {
        "x1": begin[0],
        "y1": begin[1],
        "z1": begin[2],
        "x2": end[0],
        "y2": end[1],
        "z2": end[2],
        "dx": dest[0],
        "dy": dest[1],
        "dz": dest[2],
        "mask": mask,
        "mode": clone_mode,
        "filter": filter_block,
        "source_dimension": source_dimension,
        "target_dimension": target_dimension,
    }


def parse_place_command(normalized: str, player_pos: list[int] | None) -> dict | None:
    parts = split_args(normalized)
    if len(parts) < 3 or parts[0].lower() != "place":
        return None
    kind = parts[1].lower()
    if kind not in PLACE_KINDS:
        return None
    origin = command_origin(player_pos)
    extra = {"place_kind": kind, "target": parts[2]}
    if kind == "jigsaw":
        if len(parts) < 5:
            return None
        extra["jigsaw_target"] = parts[3]
        extra["max_depth"] = parts[4]
        pos_index = 5
    else:
        pos_index = 3
    if pos_index < len(parts) and parse_coord(parts[pos_index], origin[0]) is not None:
        pos, next_index = parse_pos(parts, pos_index, origin)
        if pos is None:
            return None
        extra["x"], extra["y"], extra["z"] = pos
        extra["rest"] = parts[next_index:]
    elif player_pos:
        extra["x"], extra["y"], extra["z"] = player_pos
        extra["rest"] = parts[pos_index:]
    else:
        extra["rest"] = parts[pos_index:]
    return extra


def parse_structure_command(normalized: str, player_pos: list[int] | None) -> dict | None:
    parts = split_args(normalized)
    if len(parts) < 2 or parts[0].lower() != "structure":
        return None
    action = parts[1].lower()
    extra = {"action": action, "target": parts[2] if len(parts) > 2 else ""}
    if action == "load" and len(parts) >= 6:
        pos, _index = parse_pos(parts, 3, command_origin(player_pos))
        if pos is None:
            return None
        extra["x"], extra["y"], extra["z"] = pos
    elif action == "save" and len(parts) >= 9:
        begin, index = parse_pos(parts, 3, command_origin(player_pos))
        end, _index = parse_pos(parts, index, command_origin(player_pos))
        if begin is None or end is None:
            return None
        extra["begin"] = list(begin)
        extra["end"] = list(end)
    elif action not in {"save", "load", "delete"}:
        return None
    return extra


def parse_brush_line(line: str, source_file: str, player: str | None = None) -> Event | None:
    match = BRUSH_RE.match(line.strip())
    if not match:
        return None
    timestamp, extra = stamp_extra(match.group("ts"))
    extra.update(
        {
            "click": match.group("click"),
            "item": match.group("item"),
            "player_pos": [
                int(match.group("px")),
                int(match.group("py")),
                int(match.group("pz")),
            ],
        }
    )
    if match.group("dir"):
        extra["dir"] = match.group("dir")
    return Event(
        timestamp=timestamp,
        kind="worldedit_brush",
        source_file=source_file,
        raw=line.rstrip("\n"),
        player=player,
        pos=Pos(int(match.group("x")), int(match.group("y")), int(match.group("z"))),
        extra=extra,
    )


def parse_select_line(line: str, source_file: str, player: str | None = None) -> Event | None:
    match = SELECT_RE.match(line.strip())
    if not match:
        return None
    timestamp, extra = stamp_extra(match.group("ts"))
    extra.update(
        {
            "which": match.group("which"),
            "item": match.group("item"),
            "player_pos": [
                int(match.group("px")),
                int(match.group("py")),
                int(match.group("pz")),
            ],
        }
    )
    return Event(
        timestamp=timestamp,
        kind="worldedit_select",
        source_file=source_file,
        raw=line.rstrip("\n"),
        player=player,
        pos=Pos(int(match.group("x")), int(match.group("y")), int(match.group("z"))),
        extra=extra,
    )


def parse_command_line(line: str, source_file: str, player: str | None = None) -> Event | None:
    selected = parse_select_line(line, source_file, player)
    if selected:
        return selected
    brushed = parse_brush_line(line, source_file, player)
    if brushed:
        return brushed
    match = COMMAND_RE.match(line.strip())
    if not match:
        return None
    command, metadata = split_command_metadata(match.group("command").strip())
    normalized = normalize_command(command)
    timestamp, extra = stamp_extra(match.group("ts"))
    extra.update(metadata)
    event = Event(
        timestamp=timestamp,
        kind="command",
        source_file=source_file,
        raw=line.rstrip("\n"),
        player=player,
        command=command,
        extra=extra,
    )
    if is_worldedit_command(command):
        event.kind = "worldedit"
        return event

    fill = parse_fill_command(normalized, extra.get("player_pos"))
    if fill:
        return _edit_event(event, "fill", fill, block=fill.pop("block"))

    setblock = parse_setblock_command(normalized, extra.get("player_pos"))
    if setblock:
        event.pos = Pos(setblock.pop("x"), setblock.pop("y"), setblock.pop("z"))
        return _edit_event(event, "setblock", setblock, block=setblock.pop("block"))

    clone = parse_clone_command(normalized, extra.get("player_pos"))
    if clone:
        return _edit_event(event, "clone", clone)

    placed = parse_place_command(normalized, extra.get("player_pos"))
    if placed:
        return _edit_event(event, "place_structure", placed)

    structure = parse_structure_command(normalized, extra.get("player_pos"))
    if structure:
        return _edit_event(event, "place_structure", structure)

    head = command_head(normalized)
    if head in EDIT_COMMAND_HEADS:
        event.kind = "unsupported"
        event.extra["reason"] = f"incomplete or unsupported {head} command"
        return event
    if command_head(normalized) == "function":
        event.kind = "function"
        parts = normalized.split()
        event.extra["function"] = parts[1] if len(parts) > 1 else ""
        return event

    event.kind = "ignored_command"
    return event


def _edit_event(event: Event, kind: str, parsed: dict, block: str | None = None) -> Event:
    sequence = event.extra.get("seq")
    player_pos = event.extra.get("player_pos")
    event.kind = kind
    event.block = block
    event.extra = dict(parsed)
    if sequence is not None:
        event.extra["seq"] = sequence
    if player_pos is not None:
        event.extra["player_pos"] = player_pos
    return event


def parse_line(kind_hint: str, line: str, source_file: str, player: str | None = None) -> Event | None:
    stripped = line.strip()
    if not stripped:
        return None
    if kind_hint == "place":
        return parse_place_line(stripped, source_file, player)
    if kind_hint == "break":
        return parse_break_line(stripped, source_file, player)
    if kind_hint == "command":
        return parse_command_line(stripped, source_file, player)
    return (
        parse_place_line(stripped, source_file, player)
        or parse_break_line(stripped, source_file, player)
        or parse_brush_line(stripped, source_file, player)
        or parse_command_line(stripped, source_file, player)
    )


def iter_positions(x1: int, y1: int, z1: int, x2: int, y2: int, z2: int) -> Iterable[Pos]:
    min_x, max_x = sorted((x1, x2))
    min_y, max_y = sorted((y1, y2))
    min_z, max_z = sorted((z1, z2))
    for x in range(min_x, max_x + 1):
        for y in range(min_y, max_y + 1):
            for z in range(min_z, max_z + 1):
                yield Pos(x, y, z)


def fill_volume(extra: dict) -> int:
    return (
        (abs(extra["x2"] - extra["x1"]) + 1)
        * (abs(extra["y2"] - extra["y1"]) + 1)
        * (abs(extra["z2"] - extra["z1"]) + 1)
    )


def fill_filter_matches(current: str, filter_block: str) -> bool:
    current = normalize_block(current)
    wanted_name, wanted_props = split_block(filter_block.strip())
    if ":" not in wanted_name:
        wanted_name = f"minecraft:{wanted_name}"
    if wanted_props:
        return current == normalize_block(filter_block)
    return current.split("[", 1)[0] == wanted_name


def is_fill_shell(pos: Pos, extra: dict, mode: str) -> bool:
    min_x, max_x = sorted((extra["x1"], extra["x2"]))
    min_y, max_y = sorted((extra["y1"], extra["y2"]))
    min_z, max_z = sorted((extra["z1"], extra["z2"]))
    on_face = (
        pos.x in {min_x, max_x}
        or pos.y in {min_y, max_y}
        or pos.z in {min_z, max_z}
    )
    if mode == "outline":
        return on_face
    if mode == "hollow":
        return on_face
    return True
