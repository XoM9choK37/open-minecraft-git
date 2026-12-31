"""In-memory world delta reconstructed from Activity Logger events."""

from __future__ import annotations

from copy import deepcopy
from dataclasses import dataclass, field

from omg.parser import (
    Event,
    Pos,
    blocks_equal,
    fill_filter_matches,
    fill_volume,
    is_air,
    is_fill_shell,
    iter_positions,
    normalize_block,
)
from omg.worldedit import (
    EDIT_OPS,
    MAX_WE_VOLUME,
    NAV_OPS,
    SELECTION_OPS,
    contract_selection,
    cuboid_volume,
    cylinder_positions,
    expand_selection,
    expand_vert,
    flip_offset,
    is_face,
    is_wall,
    iter_cuboid,
    offset_scale,
    parse_position,
    parse_radii,
    parse_simple_block,
    parse_worldedit_command,
    player_key,
    pyramid_positions,
    resolve_directions,
    rotate_offset,
    shift_selection,
    sphere_positions,
)


AIR = "minecraft:air"
MAX_FILL_VOLUME = 32768


def pos_from_key(key: str) -> Pos:
    x, y, z = (int(part) for part in key.split(","))
    return Pos(x, y, z)


@dataclass
class ApplyResult:
    writes: int = 0
    skipped: int = 0
    warnings: list[str] = field(default_factory=list)


class WorldState:
    def __init__(self) -> None:
        self.origin_old: dict[str, str] = {}
        self.current: dict[str, str] = {}
        self.head: dict[str, str] = {}
        self.warnings: list[str] = []
        self.unsupported: list[dict] = []
        self.recent_command_writes: list[tuple[str, str, str]] = []
        self.we_sessions: dict[str, dict] = {}

    def to_dict(self) -> dict:
        return {
            "origin_old": self.origin_old,
            "current": self.current,
            "head": self.head,
            "warnings": self.warnings[-200:],
            "unsupported": self.unsupported[-200:],
            "we_sessions": self.we_sessions,
        }

    @classmethod
    def from_dict(cls, data: dict | None) -> "WorldState":
        state = cls()
        if not data:
            return state
        state.origin_old = {
            key: normalize_block(value) for key, value in dict(data.get("origin_old") or {}).items()
        }
        state.current = {
            key: normalize_block(value) for key, value in dict(data.get("current") or {}).items()
        }
        state.head = {
            key: normalize_block(value) for key, value in dict(data.get("head") or {}).items()
        }
        state.warnings = list(data.get("warnings") or [])
        state.unsupported = list(data.get("unsupported") or [])
        state.we_sessions = dict(data.get("we_sessions") or {})
        return state

    def known_block(self, pos: Pos) -> str | None:
        return self.current.get(pos.key())

    def block_or_air(self, pos: Pos) -> str:
        return self.current.get(pos.key(), AIR)

    def remember_origin(self, pos: Pos, old_block: str) -> None:
        key = pos.key()
        if key not in self.origin_old:
            self.origin_old[key] = normalize_block(old_block)

    def write(
        self,
        pos: Pos,
        new_block: str,
        guessed_old: str,
        remember_guessed_origin: bool = True,
    ) -> bool:
        key = pos.key()
        new_block = normalize_block(new_block)
        guessed_old = normalize_block(guessed_old)
        current = self.current.get(key)
        if current is None:
            if remember_guessed_origin:
                self.remember_origin(pos, guessed_old)
            current = guessed_old
        if blocks_equal(current, new_block):
            self.current[key] = new_block
            return False
        self.current[key] = new_block
        return True

    def remember_replaced_origin(self, pos: Pos, replaced: str) -> None:
        """Keep the first known block at a coordinate as its rollback origin.

        A later placement must not replace that origin with air. Breaking a
        natural block and putting the same block back would otherwise make
        earlier commits punch a hole in the terrain.
        """
        key = pos.key()
        if key in self.head:
            return
        self.origin_old.setdefault(key, normalize_block(replaced))

    def apply_event(self, event: Event) -> ApplyResult:
        result = ApplyResult()
        if event.kind == "place":
            assert event.pos is not None and event.block is not None
            replaced = event.extra.get("replaced")
            if replaced:
                self.remember_replaced_origin(event.pos, replaced)
            if self._is_duplicate_command_write(event):
                result.skipped += 1
                return result
            guessed_old = replaced or self.known_block(event.pos) or AIR
            if self.write(event.pos, event.block, guessed_old):
                result.writes += 1
            else:
                result.skipped += 1
            return result

        if event.kind == "break":
            assert event.pos is not None and event.block is not None
            replaced = event.extra.get("replaced") or AIR
            if event.pos.key() not in self.head and event.extra.get("replaced"):
                self.origin_old.setdefault(event.pos.key(), event.block)
            if self._is_duplicate_command_write(event, AIR):
                result.skipped += 1
                return result
            guessed_old = self.known_block(event.pos) or event.block
            if self.write(event.pos, replaced, guessed_old):
                result.writes += 1
            else:
                result.skipped += 1
            return result

        if event.kind == "setblock":
            assert event.pos is not None and event.block is not None
            mode = event.extra.get("mode", "replace")
            known = self.known_block(event.pos)
            if known is None or (mode == "keep" and not is_air(known)):
                result.skipped += 1
                return result
            wrote = self.write(
                event.pos,
                event.block,
                known,
                remember_guessed_origin=True,
            )
            self._remember_command_write(event, event.pos, normalize_block(event.block))
            if wrote:
                result.writes += 1
            else:
                result.skipped += 1
            return result

        if event.kind == "fill":
            return self._apply_fill(event)

        if event.kind == "clone":
            return self._apply_clone(event)

        if event.kind == "place_structure":
            result.skipped += 1
            return result

        if event.kind == "function":
            result.skipped += 1
            return result

        if event.kind == "worldedit_select":
            return self._apply_worldedit_select(event)

        if event.kind == "worldedit_brush":
            return self._apply_worldedit_brush(event)

        if event.kind == "worldedit":
            return self._apply_worldedit(event)

        if event.kind == "unsupported":
            result.skipped += 1
            return result

        result.skipped += 1
        return result

    def _apply_fill(self, event: Event) -> ApplyResult:
        result = ApplyResult()
        extra = event.extra
        volume = fill_volume(extra)
        if volume > MAX_FILL_VOLUME:
            warning = f"{event.raw} [fill volume {volume} exceeds {MAX_FILL_VOLUME}]"
            self.warnings.append(warning)
            result.warnings.append(warning)
            result.skipped += 1
            return result

        mode = extra.get("mode", "replace")
        if mode == "strict":
            mode = "replace"
        fill_block = event.block or AIR
        filter_block = extra.get("filter")
        if filter_block:
            filter_block = normalize_block(filter_block)

        for pos in iter_positions(
            extra["x1"], extra["y1"], extra["z1"], extra["x2"], extra["y2"], extra["z2"]
        ):
            if mode in {"hollow", "outline"} and not is_fill_shell(pos, extra, mode):
                if mode == "hollow":
                    target = AIR
                else:
                    result.skipped += 1
                    continue
            else:
                target = fill_block

            known = self.known_block(pos)
            if known is None:
                result.skipped += 1
                continue
            if mode == "keep" and not is_air(known):
                result.skipped += 1
                continue
            if mode == "replace" and filter_block:
                if not fill_filter_matches(known, filter_block):
                    result.skipped += 1
                    continue

            wrote = self.write(pos, target, known, remember_guessed_origin=True)
            self._remember_command_write(event, pos, normalize_block(target))
            if wrote:
                result.writes += 1
            else:
                result.skipped += 1
        return result

    def _apply_clone(self, event: Event) -> ApplyResult:
        result = ApplyResult()
        extra = event.extra
        if clone_crosses_dimensions(extra):
            result.skipped += 1
            return result
        volume = fill_volume(extra)
        if volume > MAX_FILL_VOLUME:
            warning = f"{event.raw} [clone volume {volume} exceeds {MAX_FILL_VOLUME}]"
            self.warnings.append(warning)
            result.warnings.append(warning)
            result.skipped += 1
            return result

        sources = list(iter_positions(extra["x1"], extra["y1"], extra["z1"], extra["x2"], extra["y2"], extra["z2"]))
        min_x = min(extra["x1"], extra["x2"])
        min_y = min(extra["y1"], extra["y2"])
        min_z = min(extra["z1"], extra["z2"])
        snapshot: dict[str, str | None] = {}
        for src in sources:
            snapshot[src.key()] = self.known_block(src)

        mask = extra.get("mask", "replace")
        filter_block = extra.get("filter")
        dest_keys = set()
        for src in sources:
            dest = Pos(
                extra["dx"] + (src.x - min_x),
                extra["dy"] + (src.y - min_y),
                extra["dz"] + (src.z - min_z),
            )
            dest_keys.add(dest.key())
            block = snapshot[src.key()]
            if block is None:
                result.skipped += 1
                continue
            if mask == "masked" and is_air(block):
                result.skipped += 1
                continue
            if mask == "filtered" and filter_block and not fill_filter_matches(block, filter_block):
                result.skipped += 1
                continue
            known_dest = self.known_block(dest)
            if known_dest is None:
                result.skipped += 1
                continue
            if self.write(dest, block, known_dest, remember_guessed_origin=True):
                result.writes += 1
            else:
                result.skipped += 1
            self._remember_command_write(event, dest, normalize_block(block))

        if extra.get("mode") == "move":
            for src in sources:
                block = snapshot[src.key()]
                if block is None:
                    continue
                if mask == "masked" and is_air(block):
                    continue
                if mask == "filtered" and filter_block and not fill_filter_matches(block, filter_block):
                    continue
                if src.key() in dest_keys:
                    continue
                known_src = self.known_block(src)
                if known_src is None:
                    result.skipped += 1
                    continue
                if self.write(src, AIR, known_src):
                    result.writes += 1
                else:
                    result.skipped += 1
                self._remember_command_write(event, src, AIR)
        return result

    def _remember_command_write(self, event: Event, pos: Pos, block: str) -> None:
        stamp = event.timestamp.isoformat(sep=" ")
        self.recent_command_writes.append((stamp, pos.key(), block))
        if len(self.recent_command_writes) > 5000:
            self.recent_command_writes = self.recent_command_writes[-2500:]

    def _is_duplicate_command_write(self, event: Event, block: str | None = None) -> bool:
        wanted = block if block is not None else event.block
        if event.pos is None or wanted is None:
            return False
        stamp = event.timestamp.isoformat(sep=" ")
        key = event.pos.key()
        for write_stamp, write_key, write_block in reversed(self.recent_command_writes):
            if write_key == key and blocks_equal(write_block, wanted) and write_stamp == stamp:
                return True
            if write_stamp < stamp:
                break
        return False

    def _we_session(self, event: Event) -> dict:
        key = player_key(event.player)
        session = self.we_sessions.setdefault(
            key,
            {
                "pos1": None,
                "pos2": None,
                "complete": False,
                "place_at_pos1": False,
                "facing": None,
                "clipboard": None,
                "brush": None,
                "mask": None,
            },
        )
        if event.extra.get("dir"):
            session["facing"] = event.extra["dir"]
        if event.extra.get("player_pos"):
            session["player_pos"] = list(event.extra["player_pos"])
        if not session.get("complete") and event.extra.get("pos1") and event.extra.get("pos2"):
            session["pos1"] = list(event.extra["pos1"])
            session["pos2"] = list(event.extra["pos2"])
            session["complete"] = True
        return session

    def _apply_worldedit_select(self, event: Event) -> ApplyResult:
        result = ApplyResult()
        session = self._we_session(event)
        if event.pos is None:
            result.skipped += 1
            return result
        which = event.extra.get("which")
        if which == "pos1":
            session["pos1"] = list(event.pos.as_tuple())
        elif which == "pos2":
            session["pos2"] = list(event.pos.as_tuple())
        session["complete"] = bool(session.get("pos1") and session.get("pos2"))
        result.skipped += 1
        return result

    def _apply_worldedit_brush(self, event: Event) -> ApplyResult:
        result = ApplyResult()
        session = self._we_session(event)
        if event.extra.get("item"):
            session["brush_item"] = event.extra["item"]
        if event.pos is not None:
            session["brush_target"] = list(event.pos.as_tuple())
        result.skipped += 1
        return result

    def _apply_worldedit(self, event: Event) -> ApplyResult:
        result = ApplyResult()
        session = self._we_session(event)
        parsed = parse_worldedit_command(event.command or "")
        op = parsed.get("op") or ""
        args = parsed.get("args") or []
        flags = parsed.get("flags") or set()
        player_pos = event.extra.get("player_pos") or session.get("player_pos")
        facing = event.extra.get("dir") or session.get("facing")

        if op in {"pos1", "pos2", "hpos1", "hpos2"}:
            logged = event.extra.get("pos1" if op.endswith("pos1") else "pos2")
            chosen = list(logged) if logged else parse_position(args, player_pos)
            if chosen:
                session["pos1" if op.endswith("pos1") else "pos2"] = chosen
                session["complete"] = bool(session.get("pos1") and session.get("pos2"))
            result.skipped += 1
            return result

        if op in {"expand", "contract", "shift", "outset", "inset", "desel", "sel", "wand", "toggleplace"}:
            self._apply_worldedit_selection_op(session, op, args, flags, facing)
            result.skipped += 1
            return result

        if op in {"br", "brush"}:
            if not args or args[0].lower() in {"none", "unbind"}:
                session["brush"] = None
            else:
                session["brush"] = " ".join(args)
            result.skipped += 1
            return result

        if op == "mask":
            if not args or args[0].lower() in {"none", "clear"}:
                session["mask"] = None
            else:
                session["mask"] = " ".join(args)
            result.skipped += 1
            return result

        if op in {"schem", "schematic", "scheme"}:
            if args and args[0].lower() == "load":
                session["clipboard"] = {"complete": False, "blocks": {}, "origin": player_pos}
            result.skipped += 1
            return result

        if op == "clearclipboard":
            session["clipboard"] = None
            result.skipped += 1
            return result

        if op in NAV_OPS or op not in EDIT_OPS:
            result.skipped += 1
            return result

        if op in {"undo", "redo"}:
            result.skipped += 1
            return result

        if op in {"rotate", "flip"}:
            self._transform_clipboard(session, op, args, facing)
            result.skipped += 1
            return result

        if op == "copy":
            self._copy_selection(session)
            result.skipped += 1
            return result

        if op == "cut":
            self._copy_selection(session)
            leave = parse_simple_block(args[0]) if args else AIR
            return self._fill_selection(event, session, leave or AIR, result)

        if op == "paste":
            return self._paste_clipboard(event, session, flags, player_pos, result)

        if op in {"set", "walls", "faces", "replace"}:
            return self._apply_worldedit_region(event, session, op, args, result)

        if op in {"cyl", "hcyl", "sphere", "hsphere", "pyramid", "hpyramid"}:
            return self._apply_worldedit_shape(event, session, op, args, flags, player_pos, result)

        if op in {"stack", "move"}:
            return self._apply_worldedit_stack_or_move(event, session, op, args, flags, facing, result)

        result.skipped += 1
        return result

    def _apply_worldedit_selection_op(
        self,
        session: dict,
        op: str,
        args: list[str],
        flags: set[str],
        facing: str | None,
    ) -> None:
        if op == "wand":
            return
        if op == "toggleplace":
            session["place_at_pos1"] = not session.get("place_at_pos1")
            return
        if op == "desel" or (op == "sel" and args and args[0].lower() in {"desel", "none"}):
            session["pos1"] = None
            session["pos2"] = None
            session["complete"] = False
            return
        if op == "sel":
            session["complete"] = bool(session.get("pos1") and session.get("pos2")) and (
                not args or args[0].lower() in {"cuboid", "cube"}
            )
            return
        if not session.get("pos1") or not session.get("pos2"):
            session["complete"] = False
            return
        pos1 = list(session["pos1"])
        pos2 = list(session["pos2"])
        if op == "expand" and args and args[0].lower() == "vert":
            session["pos1"], session["pos2"] = expand_vert(pos1, pos2)
            session["complete"] = True
            return
        if op in {"outset", "inset"}:
            if not args:
                session["complete"] = False
                return
            amount = int(args[0])
            directions = []
            if "v" not in flags:
                directions.extend([(1, 0, 0), (-1, 0, 0), (0, 0, 1), (0, 0, -1)])
            if "h" not in flags:
                directions.extend([(0, 1, 0), (0, -1, 0)])
            for direction in directions:
                change = tuple(amount * axis for axis in direction)
                if op == "outset":
                    pos1, pos2 = expand_selection(pos1, pos2, change)
                else:
                    pos1, pos2 = contract_selection(pos1, pos2, change)
            session["pos1"], session["pos2"] = pos1, pos2
            session["complete"] = True
            return
        if not args:
            session["complete"] = False
            return
        try:
            amount = int(args[0])
        except ValueError:
            session["complete"] = False
            return
        reverse = 0
        direction_token = None
        if len(args) >= 2 and args[1].lstrip("-").isdigit():
            reverse = int(args[1])
            direction_token = args[2] if len(args) >= 3 else None
        elif len(args) >= 2:
            direction_token = args[1]
        directions = resolve_directions(direction_token, facing)
        if not directions:
            session["complete"] = False
            return
        for direction in directions:
            change = tuple(amount * axis for axis in direction)
            if op == "expand":
                pos1, pos2 = expand_selection(pos1, pos2, change)
                if reverse:
                    opposite = tuple(-reverse * axis for axis in direction)
                    pos1, pos2 = expand_selection(pos1, pos2, opposite)
            elif op == "contract":
                pos1, pos2 = contract_selection(pos1, pos2, change)
                if reverse:
                    opposite = tuple(-reverse * axis for axis in direction)
                    pos1, pos2 = contract_selection(pos1, pos2, opposite)
            else:
                pos1, pos2 = shift_selection(pos1, pos2, change)
        session["pos1"], session["pos2"] = pos1, pos2
        session["complete"] = True

    def _selection_ready(self, session: dict) -> bool:
        return bool(session.get("complete") and session.get("pos1") and session.get("pos2"))

    def _warn_we_volume(self, event: Event, volume: int, result: ApplyResult) -> bool:
        if volume <= MAX_WE_VOLUME:
            return False
        warning = f"{event.raw} [WorldEdit volume {volume} exceeds {MAX_WE_VOLUME}]"
        self.warnings.append(warning)
        result.warnings.append(warning)
        result.skipped += 1
        return True

    def _we_write(self, event: Event, pos: Pos, block: str, result: ApplyResult) -> None:
        known = self.known_block(pos)
        if known is None:
            result.skipped += 1
            return
        wrote = self.write(pos, block, known, remember_guessed_origin=True)
        self._remember_command_write(event, pos, normalize_block(block))
        if wrote:
            result.writes += 1
        else:
            result.skipped += 1

    def _fill_selection(self, event: Event, session: dict, block: str, result: ApplyResult) -> ApplyResult:
        if not self._selection_ready(session):
            result.skipped += 1
            return result
        pos1, pos2 = session["pos1"], session["pos2"]
        if self._warn_we_volume(event, cuboid_volume(pos1, pos2), result):
            return result
        for pos in iter_cuboid(pos1, pos2):
            self._we_write(event, pos, block, result)
        return result

    def _apply_worldedit_region(
        self,
        event: Event,
        session: dict,
        op: str,
        args: list[str],
        result: ApplyResult,
    ) -> ApplyResult:
        if not self._selection_ready(session):
            result.skipped += 1
            return result
        pos1, pos2 = session["pos1"], session["pos2"]
        if self._warn_we_volume(event, cuboid_volume(pos1, pos2), result):
            return result
        if op == "replace":
            if len(args) == 1:
                source = None
                target = parse_simple_block(args[0])
            elif len(args) >= 2:
                source = parse_simple_block(args[0])
                target = parse_simple_block(args[1])
            else:
                result.skipped += 1
                return result
            if target is None:
                result.skipped += 1
                return result
            for pos in iter_cuboid(pos1, pos2):
                known = self.known_block(pos)
                if known is None:
                    result.skipped += 1
                    continue
                if source is None:
                    if is_air(known):
                        result.skipped += 1
                        continue
                elif not fill_filter_matches(known, source):
                    result.skipped += 1
                    continue
                self._we_write(event, pos, target, result)
            return result
        target = parse_simple_block(args[0] if args else None)
        if target is None:
            result.skipped += 1
            return result
        for pos in iter_cuboid(pos1, pos2):
            if op == "walls" and not is_wall(pos, pos1, pos2):
                result.skipped += 1
                continue
            if op == "faces" and not is_face(pos, pos1, pos2):
                result.skipped += 1
                continue
            self._we_write(event, pos, target, result)
        return result

    def _placement_origin(self, session: dict, player_pos: list[int] | None) -> list[int] | None:
        if session.get("place_at_pos1") and session.get("pos1"):
            return list(session["pos1"])
        return list(player_pos) if player_pos else None

    def _apply_worldedit_shape(
        self,
        event: Event,
        session: dict,
        op: str,
        args: list[str],
        flags: set[str],
        player_pos: list[int] | None,
        result: ApplyResult,
    ) -> ApplyResult:
        origin = self._placement_origin(session, player_pos)
        if origin is None or not args:
            result.skipped += 1
            return result
        block = parse_simple_block(args[0])
        if block is None:
            result.skipped += 1
            return result
        positions: list[Pos] = []
        if op in {"cyl", "hcyl"}:
            if len(args) < 2:
                result.skipped += 1
                return result
            radii = parse_radii(args[1], 2 if "," in args[1] else 1)
            if radii is None:
                result.skipped += 1
                return result
            if len(radii) == 1:
                radii = [radii[0], radii[0]]
            height = int(args[2]) if len(args) >= 3 else 1
            filled = op == "cyl" and "h" not in flags
            positions = cylinder_positions(origin, radii[0], radii[1], height, filled)
        elif op in {"sphere", "hsphere"}:
            if len(args) < 2:
                result.skipped += 1
                return result
            radii = parse_radii(args[1], 3 if "," in args[1] else 1)
            if radii is None:
                result.skipped += 1
                return result
            if len(radii) == 1:
                radii = [radii[0], radii[0], radii[0]]
            center = list(origin)
            if "r" in flags:
                center[1] += int(radii[1])
            filled = op == "sphere" and "h" not in flags
            positions = sphere_positions(center, radii[0], radii[1], radii[2], filled)
        else:
            if len(args) < 2:
                result.skipped += 1
                return result
            filled = op == "pyramid" and "h" not in flags
            positions = pyramid_positions(origin, int(args[1]), filled)
        if self._warn_we_volume(event, len(positions), result):
            return result
        for pos in positions:
            self._we_write(event, pos, block, result)
        return result

    def _copy_selection(self, session: dict) -> None:
        if not self._selection_ready(session):
            session["clipboard"] = {"complete": False, "blocks": {}, "origin": session.get("player_pos")}
            return
        origin = self._placement_origin(session, session.get("player_pos"))
        if origin is None:
            session["clipboard"] = {"complete": False, "blocks": {}, "origin": None}
            return
        blocks = {}
        complete = True
        for pos in iter_cuboid(session["pos1"], session["pos2"]):
            known = self.known_block(pos)
            if known is None:
                complete = False
                continue
            blocks[f"{pos.x - origin[0]},{pos.y - origin[1]},{pos.z - origin[2]}"] = known
        session["clipboard"] = {"complete": complete, "blocks": blocks, "origin": origin}

    def _transform_clipboard(self, session: dict, op: str, args: list[str], facing: str | None) -> None:
        clipboard = session.get("clipboard")
        if not clipboard or not clipboard.get("blocks"):
            return
        transformed = {}
        if op == "rotate":
            try:
                angles = [int(float(args[0])) if args else 0, int(float(args[1])) if len(args) > 1 else 0, int(float(args[2])) if len(args) > 2 else 0]
            except ValueError:
                return
            for key, block in clipboard["blocks"].items():
                dx, dy, dz = (int(part) for part in key.split(","))
                dx, dy, dz = rotate_offset(dx, dy, dz, "y", angles[0])
                dx, dy, dz = rotate_offset(dx, dy, dz, "x", angles[1])
                dx, dy, dz = rotate_offset(dx, dy, dz, "z", angles[2])
                transformed[f"{dx},{dy},{dz}"] = block
        else:
            directions = resolve_directions(args[0] if args else None, facing)
            if not directions:
                clipboard["complete"] = False
                return
            direction = directions[0]
            for key, block in clipboard["blocks"].items():
                dx, dy, dz = (int(part) for part in key.split(","))
                dx, dy, dz = flip_offset(dx, dy, dz, direction)
                transformed[f"{dx},{dy},{dz}"] = block
        clipboard["blocks"] = transformed

    def _paste_clipboard(
        self,
        event: Event,
        session: dict,
        flags: set[str],
        player_pos: list[int] | None,
        result: ApplyResult,
    ) -> ApplyResult:
        clipboard = session.get("clipboard") or {}
        blocks = clipboard.get("blocks") or {}
        if not blocks:
            result.skipped += 1
            return result
        if "o" in flags:
            target = clipboard.get("origin")
        else:
            target = self._placement_origin(session, player_pos)
        if not target:
            result.skipped += 1
            return result
        if self._warn_we_volume(event, len(blocks), result):
            return result
        for key, block in blocks.items():
            dx, dy, dz = (int(part) for part in key.split(","))
            if "a" in flags and is_air(block):
                result.skipped += 1
                continue
            self._we_write(event, Pos(target[0] + dx, target[1] + dy, target[2] + dz), block, result)
        if "s" in flags and blocks:
            xs, ys, zs = [], [], []
            for key in blocks:
                dx, dy, dz = (int(part) for part in key.split(","))
                xs.append(target[0] + dx)
                ys.append(target[1] + dy)
                zs.append(target[2] + dz)
            session["pos1"] = [min(xs), min(ys), min(zs)]
            session["pos2"] = [max(xs), max(ys), max(zs)]
            session["complete"] = True
        return result

    def _apply_worldedit_stack_or_move(
        self,
        event: Event,
        session: dict,
        op: str,
        args: list[str],
        flags: set[str],
        facing: str | None,
        result: ApplyResult,
    ) -> ApplyResult:
        if not self._selection_ready(session):
            result.skipped += 1
            return result
        count = 1
        direction_token = None
        leave = AIR
        if args and args[0].lstrip("-").isdigit():
            count = int(args[0])
            rest = args[1:]
        else:
            rest = args
        if rest and rest[0].lstrip("-").isdigit() and op == "stack":
            direction_token = None
            block_distance = int(rest[0])
            rest = rest[1:]
        else:
            block_distance = None
        if rest and parse_simple_block(rest[0]) is None:
            direction_token = rest[0]
            rest = rest[1:]
        if rest:
            leave = parse_simple_block(rest[0]) or AIR
        directions = resolve_directions(direction_token, facing)
        if not directions:
            result.skipped += 1
            return result
        direction = directions[0]
        pos1, pos2 = session["pos1"], session["pos2"]
        if block_distance is not None:
            distance = block_distance
        elif op == "move":
            distance = 1
        else:
            distance = offset_scale(pos1, pos2, direction)
        snapshot = []
        for pos in iter_cuboid(pos1, pos2):
            known = self.known_block(pos)
            if known is None:
                result.skipped += 1
                return result
            snapshot.append((pos, known))
        if op == "move":
            shift = (direction[0] * distance * count, direction[1] * distance * count, direction[2] * distance * count)
            moved = []
            for pos, block in snapshot:
                if "a" in flags and is_air(block):
                    continue
                moved.append((Pos(pos.x + shift[0], pos.y + shift[1], pos.z + shift[2]), block))
            for pos, _block in snapshot:
                self._we_write(event, pos, leave, result)
            for pos, block in moved:
                self._we_write(event, pos, block, result)
            if "s" in flags:
                session["pos1"], session["pos2"] = shift_selection(pos1, pos2, shift)
            return result
        for index in range(1, count + 1):
            shift = (direction[0] * distance * index, direction[1] * distance * index, direction[2] * distance * index)
            for pos, block in snapshot:
                if "a" in flags and is_air(block):
                    continue
                self._we_write(
                    event,
                    Pos(pos.x + shift[0], pos.y + shift[1], pos.z + shift[2]),
                    block,
                    result,
                )
        if "s" in flags:
            last = (direction[0] * distance * count, direction[1] * distance * count, direction[2] * distance * count)
            session["pos1"], session["pos2"] = shift_selection(pos1, pos2, last)
        return result

    def dirty_positions(self) -> list[str]:
        keys = set(self.current) | set(self.head) | set(self.origin_old)
        dirty = []
        for key in keys:
            current = self.current.get(key, self.origin_old.get(key, AIR))
            head = self.head.get(key, self.origin_old.get(key, AIR))
            if not blocks_equal(current, head):
                dirty.append(key)
        dirty.sort()
        return dirty

    def compact(self) -> int:
        """Drop coordinates whose net change versus HEAD is empty."""
        removed = 0
        for key in list(self.current):
            origin = self.origin_old.get(key, AIR)
            head = self.head.get(key, origin)
            if blocks_equal(self.current[key], head):
                if key not in self.head and blocks_equal(self.current[key], origin):
                    del self.current[key]
                    self.origin_old.pop(key, None)
                    removed += 1
        return removed

    def snapshot_against_head(self) -> list[dict]:
        changes = []
        for key in self.dirty_positions():
            origin = self.origin_old.get(key, AIR)
            old = self.head.get(key, origin)
            new = self.current.get(key, origin)
            if blocks_equal(old, new):
                continue
            pos = pos_from_key(key)
            changes.append(
                {
                    "x": pos.x,
                    "y": pos.y,
                    "z": pos.z,
                    "old": old,
                    "new": new,
                }
            )
        return changes

    def apply_commit_changes(self, changes: list[dict], reverse: bool = False) -> None:
        for change in changes:
            pos = Pos(change["x"], change["y"], change["z"])
            key = pos.key()
            old_block = normalize_block(change["old"])
            new_block = normalize_block(change["new"])
            self.remember_origin(pos, old_block if key not in self.origin_old else self.origin_old[key])
            target = old_block if reverse else new_block
            self.current[key] = target
            self.head[key] = target

    def materialize_snapshot(self, changes_by_commit: list[list[dict]]) -> dict[str, str]:
        snapshot: dict[str, str] = {}
        origin = dict(self.origin_old)
        for changes in changes_by_commit:
            for change in changes:
                key = f"{change['x']},{change['y']},{change['z']}"
                origin.setdefault(key, normalize_block(change["old"]))
                snapshot[key] = normalize_block(change["new"])
        return snapshot

    def patch_to_snapshot(self, target: dict[str, str]) -> list[dict]:
        keys = set(self.current) | set(target) | set(self.origin_old) | set(self.head)
        patch = []
        for key in sorted(keys):
            origin = self.origin_old.get(key, AIR)
            now = self.current.get(key, origin)
            wanted = target.get(key, origin)
            if blocks_equal(now, wanted):
                continue
            pos = pos_from_key(key)
            patch.append(
                {
                    "x": pos.x,
                    "y": pos.y,
                    "z": pos.z,
                    "old": now,
                    "new": wanted,
                }
            )
        return patch

    def reset_working_to_head(self) -> None:
        self.current = deepcopy(self.head)

    def prune_status_noise(self) -> None:
        self.warnings = [warning for warning in self.warnings if is_real_warning(warning)]
        self.unsupported = []

    def mark_committed(self) -> None:
        self.head = deepcopy(self.current)
        self.compact()
        self.unsupported.clear()


def clone_crosses_dimensions(extra: dict) -> bool:
    source = extra.get("source_dimension")
    target = extra.get("target_dimension")
    if not source or not target:
        return False
    return source.split(":")[-1] != target.split(":")[-1]


def is_real_warning(warning: str) -> bool:
    ignored = (
        "[WorldEdit is not expanded in this version]",
        "[restored commit ",
        "clone is not expanded",
        "[unknown restore function]",
        "incomplete or unsupported",
        "[Branch not found:",
        "[Commit not found:",
        "Unknown schematic",
        "Schematic not found",
        "schematic not found",
    )
    return not any(token in warning for token in ignored)
