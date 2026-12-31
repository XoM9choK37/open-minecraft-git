"""WorldEdit selection, clipboard, and basic edit expansion."""

from __future__ import annotations

import math
from typing import Iterable

from omg.parser import Pos, normalize_block, normalize_command, split_args


AIR = "minecraft:air"
WORLD_MIN_Y = -64
WORLD_MAX_Y = 319
MAX_WE_VOLUME = 32768

CARDINAL = {
    "north": (0, 0, -1),
    "n": (0, 0, -1),
    "south": (0, 0, 1),
    "s": (0, 0, 1),
    "west": (-1, 0, 0),
    "w": (-1, 0, 0),
    "east": (1, 0, 0),
    "e": (1, 0, 0),
    "up": (0, 1, 0),
    "u": (0, 1, 0),
    "down": (0, -1, 0),
    "d": (0, -1, 0),
}
LEFT_OF = {"north": "west", "west": "south", "south": "east", "east": "north"}
RIGHT_OF = {"north": "east", "east": "south", "south": "west", "west": "north"}
OPPOSITE = {"north": "south", "south": "north", "west": "east", "east": "west", "up": "down", "down": "up"}
ALIASES = {
    "re": "replace",
    "rep": "replace",
    "outline": "faces",
    "mirror": "flip",
    "/set": "set",
}
SELECTION_OPS = {
    "wand",
    "pos1",
    "pos2",
    "hpos1",
    "hpos2",
    "expand",
    "contract",
    "shift",
    "outset",
    "inset",
    "desel",
    "sel",
    "toggleplace",
}
EDIT_OPS = {
    "set",
    "replace",
    "walls",
    "faces",
    "copy",
    "cut",
    "paste",
    "rotate",
    "flip",
    "stack",
    "move",
    "undo",
    "redo",
    "cyl",
    "hcyl",
    "sphere",
    "hsphere",
    "pyramid",
    "hpyramid",
}
NAV_OPS = {"thru", "unstuck", "up", "ascend", "descend", "ceil", "jumpto"}


def player_key(player: str | None) -> str:
    return player or "local"


def parse_worldedit_command(command: str) -> dict:
    raw = normalize_command(command)
    while raw.startswith("/"):
        raw = raw[1:]
    parts = split_args(raw)
    if not parts:
        return {"op": ""}
    flags, tokens = split_flags(parts[1:])
    op = ALIASES.get(parts[0].lower(), parts[0].lower())
    return {"op": op, "flags": flags, "args": tokens}


def split_flags(tokens: list[str]) -> tuple[set[str], list[str]]:
    flags: set[str] = set()
    args: list[str] = []
    for token in tokens:
        if len(token) >= 2 and token[0] == "-" and token[1:].isalpha():
            flags.update(token[1:].lower())
            continue
        args.append(token)
    return flags, args


def parse_simple_block(token: str | None) -> str | None:
    if not token:
        return None
    if any(marker in token for marker in (",", "%", "*", "#")):
        return None
    if token in {"0", "air", "minecraft:air"}:
        return AIR
    return normalize_block(token)


def parse_coord_token(token: str, origin: int | None) -> int | None:
    if token.startswith("^"):
        return None
    if token.startswith("~"):
        if origin is None:
            return None
        rest = token[1:]
        return origin + (int(rest) if rest else 0)
    try:
        return int(token)
    except ValueError:
        return None


def parse_position(tokens: list[str], player_pos: list[int] | None) -> list[int] | None:
    if len(tokens) < 3:
        return list(player_pos) if player_pos else None
    origin = player_pos or [None, None, None]
    coords = [
        parse_coord_token(tokens[0], origin[0]),
        parse_coord_token(tokens[1], origin[1]),
        parse_coord_token(tokens[2], origin[2]),
    ]
    if any(value is None for value in coords):
        return None
    return [coords[0], coords[1], coords[2]]


def resolve_directions(token: str | None, facing: str | None) -> list[tuple[int, int, int]] | None:
    if not token:
        if facing in CARDINAL:
            return [CARDINAL[facing]]
        return None
    directions = []
    for part in token.split(","):
        name = part.strip().lower()
        if name in {"me", "forward", "f", "aim"}:
            if facing not in CARDINAL:
                return None
            name = facing
        elif name in {"back", "b"}:
            if facing not in OPPOSITE:
                return None
            name = OPPOSITE[facing]
        elif name in {"left", "l"}:
            if facing not in LEFT_OF:
                return None
            name = LEFT_OF[facing]
        elif name in {"right", "r"}:
            if facing not in RIGHT_OF:
                return None
            name = RIGHT_OF[facing]
        if name not in CARDINAL:
            return None
        directions.append(CARDINAL[name])
    return directions


def cuboid_bounds(pos1: list[int], pos2: list[int]) -> tuple[list[int], list[int]]:
    return (
        [min(pos1[0], pos2[0]), min(pos1[1], pos2[1]), min(pos1[2], pos2[2])],
        [max(pos1[0], pos2[0]), max(pos1[1], pos2[1]), max(pos1[2], pos2[2])],
    )


def cuboid_volume(pos1: list[int], pos2: list[int]) -> int:
    minimum, maximum = cuboid_bounds(pos1, pos2)
    return (maximum[0] - minimum[0] + 1) * (maximum[1] - minimum[1] + 1) * (maximum[2] - minimum[2] + 1)


def iter_cuboid(pos1: list[int], pos2: list[int]) -> Iterable[Pos]:
    minimum, maximum = cuboid_bounds(pos1, pos2)
    for x in range(minimum[0], maximum[0] + 1):
        for y in range(minimum[1], maximum[1] + 1):
            for z in range(minimum[2], maximum[2] + 1):
                yield Pos(x, y, z)


def is_wall(pos: Pos, pos1: list[int], pos2: list[int]) -> bool:
    minimum, maximum = cuboid_bounds(pos1, pos2)
    return pos.x in {minimum[0], maximum[0]} or pos.z in {minimum[2], maximum[2]}


def is_face(pos: Pos, pos1: list[int], pos2: list[int]) -> bool:
    minimum, maximum = cuboid_bounds(pos1, pos2)
    return (
        pos.x in {minimum[0], maximum[0]}
        or pos.y in {minimum[1], maximum[1]}
        or pos.z in {minimum[2], maximum[2]}
    )


def expand_selection(pos1: list[int], pos2: list[int], change: tuple[int, int, int]) -> tuple[list[int], list[int]]:
    first = list(pos1)
    second = list(pos2)
    for axis, delta in enumerate(change):
        if delta == 0:
            continue
        if delta > 0:
            if max(first[axis], second[axis]) == first[axis]:
                first[axis] += delta
            else:
                second[axis] += delta
        else:
            if min(first[axis], second[axis]) == first[axis]:
                first[axis] += delta
            else:
                second[axis] += delta
    first[1] = min(max(first[1], WORLD_MIN_Y), WORLD_MAX_Y)
    second[1] = min(max(second[1], WORLD_MIN_Y), WORLD_MAX_Y)
    return first, second


def contract_selection(pos1: list[int], pos2: list[int], change: tuple[int, int, int]) -> tuple[list[int], list[int]]:
    first = list(pos1)
    second = list(pos2)
    for axis, delta in enumerate(change):
        if delta == 0:
            continue
        if delta < 0:
            if max(first[axis], second[axis]) == first[axis]:
                first[axis] += delta
            else:
                second[axis] += delta
        else:
            if min(first[axis], second[axis]) == first[axis]:
                first[axis] += delta
            else:
                second[axis] += delta
    return first, second


def shift_selection(pos1: list[int], pos2: list[int], change: tuple[int, int, int]) -> tuple[list[int], list[int]]:
    return (
        [pos1[0] + change[0], pos1[1] + change[1], pos1[2] + change[2]],
        [pos2[0] + change[0], pos2[1] + change[1], pos2[2] + change[2]],
    )


def expand_vert(pos1: list[int], pos2: list[int]) -> tuple[list[int], list[int]]:
    first = list(pos1)
    second = list(pos2)
    if first[1] <= second[1]:
        first[1] = WORLD_MIN_Y
        second[1] = WORLD_MAX_Y
    else:
        first[1] = WORLD_MAX_Y
        second[1] = WORLD_MIN_Y
    return first, second


def offset_scale(pos1: list[int], pos2: list[int], direction: tuple[int, int, int]) -> int:
    minimum, maximum = cuboid_bounds(pos1, pos2)
    size = [
        maximum[0] - minimum[0] + 1,
        maximum[1] - minimum[1] + 1,
        maximum[2] - minimum[2] + 1,
    ]
    return abs(direction[0]) * size[0] + abs(direction[1]) * size[1] + abs(direction[2]) * size[2]


def cylinder_positions(origin: list[int], radius_x: float, radius_z: float, height: int, filled: bool) -> list[Pos]:
    radius_x = max(1.0, radius_x) + 0.5
    radius_z = max(1.0, radius_z) + 0.5
    if height == 0:
        return []
    x0, y0, z0 = origin
    if height < 0:
        height = -height
        y0 -= height
    inv_x = 1 / radius_x
    inv_z = 1 / radius_z
    positions: list[Pos] = []
    next_xn = 0.0
    for x in range(0, math.ceil(radius_x) + 1):
        xn = next_xn
        next_xn = (x + 1) * inv_x
        next_zn = 0.0
        stop_x = False
        for z in range(0, math.ceil(radius_z) + 1):
            zn = next_zn
            next_zn = (z + 1) * inv_z
            if xn * xn + zn * zn > 1:
                if z == 0:
                    stop_x = True
                break
            if not filled and (next_xn * next_xn + zn * zn) <= 1 and (xn * xn + next_zn * next_zn) <= 1:
                continue
            for y in range(height):
                positions.extend(
                    [
                        Pos(x0 + x, y0 + y, z0 + z),
                        Pos(x0 - x, y0 + y, z0 + z),
                        Pos(x0 + x, y0 + y, z0 - z),
                        Pos(x0 - x, y0 + y, z0 - z),
                    ]
                )
        if stop_x:
            break
    return unique_positions(positions)


def sphere_positions(
    origin: list[int],
    radius_x: float,
    radius_y: float,
    radius_z: float,
    filled: bool,
) -> list[Pos]:
    radius_x = max(0.0, radius_x) + 0.5
    radius_y = max(0.0, radius_y) + 0.5
    radius_z = max(0.0, radius_z) + 0.5
    inv_x = 1 / radius_x
    inv_y = 1 / radius_y
    inv_z = 1 / radius_z
    x0, y0, z0 = origin
    positions: list[Pos] = []
    next_xn = 0.0
    for x in range(0, math.ceil(radius_x) + 1):
        xn = next_xn
        next_xn = (x + 1) * inv_x
        next_yn = 0.0
        stop_x = False
        for y in range(0, math.ceil(radius_y) + 1):
            yn = next_yn
            next_yn = (y + 1) * inv_y
            next_zn = 0.0
            stop_y = False
            for z in range(0, math.ceil(radius_z) + 1):
                zn = next_zn
                next_zn = (z + 1) * inv_z
                if xn * xn + yn * yn + zn * zn > 1:
                    if z == 0:
                        if y == 0:
                            stop_x = True
                        stop_y = True
                    break
                if not filled and (
                    next_xn * next_xn + yn * yn + zn * zn <= 1
                    and xn * xn + next_yn * next_yn + zn * zn <= 1
                    and xn * xn + yn * yn + next_zn * next_zn <= 1
                ):
                    continue
                positions.extend(
                    [
                        Pos(x0 + x, y0 + y, z0 + z),
                        Pos(x0 - x, y0 + y, z0 + z),
                        Pos(x0 + x, y0 - y, z0 + z),
                        Pos(x0 + x, y0 + y, z0 - z),
                        Pos(x0 - x, y0 - y, z0 + z),
                        Pos(x0 + x, y0 - y, z0 - z),
                        Pos(x0 - x, y0 + y, z0 - z),
                        Pos(x0 - x, y0 - y, z0 - z),
                    ]
                )
            if stop_y:
                break
        if stop_x:
            break
    return unique_positions(positions)


def pyramid_positions(origin: list[int], size: int, filled: bool) -> list[Pos]:
    height = size
    positions: list[Pos] = []
    x0, y0, z0 = origin
    for y in range(height + 1):
        size -= 1
        for x in range(size + 1):
            for z in range(size + 1):
                if (filled and z <= size and x <= size) or z == size or x == size:
                    positions.extend(
                        [
                            Pos(x0 + x, y0 + y, z0 + z),
                            Pos(x0 - x, y0 + y, z0 + z),
                            Pos(x0 + x, y0 + y, z0 - z),
                            Pos(x0 - x, y0 + y, z0 - z),
                        ]
                    )
    return unique_positions(positions)


def unique_positions(positions: list[Pos]) -> list[Pos]:
    seen = set()
    unique = []
    for pos in positions:
        key = pos.key()
        if key in seen:
            continue
        seen.add(key)
        unique.append(pos)
    return unique


def rotate_offset(dx: int, dy: int, dz: int, axis: str, degrees: int) -> tuple[int, int, int]:
    turns = (degrees // 90) % 4
    for _ in range(turns):
        if axis == "y":
            dx, dz = -dz, dx
        elif axis == "x":
            dy, dz = -dz, dy
        else:
            dx, dy = -dy, dx
    return dx, dy, dz


def flip_offset(dx: int, dy: int, dz: int, direction: tuple[int, int, int]) -> tuple[int, int, int]:
    if direction[0]:
        dx = -dx
    if direction[1]:
        dy = -dy
    if direction[2]:
        dz = -dz
    return dx, dy, dz


def parse_radii(token: str, count: int) -> list[float] | None:
    parts = token.split(",")
    try:
        values = [float(part) for part in parts]
    except ValueError:
        return None
    if len(values) == 1 and count > 1:
        return values * count
    if len(values) != count:
        return None
    return values
