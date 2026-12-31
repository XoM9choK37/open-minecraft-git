import json
import os
import shutil
import tempfile
import unittest
from pathlib import Path

from omg.parser import normalize_block, parse_break_line, parse_command_line, parse_place_line
from omg.watcher import event_sort_key
from omg.paths import find_world_root, function_name, schematic_stem, worldedit_folder_name
from omg.repo import Repository
from omg.store import RepoError, find_repo
from omg.world import WorldState


ROOT = Path(__file__).resolve().parents[1]
SAMPLES = ROOT / "samples"
GRASS = "minecraft:grass_block[snowy=false]"
STAIRS_EAST = "minecraft:oak_stairs[facing=east,half=bottom,shape=straight,waterlogged=false]"
BIRCH = "minecraft:birch_wood[axis=y]"
STRIPPED_BIRCH = "minecraft:stripped_birch_log[axis=y]"


def seed_air(state: WorldState, x1: int, y1: int, z1: int, x2: int, y2: int, z2: int) -> None:
    for x in range(min(x1, x2), max(x1, x2) + 1):
        for y in range(min(y1, y2), max(y1, y2) + 1):
            for z in range(min(z1, z2), max(z1, z2) + 1):
                state.current[f"{x},{y},{z}"] = "minecraft:air"


class ParserTests(unittest.TestCase):
    def test_place_line(self):
        event = parse_place_line(
            "[2026-12-28 15:45:04] PLACED minecraft:grass_block at 0, -60, 3",
            "block_place.txt",
        )
        self.assertIsNotNone(event)
        self.assertEqual(event.kind, "place")
        self.assertEqual(event.pos.as_tuple(), (0, -60, 3))

    def test_place_line_keeps_previous_block_and_state(self):
        event = parse_place_line(
            "[2026-12-30 01:00:00] PLACED minecraft:oak_stairs[facing=east,half=bottom] at 4, -60, 2 replaced minecraft:grass_block",
            "block_place.txt",
        )
        self.assertIsNotNone(event)
        self.assertEqual(event.block, STAIRS_EAST)
        self.assertEqual(event.extra.get("replaced"), GRASS)
        state = WorldState()
        state.apply_event(event)
        change = state.snapshot_against_head()[0]
        self.assertEqual(change["old"], GRASS)
        self.assertEqual(change["new"], STAIRS_EAST)

    def test_incomplete_fill(self):
        event = parse_command_line("[2026-12-28 15:45:29] fill -7 -61 7", "commands.txt")
        self.assertEqual(event.kind, "unsupported")

    def test_worldedit_set(self):
        event = parse_command_line("[2026-12-28 16:10:05] /set acacia_fence", "commands.txt")
        self.assertEqual(event.kind, "worldedit")
        state = WorldState()
        result = state.apply_event(event)
        self.assertEqual(result.warnings, [])
        self.assertEqual(state.warnings, [])
        self.assertEqual(state.unsupported, [])

    def test_worldedit_list_and_vanilla_slash_commands_are_not_warnings(self):
        listed = parse_command_line(
            "[2026-12-30 15:18:33.420 #286] schem list | at -218, -59, -115",
            "commands.txt",
        )
        timed = parse_command_line("[2026-12-30 15:18:40] /time set 0", "commands.txt")
        self.assertEqual(listed.kind, "worldedit")
        self.assertEqual(timed.kind, "ignored_command")

    def test_console_fill_expands_every_block(self):
        event = parse_command_line(
            "[2026-12-30 00:14:54] fill 19 -61 10 6 -61 -3 minecraft:orange_wool",
            "console.txt",
        )
        self.assertEqual(event.kind, "fill")
        state = WorldState()
        seed_air(state, 19, -61, 10, 6, -61, -3)
        result = state.apply_event(event)
        self.assertEqual(result.writes, 14 * 1 * 14)
        self.assertEqual(state.current["19,-61,10"], "minecraft:orange_wool")
        self.assertEqual(state.current["6,-61,-3"], "minecraft:orange_wool")

    def test_fill_replace_only_changes_matching_blocks(self):
        state = WorldState()
        state.current["0,70,0"] = "minecraft:dirt"
        state.current["1,70,0"] = "minecraft:stone"
        event = parse_command_line(
            "[2026-12-30 00:14:54] fill 0 70 0 1 70 0 minecraft:orange_wool replace minecraft:dirt",
            "console.txt",
        )
        self.assertEqual(event.kind, "fill")
        self.assertEqual(event.extra["mode"], "replace")
        self.assertEqual(event.extra["filter"], "minecraft:dirt")
        state.apply_event(event)
        self.assertEqual(state.current["0,70,0"], "minecraft:orange_wool")
        self.assertEqual(state.current["1,70,0"], "minecraft:stone")

    def test_fill_keep_hollow_and_relative_coordinates(self):
        keep = parse_command_line(
            "[2026-12-30 00:15:00] fill 0 70 0 1 70 0 minecraft:oak_planks keep",
            "console.txt",
        )
        state = WorldState()
        state.current["0,70,0"] = "minecraft:stone"
        state.apply_event(keep)
        self.assertEqual(state.current["0,70,0"], "minecraft:stone")
        self.assertNotIn("1,70,0", state.current)
        state.apply_event(
            parse_place_line(
                "[2026-12-30 00:15:00.100 #2] PLACED minecraft:oak_planks at 1, 70, 0 replaced minecraft:air",
                "block_place.txt",
            )
        )
        self.assertEqual(state.current["1,70,0"], "minecraft:oak_planks")

        hollow = parse_command_line(
            "[2026-12-30 00:15:01] fill 0 70 0 2 72 2 minecraft:stone hollow",
            "console.txt",
        )
        hollow_state = WorldState()
        seed_air(hollow_state, 0, 70, 0, 2, 72, 2)
        hollow_state.apply_event(hollow)
        self.assertEqual(hollow_state.current["1,71,1"], "minecraft:air")
        self.assertEqual(hollow_state.current["0,70,0"], "minecraft:stone")

        relative = parse_command_line(
            "[2026-12-30 00:15:02.100 #4] fill ~ ~ ~ ~1 ~ ~ minecraft:birch_wood | at 10, -60, 4",
            "commands.txt",
        )
        self.assertEqual(relative.kind, "fill")
        self.assertEqual(relative.extra["x1"], 10)
        self.assertEqual(relative.extra["x2"], 11)
        self.assertEqual(relative.extra["player_pos"], [10, -60, 4])

    def test_setblock_relative_and_keep(self):
        event = parse_command_line(
            "[2026-12-30 16:00:00.100 #1] setblock ~ ~1 ~ oak_stairs[facing=east] keep | at 4, -60, 2",
            "commands.txt",
        )
        self.assertEqual(event.kind, "setblock")
        self.assertEqual(event.pos.as_tuple(), (4, -59, 2))
        self.assertEqual(event.block, STAIRS_EAST)
        state = WorldState()
        state.current["4,-59,2"] = "minecraft:stone"
        state.apply_event(event)
        self.assertEqual(state.current["4,-59,2"], "minecraft:stone")

    def test_clone_replace_masked_filtered_and_move(self):
        state = WorldState()
        state.current["0,70,0"] = "minecraft:oak_planks"
        state.current["1,70,0"] = "minecraft:air"
        clone = parse_command_line(
            "[2026-12-30 16:00:01] clone 0 70 0 1 70 0 10 70 0",
            "console.txt",
        )
        self.assertEqual(clone.kind, "clone")
        seed_air(state, 10, 70, 0, 11, 70, 0)
        state.apply_event(clone)
        self.assertEqual(state.current["10,70,0"], "minecraft:oak_planks")
        self.assertEqual(state.current["11,70,0"], "minecraft:air")

        masked_state = WorldState()
        masked_state.current["0,70,0"] = "minecraft:oak_planks"
        masked_state.current["1,70,0"] = "minecraft:air"
        masked_state.current["10,70,0"] = "minecraft:air"
        masked_state.current["11,70,0"] = "minecraft:stone"
        masked = parse_command_line(
            "[2026-12-30 16:00:02] clone 0 70 0 1 70 0 10 70 0 masked",
            "console.txt",
        )
        masked_state.apply_event(masked)
        self.assertEqual(masked_state.current["10,70,0"], "minecraft:oak_planks")
        self.assertEqual(masked_state.current["11,70,0"], "minecraft:stone")

        filtered_state = WorldState()
        filtered_state.current["0,70,0"] = "minecraft:oak_planks"
        filtered_state.current["1,70,0"] = "minecraft:stone"
        filtered_state.current["10,70,0"] = "minecraft:air"
        filtered = parse_command_line(
            "[2026-12-30 16:00:03] clone 0 70 0 1 70 0 10 70 0 filtered minecraft:oak_planks",
            "console.txt",
        )
        filtered_state.apply_event(filtered)
        self.assertEqual(filtered_state.current["10,70,0"], "minecraft:oak_planks")
        self.assertNotIn("11,70,0", filtered_state.current)

        move_state = WorldState()
        move_state.current["0,70,0"] = "minecraft:birch_wood"
        move_state.current["5,70,0"] = "minecraft:air"
        moved = parse_command_line(
            "[2026-12-30 16:00:04] clone 0 70 0 0 70 0 5 70 0 replace move",
            "console.txt",
        )
        move_state.apply_event(moved)
        self.assertEqual(move_state.current["5,70,0"], BIRCH)
        self.assertEqual(move_state.current["0,70,0"], "minecraft:air")

    def test_place_and_structure_commands_are_tracked_from_block_logs(self):
        placed = parse_command_line(
            "[2026-12-30 16:00:05.100 #8] place template minecraft:igloo/top ~ ~ ~ | at 8, 70, 8",
            "commands.txt",
        )
        loaded = parse_command_line(
            "[2026-12-30 16:00:06] structure load house 1 70 1",
            "console.txt",
        )
        self.assertEqual(placed.kind, "place_structure")
        self.assertEqual(placed.extra["place_kind"], "template")
        self.assertEqual((placed.extra["x"], placed.extra["y"], placed.extra["z"]), (8, 70, 8))
        self.assertEqual(loaded.kind, "place_structure")
        state = WorldState()
        self.assertEqual(state.apply_event(placed).warnings, [])
        block = parse_place_line(
            "[2026-12-30 16:00:05.100 #9] PLACED minecraft:snow_block at 8, 70, 8 replaced minecraft:air",
            "block_place.txt",
        )
        state.apply_event(block)
        self.assertEqual(state.current["8,70,8"], "minecraft:snow_block")

    def test_command_write_keeps_replaced_origin_from_block_log(self):
        fill = parse_command_line(
            "[2026-12-30 16:00:07.100 #20] fill 3 70 3 3 70 3 minecraft:oak_planks",
            "console.txt",
        )
        placed = parse_place_line(
            "[2026-12-30 16:00:07.100 #21] PLACED minecraft:oak_planks at 3, 70, 3 replaced minecraft:grass_block",
            "block_place.txt",
        )
        state = WorldState()
        state.apply_event(fill)
        state.apply_event(placed)
        self.assertEqual(state.current["3,70,3"], "minecraft:oak_planks")
        self.assertEqual(state.origin_old["3,70,3"], GRASS)

    def test_worldedit_selection_and_schematic_load_keep_positions(self):
        selected = parse_command_line(
            "[2026-12-30 03:10:00.100 #8] SELECT pos1 -10, -60, 4 item minecraft:wooden_axe at 12, -60, 5",
            "commands.txt",
        )
        self.assertEqual(selected.kind, "worldedit_select")
        self.assertEqual(selected.pos.as_tuple(), (-10, -60, 4))
        self.assertEqual(selected.extra["player_pos"], [12, -60, 5])

        loaded = parse_command_line(
            "[2026-12-30 03:10:01.100 #9] //schem load omg_world/com_1.schem | at 8, -60, 2 | schem omg_world/com_1.schem | pos1 -10, -60, 4 | pos2 -8, -60, 6",
            "commands.txt",
        )
        self.assertEqual(loaded.kind, "worldedit")
        self.assertEqual(loaded.command, "//schem load omg_world/com_1.schem")
        self.assertEqual(loaded.extra["schematic"], "omg_world/com_1.schem")
        self.assertEqual(loaded.extra["player_pos"], [8, -60, 2])
        self.assertEqual(loaded.extra["pos1"], [-10, -60, 4])
        self.assertEqual(loaded.extra["pos2"], [-8, -60, 6])

        directed = parse_command_line(
            "[2026-12-30 03:10:02.100 #10] //expand 2 up | at 8, -60, 2 | dir north | pos1 -10, -60, 4 | pos2 -8, -60, 6",
            "commands.txt",
        )
        self.assertEqual(directed.extra["dir"], "north")

    def test_worldedit_set_replace_walls_and_faces(self):
        state = WorldState()
        seed_air(state, 0, 70, 0, 2, 72, 2)
        for raw in (
            "[2026-12-30 18:20:00.100 #1] SELECT pos1 0, 70, 0 item minecraft:wooden_axe at 0, 71, 0",
            "[2026-12-30 18:20:01.100 #2] SELECT pos2 2, 72, 2 item minecraft:wooden_axe at 0, 71, 0",
            "[2026-12-30 18:20:02.100 #3] //set stone | at 0, 71, 0 | dir north | pos1 0, 70, 0 | pos2 2, 72, 2",
        ):
            state.apply_event(parse_command_line(raw, "commands.txt"))
        self.assertEqual(state.current["1,71,1"], "minecraft:stone")
        self.assertEqual(state.current["0,70,0"], "minecraft:stone")

        state.apply_event(
            parse_command_line(
                "[2026-12-30 18:20:03.100 #4] //replace stone oak_planks | at 0, 71, 0 | pos1 0, 70, 0 | pos2 2, 72, 2",
                "commands.txt",
            )
        )
        self.assertEqual(state.current["1,71,1"], "minecraft:oak_planks")

        walls = WorldState()
        seed_air(walls, 0, 70, 0, 2, 72, 2)
        walls.apply_event(parse_command_line("[2026-12-30 18:20:04] SELECT pos1 0, 70, 0 item minecraft:wooden_axe at 0, 71, 0", "commands.txt"))
        walls.apply_event(parse_command_line("[2026-12-30 18:20:05] SELECT pos2 2, 72, 2 item minecraft:wooden_axe at 0, 71, 0", "commands.txt"))
        walls.apply_event(parse_command_line("[2026-12-30 18:20:06] //walls glass | at 0, 71, 0", "commands.txt"))
        self.assertEqual(walls.current["0,71,1"], "minecraft:glass")
        self.assertEqual(walls.current["1,71,1"], "minecraft:air")

        faces = WorldState()
        seed_air(faces, 0, 70, 0, 2, 72, 2)
        faces.apply_event(parse_command_line("[2026-12-30 18:20:07] SELECT pos1 0, 70, 0 item minecraft:wooden_axe at 0, 71, 0", "commands.txt"))
        faces.apply_event(parse_command_line("[2026-12-30 18:20:08] SELECT pos2 2, 72, 2 item minecraft:wooden_axe at 0, 71, 0", "commands.txt"))
        faces.apply_event(parse_command_line("[2026-12-30 18:20:09] //faces glass | at 0, 71, 0", "commands.txt"))
        self.assertEqual(faces.current["1,70,1"], "minecraft:glass")
        self.assertEqual(faces.current["1,71,1"], "minecraft:air")

    def test_worldedit_expand_copy_paste_and_shapes(self):
        state = WorldState()
        state.current["0,70,0"] = "minecraft:birch_wood"
        state.current["1,70,0"] = "minecraft:air"
        seed_air(state, 10, 70, 10, 11, 70, 10)
        for raw in (
            "[2026-12-30 18:21:00] SELECT pos1 0, 70, 0 item minecraft:wooden_axe at 5, 70, 5",
            "[2026-12-30 18:21:01] SELECT pos2 0, 70, 0 item minecraft:wooden_axe at 5, 70, 5",
            "[2026-12-30 18:21:02] //expand 1 east | at 5, 70, 5 | dir north",
            "[2026-12-30 18:21:03] //set oak_planks | at 5, 70, 5",
        ):
            state.apply_event(parse_command_line(raw, "commands.txt"))
        self.assertEqual(state.current["0,70,0"], "minecraft:oak_planks")
        self.assertEqual(state.current["1,70,0"], "minecraft:oak_planks")

        state.apply_event(parse_command_line("[2026-12-30 18:21:04] //copy | at 0, 70, 0", "commands.txt"))
        state.apply_event(parse_command_line("[2026-12-30 18:21:05] //paste -a | at 10, 70, 10", "commands.txt"))
        self.assertEqual(state.current["10,70,10"], "minecraft:oak_planks")
        self.assertEqual(state.current["11,70,10"], "minecraft:oak_planks")

        shapes = WorldState()
        shapes.current["0,70,0"] = "minecraft:air"
        shapes.current["8,70,8"] = "minecraft:air"
        shapes.current["8,71,8"] = "minecraft:air"
        shapes.apply_event(parse_command_line("[2026-12-30 18:21:06] //sphere stone 1 | at 0, 70, 0", "commands.txt"))
        self.assertEqual(shapes.current["0,70,0"], "minecraft:stone")
        shapes.apply_event(parse_command_line("[2026-12-30 18:21:07] //cyl oak_planks 1 2 | at 8, 70, 8", "commands.txt"))
        self.assertEqual(shapes.current["8,70,8"], "minecraft:oak_planks")
        self.assertEqual(shapes.current["8,71,8"], "minecraft:oak_planks")

    def test_worldedit_brush_tracks_logged_block_changes(self):
        bind = parse_command_line(
            "[2026-12-30 19:45:00.100 #1] /br sphere stone 2 | at 0, 71, 0 | dir north",
            "commands.txt",
        )
        mask = parse_command_line(
            "[2026-12-30 19:45:01.100 #2] /mask air | at 0, 71, 0 | dir north",
            "commands.txt",
        )
        brush = parse_command_line(
            "[2026-12-30 19:45:02.100 #3] BRUSH right minecraft:stick at 4, 70, 4 | at 0, 71, 0 | dir north",
            "commands.txt",
        )
        self.assertEqual(bind.kind, "worldedit")
        self.assertEqual(mask.kind, "worldedit")
        self.assertEqual(brush.kind, "worldedit_brush")
        self.assertEqual(brush.pos.as_tuple(), (4, 70, 4))
        self.assertEqual(brush.extra["item"], "minecraft:stick")

        state = WorldState()
        state.apply_event(bind)
        state.apply_event(mask)
        self.assertEqual(state.we_sessions["local"]["brush"], "sphere stone 2")
        self.assertEqual(state.we_sessions["local"]["mask"], "air")
        self.assertEqual(state.apply_event(brush).writes, 0)
        self.assertEqual(state.current, {})

        state.current["4,70,4"] = "minecraft:dirt"
        state.origin_old["4,70,4"] = "minecraft:dirt"
        state.apply_event(
            parse_place_line(
                "[2026-12-30 19:45:02.100 #4] PLACED minecraft:stone at 4, 70, 4 replaced minecraft:dirt",
                "block_place.txt",
            )
        )
        state.apply_event(
            parse_place_line(
                "[2026-12-30 19:45:02.100 #5] PLACED minecraft:stone at 5, 70, 4 replaced minecraft:air",
                "block_place.txt",
            )
        )
        self.assertEqual(state.current["4,70,4"], "minecraft:stone")
        self.assertEqual(state.origin_old["4,70,4"], "minecraft:dirt")
        self.assertEqual(state.current["5,70,4"], "minecraft:stone")
        self.assertEqual(state.origin_old["5,70,4"], "minecraft:air")

        none = parse_command_line(
            "[2026-12-30 19:45:03.100 #6] /br none | at 0, 71, 0 | dir north",
            "commands.txt",
        )
        state.apply_event(none)
        self.assertIsNone(state.we_sessions["local"]["brush"])

    def test_brush_places_are_dirty_before_any_commit_jump(self):
        state = WorldState()
        state.apply_event(
            parse_command_line(
                "[2026-12-30 19:49:25.818 #5] br sphere stone 5 | at -356, -55, -110 | dir south",
                "commands.txt",
            )
        )
        state.apply_event(
            parse_command_line(
                "[2026-12-30 19:49:26.867 #6] BRUSH right minecraft:wooden_sword at -362, -55, -112 | at -362, -55, -112 | dir south",
                "commands.txt",
            )
        )
        self.assertEqual(state.dirty_positions(), [])
        state.apply_event(
            parse_place_line(
                "[2026-12-30 19:49:26.870 #7] PLACED minecraft:stone at -362, -55, -112 replaced minecraft:air",
                "block_place.txt",
            )
        )
        self.assertEqual(state.dirty_positions(), ["-362,-55,-112"])
        self.assertEqual(state.current["-362,-55,-112"], "minecraft:stone")
        self.assertEqual(state.origin_old["-362,-55,-112"], "minecraft:air")

    def test_default_block_states_match_logger_states(self):
        self.assertEqual(normalize_block("grass_block"), GRASS)
        self.assertEqual(normalize_block("minecraft:grass_block[snowy=false]"), GRASS)
        self.assertEqual(
            normalize_block("oak_stairs[facing=east]"),
            STAIRS_EAST,
        )
        self.assertNotEqual(
            normalize_block("grass_block[snowy=true]"),
            GRASS,
        )

    def test_worldedit_set_does_not_invent_changes_on_unknown_or_unchanged_cells(self):
        state = WorldState()
        state.current["0,70,0"] = GRASS
        state.origin_old["0,70,0"] = GRASS
        state.current["1,70,0"] = "minecraft:dirt"
        state.origin_old["1,70,0"] = "minecraft:dirt"
        for raw in (
            "[2026-12-30 19:10:00.100 #1] SELECT pos1 0, 70, 0 item minecraft:wooden_axe at 0, 71, 0",
            "[2026-12-30 19:10:01.100 #2] SELECT pos2 2, 70, 0 item minecraft:wooden_axe at 0, 71, 0",
            "[2026-12-30 19:10:02.100 #3] //set grass_block | at 0, 71, 0 | pos1 0, 70, 0 | pos2 2, 70, 0",
        ):
            state.apply_event(parse_command_line(raw, "commands.txt"))
        self.assertEqual(state.current["0,70,0"], GRASS)
        self.assertEqual(state.current["1,70,0"], GRASS)
        self.assertNotIn("2,70,0", state.current)
        self.assertEqual(
            {(change["x"], change["old"], change["new"]) for change in state.snapshot_against_head()},
            {(1, "minecraft:dirt", GRASS)},
        )

        state.apply_event(
            parse_place_line(
                "[2026-12-30 19:10:02.100 #4] PLACED minecraft:grass_block[snowy=false] at 1, 70, 0 replaced minecraft:dirt",
                "block_place.txt",
            )
        )
        self.assertEqual(state.origin_old["1,70,0"], "minecraft:dirt")
        self.assertNotIn("2,70,0", state.origin_old)
        self.assertEqual(state.dirty_positions(), ["1,70,0"])

    def test_fill_on_unknown_cells_waits_for_block_logs(self):
        state = WorldState()
        fill = parse_command_line(
            "[2026-12-30 19:11:00.100 #10] fill 4 70 4 5 70 4 minecraft:oak_planks",
            "console.txt",
        )
        result = state.apply_event(fill)
        self.assertEqual(result.writes, 0)
        self.assertEqual(state.current, {})
        state.apply_event(
            parse_place_line(
                "[2026-12-30 19:11:00.100 #11] PLACED minecraft:oak_planks at 4, 70, 4 replaced minecraft:grass_block[snowy=false]",
                "block_place.txt",
            )
        )
        self.assertEqual(state.current["4,70,4"], "minecraft:oak_planks")
        self.assertEqual(state.origin_old["4,70,4"], GRASS)
        self.assertNotIn("5,70,4", state.current)


class ReplayTests(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp())
        shutil.copytree(SAMPLES, self.tmp / "samples")

    def tearDown(self):
        shutil.rmtree(self.tmp, ignore_errors=True)

    def test_sample_replay_commit_and_load(self):
        repo = Repository.init(self.tmp, samples=True)
        status = repo.status()
        self.assertGreater(status["dirty_blocks"], 0)
        self.assertEqual(status["unsupported"], 0)
        self.assertFalse(any("WorldEdit is not expanded" in warning for warning in status["warnings"]))

        commit = repo.commit("sample replay")
        snapshot = repo.snapshot_for(commit["commit"]["id"])
        stones = [block for block in snapshot.values() if block == "minecraft:stone"]
        grasses = [block for block in snapshot.values() if block == GRASS]
        airs = [block for block in snapshot.values() if block == "minecraft:air"]
        self.assertEqual(len(stones), 66)
        self.assertEqual(len(grasses), 15)
        self.assertEqual(len(airs), 15)
        self.assertEqual(commit["export"]["delta_blocks"], 96)
        self.assertFalse((self.tmp / "exports").exists())

        loaded = repo.load(commit["commit"]["id"])
        self.assertEqual(loaded["delta_blocks"], 96)

    def test_second_commit_schematic_is_delta_restore_is_full(self):
        repo = Repository.init(self.tmp, samples=True)
        first = repo.commit("first")
        place_log = self.tmp / "samples" / "block_place.txt"
        with place_log.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-28 18:00:00] PLACED minecraft:birch_wood at 10, 70, 10\n")
            handle.write("[2026-12-28 18:00:01] PLACED minecraft:birch_wood at 11, 70, 10\n")

        second = repo.commit("second")
        first_delta = repo.commit_delta(first["commit"]["id"])
        second_delta = repo.commit_delta(second["commit"]["id"])
        loaded_second = repo.load(second["commit"]["id"])
        restored_first = repo.restore_blocks(first["commit"]["id"])
        restored_second = repo.restore_blocks(second["commit"]["id"])

        self.assertEqual(len(first_delta), 96)
        self.assertEqual(second_delta, {"10,70,10": BIRCH, "11,70,10": BIRCH})
        self.assertEqual(loaded_second["delta_blocks"], 2)
        self.assertEqual(len(restored_second), 98)
        self.assertEqual(restored_first["10,70,10"], "minecraft:air")
        self.assertEqual(restored_second["10,70,10"], BIRCH)

    def test_console_fill_is_removed_by_earlier_restore(self):
        repo = Repository.init(self.tmp, samples=True)
        first = repo.commit("before fill")
        console = self.tmp / "samples" / "console.txt"
        console.write_text(
            "[2026-12-28 19:00:00] fill 1 70 1 2 70 2 minecraft:birch_wood\n",
            encoding="utf-8",
        )
        place_log = self.tmp / "samples" / "block_place.txt"
        with place_log.open("a", encoding="utf-8") as handle:
            for x in (1, 2):
                for z in (1, 2):
                    handle.write(
                        f"[2026-12-28 19:00:00] PLACED minecraft:birch_wood at {x}, 70, {z} replaced minecraft:air\n"
                    )
        second = repo.commit("after fill")
        restored_first = repo.restore_blocks(first["commit"]["id"])
        restored_second = repo.restore_blocks(second["commit"]["id"])
        self.assertEqual(second["export"]["delta_blocks"], 4)
        self.assertEqual(restored_second["1,70,1"], BIRCH)
        self.assertEqual(restored_first["1,70,1"], "minecraft:air")
        self.assertEqual(restored_first["2,70,2"], "minecraft:air")

    def test_break_and_replace_compacts(self):
        state = WorldState()
        place = parse_place_line(
            "[2026-12-28 15:45:04] PLACED minecraft:grass_block at 0, -60, 3",
            "block_place.txt",
        )
        broken = parse_break_line(
            "[2026-12-28 15:45:05] BROKE minecraft:grass_block at 0, -60, 3",
            "block_break.txt",
        )
        state.apply_event(place)
        state.apply_event(broken)
        state.mark_committed()
        self.assertEqual(state.dirty_positions(), [])

    def test_break_then_replace_same_block_keeps_original_origin(self):
        state = WorldState()
        broken = parse_break_line(
            "[2026-12-30 00:24:58] BROKE minecraft:grass_block at 12, -59, -14 replaced minecraft:air",
            "block_break.txt",
        )
        placed = parse_place_line(
            "[2026-12-30 00:24:59] PLACED minecraft:grass_block at 12, -59, -14 replaced minecraft:air",
            "block_place.txt",
        )
        state.apply_event(broken)
        state.apply_event(placed)
        self.assertEqual(state.origin_old["12,-59,-14"], GRASS)
        self.assertEqual(state.snapshot_against_head(), [])

    def test_earlier_restore_keeps_terrain_broken_during_later_build(self):
        repo = Repository.init(self.tmp, samples=True)
        first = repo.commit("first")
        place_log = self.tmp / "samples" / "block_place.txt"
        break_log = self.tmp / "samples" / "block_break.txt"
        with break_log.open("a", encoding="utf-8") as handle:
            handle.write(
                "[2026-12-28 18:00:00] BROKE minecraft:grass_block at 4, -60, 8 replaced minecraft:air\n"
            )
        with place_log.open("a", encoding="utf-8") as handle:
            handle.write(
                "[2026-12-28 18:00:01] PLACED minecraft:grass_block at 4, -60, 8 replaced minecraft:air\n"
            )
            handle.write(
                "[2026-12-28 18:00:02] PLACED minecraft:light_gray_terracotta at 4, -59, 8 replaced minecraft:air\n"
            )
        second = repo.commit("second")
        delta = repo.commit_delta(second["commit"]["id"])
        self.assertEqual(delta.get("4,-59,8"), "minecraft:light_gray_terracotta")
        self.assertNotEqual(delta.get("4,-60,8"), "minecraft:air")
        restored_first = repo.restore_blocks(first["commit"]["id"])
        self.assertNotEqual(restored_first.get("4,-60,8"), "minecraft:air")
        self.assertEqual(restored_first.get("4,-59,8"), "minecraft:air")

    def test_restore_function_moves_head_and_next_commit_follows_it(self):
        repo = Repository.init(self.tmp, samples=True)
        first = repo.commit("first")
        place_log = self.tmp / "samples" / "block_place.txt"
        with place_log.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-28 18:00:00] PLACED minecraft:birch_wood at 10, 70, 10\n")
        second = repo.commit("second")
        function_name = first["export"]["function"]
        commands = self.tmp / "samples" / "commands.txt"
        with commands.open("a", encoding="utf-8") as handle:
            handle.write(f"[2026-12-28 18:01:00.100 #1] function {function_name}\n")
        with place_log.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-28 18:01:00.200 #2] PLACED minecraft:air at 10, 70, 10 replaced minecraft:birch_wood\n")
            handle.write("[2026-12-28 18:02:00.000 #3] PLACED minecraft:oak_planks at 12, 70, 10 replaced minecraft:air\n")

        status = repo.status()
        self.assertEqual(status["head"], first["commit"]["id"])
        self.assertEqual(status["dirty_blocks"], 1)
        self.assertFalse(any("restored commit" in warning for warning in status["warnings"]))
        third = repo.commit("after jump")
        self.assertEqual(third["commit"]["parent"], first["commit"]["id"])
        restored = repo.restore_blocks(third["commit"]["id"])
        self.assertEqual(restored.get("10,70,10", "minecraft:air"), "minecraft:air")
        self.assertEqual(restored["12,70,10"], "minecraft:oak_planks")
        self.assertNotEqual(repo.store.read_head(), second["commit"]["id"])

    def test_restore_function_keeps_uncommitted_blocks_off_the_snapshot(self):
        repo = Repository.init(self.tmp, samples=True)
        first = repo.commit("first")
        place_log = self.tmp / "samples" / "block_place.txt"
        with place_log.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-28 18:00:00] PLACED minecraft:birch_wood at 10, 70, 10\n")
        repo.commit("second")
        with place_log.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-28 18:00:30] PLACED minecraft:stripped_birch_log at 20, 70, 10\n")
            handle.write("[2026-12-28 18:00:31] PLACED minecraft:oak_planks at 10, 70, 10\n")
        function_name = first["export"]["function"]
        commands = self.tmp / "samples" / "commands.txt"
        with commands.open("a", encoding="utf-8") as handle:
            handle.write(f"[2026-12-28 18:01:00.100 #1] function {function_name}\n")

        status = repo.status()
        dirty = {
            f"{change['x']},{change['y']},{change['z']}": change["new"]
            for change in status["changes"]
        }
        self.assertEqual(status["head"], first["commit"]["id"])
        self.assertEqual(dirty.get("20,70,10"), STRIPPED_BIRCH)
        self.assertNotIn("10,70,10", dirty)
        restored = repo.restore_blocks(first["commit"]["id"])
        self.assertEqual(restored.get("10,70,10", "minecraft:air"), "minecraft:air")
        self.assertNotIn("20,70,10", restored)

        third = repo.commit("kept logs")
        self.assertEqual(third["commit"]["parent"], first["commit"]["id"])
        self.assertEqual(
            repo.commit_delta(third["commit"]["id"]).get("20,70,10"),
            STRIPPED_BIRCH,
        )

    def test_same_second_place_then_break_follows_sequence(self):
        placed = parse_place_line(
            "[2026-12-30 01:40:40.120 #10] PLACED minecraft:lime_wool at 23, -60, -12 replaced minecraft:air",
            "block_place.txt",
        )
        broken = parse_break_line(
            "[2026-12-30 01:40:40.180 #11] BROKE minecraft:lime_wool at 23, -60, -12 replaced minecraft:air",
            "block_break.txt",
        )
        ordered = sorted([broken, placed], key=event_sort_key)
        self.assertEqual([event.kind for event in ordered], ["place", "break"])
        state = WorldState()
        for event in ordered:
            state.apply_event(event)
        self.assertEqual(state.snapshot_against_head(), [])


class WorldInitTests(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp())
        self.minecraft = self.tmp / ".minecraft"
        self.world = self.minecraft / "saves" / "Log Test World"
        logs = self.world / "activity_logs" / "players" / "player-1"
        logs.mkdir(parents=True)
        (self.world / "level.dat").write_bytes(b"fake")
        shutil.copy(SAMPLES / "block_place.txt", logs / "block_place.txt")
        shutil.copy(SAMPLES / "block_break.txt", logs / "block_break.txt")
        shutil.copy(SAMPLES / "commands.txt", logs / "commands.txt")
        (self.minecraft / "config" / "worldedit" / "schematics").mkdir(parents=True)
        self.config_path = self.tmp / "omg-global.json"
        self.config_path.write_text(
            json.dumps({"minecraft_dir": str(self.minecraft)}),
            encoding="utf-8",
        )
        self._old_omg_config = os.environ.get("OMG_CONFIG")
        os.environ["OMG_CONFIG"] = str(self.config_path)

    def tearDown(self):
        if self._old_omg_config is None:
            os.environ.pop("OMG_CONFIG", None)
        else:
            os.environ["OMG_CONFIG"] = self._old_omg_config
        shutil.rmtree(self.tmp, ignore_errors=True)

    def test_init_inside_world_folder(self):
        detected = find_world_root(self.world / "datapacks")
        (self.world / "datapacks").mkdir(exist_ok=True)
        detected = find_world_root(self.world)
        self.assertEqual(detected, self.world.resolve())

        repo = Repository.init(self.world, minecraft_dir=self.minecraft)
        self.assertEqual(repo.store.root, self.world.resolve())
        config = repo.config()
        self.assertEqual(config["world_name"], "Log Test World")
        self.assertTrue((self.world / ".omg" / "config.json").exists())
        self.assertTrue(Path(config["datapack_dir"]).exists())
        self.assertEqual(Path(config["worldedit_schematics_dir"]).name, "omg_log_test_world")
        self.assertEqual(Path(config["schematics_dir"]), (self.world / ".omg" / "schematics").resolve())
        self.assertEqual(find_repo(self.world / "datapacks" / "omg"), self.world.resolve())

        commit = repo.commit("world init")
        schem = Path(commit["export"]["schematic"])
        self.assertTrue(schem.exists())
        self.assertTrue(schem.name.startswith("main_world_init_at_"))
        self.assertTrue(schem.name.endswith(f"{commit['commit']['id']}.schem"))
        function_file = (
            Path(config["datapack_dir"])
            / "data"
            / "omg"
            / "function"
            / f"main_world_init_{commit['commit']['id']}.mcfunction"
        )
        self.assertTrue(function_file.exists())
        text = function_file.read_text(encoding="utf-8")
        self.assertIn("setblock", text)
        self.assertIn("[OMG] Restored", text)
        pack = json.loads((Path(config["datapack_dir"]) / "pack.mcmeta").read_text(encoding="utf-8"))
        self.assertEqual(pack["pack"]["pack_format"], 48)
        self.assertFalse((self.world / "exports").exists())
        self.assertFalse(list(Path(config["worldedit_schematics_dir"]).glob("*.origin.txt")))
        self.assertTrue(Path(commit["export"]["schematic"]).exists())
        self.assertTrue((Path(config["worldedit_schematics_dir"]) / schem.name).exists())

    def test_branch_keeps_sibling_restore_function_and_uncommitted_blocks(self):
        repo = Repository.init(self.world, minecraft_dir=self.minecraft)
        first = repo.commit("first")
        logs = self.world / "activity_logs" / "players" / "player-1"
        place_log = logs / "block_place.txt"
        commands = logs / "commands.txt"
        with place_log.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-28 18:00:00] PLACED minecraft:birch_wood at 10, 70, 10\n")
        second = repo.commit("second")
        function_dir = Path(repo.config()["datapack_dir"]) / "data" / "omg" / "function"
        with commands.open("a", encoding="utf-8") as handle:
            handle.write(
                f"[2026-12-28 18:01:00.100 #1] function {first['export']['function']}\n"
            )
        with place_log.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-28 18:01:00.200 #2] PLACED minecraft:air at 10, 70, 10 replaced minecraft:birch_wood\n")
            handle.write("[2026-12-28 18:02:00.000 #3] PLACED minecraft:oak_planks at 12, 70, 10 replaced minecraft:air\n")
        third = repo.commit("third")
        repo.sync()

        second_function = function_dir / f"{second['export']['function'].split(':', 1)[1]}.mcfunction"
        third_function = function_dir / f"{third['export']['function'].split(':', 1)[1]}.mcfunction"
        self.assertTrue(second_function.exists())
        self.assertTrue(third_function.exists())
        self.assertIn("setblock 10 70 10 minecraft:air", third_function.read_text(encoding="utf-8"))
        self.assertIn("setblock 12 70 10 minecraft:air", second_function.read_text(encoding="utf-8"))

        with place_log.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-28 18:02:10.000 #4] PLACED minecraft:stripped_birch_log at 20, 70, 10 replaced minecraft:air\n")
        with commands.open("a", encoding="utf-8") as handle:
            handle.write(
                f"[2026-12-28 18:03:00.100 #5] function {second['export']['function']}\n"
            )
        status = repo.status()
        dirty = {
            f"{change['x']},{change['y']},{change['z']}": change["new"]
            for change in status["changes"]
        }
        self.assertEqual(status["head"], second["commit"]["id"])
        self.assertEqual(dirty.get("20,70,10"), STRIPPED_BIRCH)
        self.assertTrue(second_function.exists())
        self.assertTrue(third_function.exists())

        logged = {commit["message"]: commit["on_head"] for commit in repo.log()}
        self.assertTrue(logged["first"])
        self.assertTrue(logged["second"])
        self.assertFalse(logged["third"])
        self.assertEqual(set(logged), {"first", "second", "third"})

    def test_init_outside_minecraft_saves_fails(self):
        outsider = self.tmp / "not-a-save"
        outsider.mkdir()
        (outsider / "level.dat").write_bytes(b"fake")
        with self.assertRaises(RepoError):
            Repository.init(outsider, minecraft_dir=self.minecraft)

    def test_events_written_to_previous_world_are_kept_with_the_open_world(self):
        previous = self.minecraft / "saves" / "Log Test World"
        current = self.minecraft / "saves" / "New World Omg Test"
        current.mkdir()
        (current / "level.dat").write_bytes(b"fake")
        current_logs = current / "activity_logs" / "players" / "player-1"
        current_logs.mkdir(parents=True)
        (current / "activity_logs" / "server").mkdir(parents=True)
        (current_logs / "block_place.txt").write_text(
            "[2026-12-30 00:14:38] PLACED minecraft:orange_wool at 19, -61, 10\n",
            encoding="utf-8",
        )
        (current_logs / "commands.txt").write_text(
            "[2026-12-30 00:14:40] fill\n",
            encoding="utf-8",
        )
        (current / "activity_logs" / "server" / "console.txt").write_text(
            "[2026-12-30 00:14:54] fill 19 -61 10 6 -61 -3 minecraft:orange_wool\n",
            encoding="utf-8",
        )
        fill_logs = []
        for x in range(6, 20):
            for z in range(-3, 11):
                fill_logs.append(
                    f"[2026-12-30 00:14:54] PLACED minecraft:orange_wool at {x}, -61, {z} replaced minecraft:air"
                )
        (current_logs / "block_place.txt").write_text(
            (current_logs / "block_place.txt").read_text(encoding="utf-8")
            + "\n".join(fill_logs)
            + "\n",
            encoding="utf-8",
        )
        previous_place = previous / "activity_logs" / "players" / "player-1" / "block_place.txt"
        with previous_place.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-30 00:24:48] PLACED minecraft:orange_wool at 15, -60, -14\n")

        logs_dir = self.minecraft / "logs"
        logs_dir.mkdir()
        (logs_dir / "latest.log").write_text(
            "[30дек.2026 00:14:03.091] [Server thread/INFO] [net.minecraft.server.MinecraftServer/]: "
            "Saving chunks for level 'ServerLevel[Log Test World]'/minecraft:overworld\n"
            "[30дек.2026 00:14:14.460] [Server thread/INFO] [net.minecraft.server.MinecraftServer/]: "
            "Preparing start region for dimension minecraft:overworld\n"
            "[30дек.2026 00:14:14.495] [Render thread/INFO] [net.minecraft.server.level.progress.LoggerChunkProgressListener/]: "
            "Saving chunks for level 'ServerLevel[New World Omg Test]'/minecraft:overworld\n",
            encoding="utf-8",
        )

        previous_repo = Repository.init(previous, minecraft_dir=self.minecraft)
        previous_status = previous_repo.status()
        leaked = [
            change
            for change in previous_status["changes"]
            if change["new"] == "minecraft:orange_wool"
        ]
        self.assertEqual(leaked, [])

        repo = Repository.init(current, minecraft_dir=self.minecraft)
        commit = repo.commit("merged session")
        delta = repo.commit_delta(commit["commit"]["id"])
        self.assertEqual(delta["19,-61,10"], "minecraft:orange_wool")
        self.assertEqual(delta["6,-61,-3"], "minecraft:orange_wool")
        self.assertEqual(delta["15,-60,-14"], "minecraft:orange_wool")
        self.assertGreaterEqual(len(delta), 196)

    def test_naming(self):
        self.assertEqual(
            schematic_stem("abc123", "live test 2", (-32, -56, -5), "tower"),
            "tower_live_test_2_at_-32_-56_-5_abc123",
        )
        self.assertEqual(function_name("abc123", "live test 2", "tower"), "tower_live_test_2_abc123")
        self.assertEqual(worldedit_folder_name("My Sample World"), "omg_my_sample_world")

    def test_branch_switch_merge_and_rebase_happen_through_functions(self):
        repo = Repository.init(self.world, minecraft_dir=self.minecraft)
        logs = self.world / "activity_logs" / "players" / "player-1"
        place_log = logs / "block_place.txt"
        commands = logs / "commands.txt"
        break_log = logs / "block_break.txt"
        first = repo.commit("base")
        created = repo.create_branch("tower")
        self.assertEqual(created["branch"], "tower")
        self.assertEqual(repo.store.current_branch(), "main")

        with place_log.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-28 18:00:00] PLACED minecraft:birch_wood at 10, 70, 10 replaced minecraft:air\n")
        main_commit = repo.commit("main wall")

        with commands.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-28 18:01:00.100 #1] function omg:switch_tower\n")
        with place_log.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-28 18:01:00.200 #11] PLACED minecraft:air at 0, 80, 0 replaced minecraft:air\n")
        status = repo.status()
        self.assertEqual(status["branch"], "tower")
        self.assertEqual(status["head"], first["commit"]["id"])

        with place_log.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-28 18:02:00.100 #2] PLACED minecraft:oak_planks at 12, 70, 10 replaced minecraft:air\n")
        tower_commit = repo.commit("tower floor")
        self.assertEqual(tower_commit["commit"]["branch"], "tower")
        self.assertTrue(tower_commit["export"]["schematic_name"].startswith("tower_tower_floor_at_"))
        self.assertTrue(tower_commit["export"]["function"].startswith("omg:tower_tower_floor_"))

        function_dir = Path(repo.config()["datapack_dir"]) / "data" / "omg" / "function"
        self.assertTrue((function_dir / "switch_main.mcfunction").exists())
        self.assertTrue((function_dir / "merge_main.mcfunction").exists())
        self.assertTrue((function_dir / "rebase_main.mcfunction").exists())
        merge_main = (function_dir / "merge_main.mcfunction").read_text(encoding="utf-8")
        self.assertIn("branch:\"tower\"", merge_main)
        self.assertIn("omg:apply/merge_main_for_tower", merge_main)
        self.assertFalse((function_dir / "merge_main_into_tower.mcfunction").exists())
        merge_apply = (function_dir / "apply" / "merge_main_for_tower.mcfunction").read_text(encoding="utf-8")
        self.assertIn("Merging main into tower", merge_apply)
        self.assertIn("Run /reload before the next switch, merge, or rebase", merge_apply)
        switch_main = (function_dir / "switch_main.mcfunction").read_text(encoding="utf-8")
        self.assertNotIn("Run /reload before the next switch, merge, or rebase", switch_main)

        with commands.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-28 18:03:00.100 #3] function omg:merge_main\n")
        with place_log.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-28 18:03:00.200 #12] PLACED minecraft:birch_wood at 10, 70, 10 replaced minecraft:air\n")
        merged = repo.status()
        self.assertEqual(merged["branch"], "tower")
        merge_commit = repo.store.load_commit(merged["head"])
        self.assertEqual(merge_commit["parent"], tower_commit["commit"]["id"])
        self.assertEqual(merge_commit["parent2"], main_commit["commit"]["id"])
        self.assertTrue(merge_commit.get("merge"))
        restored = repo.restore_blocks(merge_commit["id"])
        self.assertEqual(restored["10,70,10"], BIRCH)
        self.assertEqual(restored["12,70,10"], "minecraft:oak_planks")

        with commands.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-28 18:04:00.100 #4] function omg:switch_main\n")
        with break_log.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-28 18:04:00.200 #13] BROKE minecraft:oak_planks at 12, 70, 10 replaced minecraft:air\n")
        repo.create_branch("annex")
        with commands.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-28 18:04:30.100 #5] function omg:switch_annex\n")
        with place_log.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-28 18:05:00.100 #6] PLACED minecraft:glass at 16, 70, 10 replaced minecraft:air\n")
        annex_commit = repo.commit("annex glass")
        with commands.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-28 18:05:30.100 #7] function omg:switch_main\n")
        with place_log.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-28 18:06:00.100 #8] PLACED minecraft:stone at 14, 70, 10 replaced minecraft:air\n")
        main_stone = repo.commit("main stone")
        rebase_apply = (function_dir / "apply" / "rebase_annex_onto_main.mcfunction").read_text(encoding="utf-8")
        self.assertIn("Rebased annex onto main", rebase_apply)
        self.assertIn("Run /reload before the next switch, merge, or rebase", rebase_apply)
        with commands.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-28 18:06:30.100 #9] function omg:switch_annex\n")
            handle.write("[2026-12-28 18:07:00.100 #10] function omg:rebase_main\n")
        with place_log.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-28 18:06:30.200 #14] PLACED minecraft:glass at 16, 70, 10 replaced minecraft:air\n")
            handle.write("[2026-12-28 18:07:00.200 #15] PLACED minecraft:stone at 14, 70, 10 replaced minecraft:air\n")
        rebased = repo.status()
        self.assertEqual(rebased["branch"], "annex")
        rebased_commit = repo.store.load_commit(rebased["head"])
        self.assertEqual(rebased_commit["message"], "annex glass")
        self.assertEqual(rebased_commit["parent"], main_stone["commit"]["id"])
        self.assertNotEqual(rebased_commit["id"], annex_commit["commit"]["id"])
        restored = repo.restore_blocks(rebased_commit["id"])
        self.assertEqual(restored["10,70,10"], BIRCH)
        self.assertEqual(restored["14,70,10"], "minecraft:stone")
        self.assertEqual(restored["16,70,10"], "minecraft:glass")
        already_based = (function_dir / "apply" / "rebase_main_onto_annex.mcfunction").read_text(encoding="utf-8")
        self.assertIn("Already based on annex", already_based)
        self.assertNotIn("Run /reload before the next switch, merge, or rebase", already_based)

    def test_stale_switch_without_reload_warns_when_world_does_not_change(self):
        repo = Repository.init(self.world, minecraft_dir=self.minecraft)
        logs = self.world / "activity_logs" / "players" / "player-1"
        place_log = logs / "block_place.txt"
        commands = logs / "commands.txt"
        repo.commit("base")
        repo.create_branch("house")
        with commands.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-28 18:01:00.100 #1] function omg:switch_house\n")
        repo.status()
        with place_log.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-28 18:02:00.100 #2] PLACED minecraft:oak_planks at 12, 70, 10 replaced minecraft:air\n")
        repo.commit("house wall")
        with commands.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-28 18:03:00.100 #3] function omg:switch_main\n")
        status = repo.status()
        self.assertEqual(status["branch"], "house")
        self.assertTrue(
            any("world did not change; run /reload" in warning for warning in status["warnings"])
        )

    def test_merge_into_works_before_switch_is_ingested(self):
        repo = Repository.init(self.world, minecraft_dir=self.minecraft)
        logs = self.world / "activity_logs" / "players" / "player-1"
        place_log = logs / "block_place.txt"
        commands = logs / "commands.txt"
        break_log = logs / "block_break.txt"
        repo.commit("base")
        repo.create_branch("house")
        with commands.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-28 18:01:00.100 #1] function omg:switch_house\n")
        with place_log.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-28 18:01:00.200 #2] PLACED minecraft:air at 0, 80, 0 replaced minecraft:air\n")
        repo.status()
        with place_log.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-28 18:02:00.100 #3] PLACED minecraft:oak_planks at 12, 70, 10 replaced minecraft:air\n")
        house_commit = repo.commit("house wall")
        function_dir = Path(repo.config()["datapack_dir"]) / "data" / "omg" / "function"
        merge_house = (function_dir / "merge_house.mcfunction").read_text(encoding="utf-8")
        self.assertIn("omg:apply/merge_house_for_main", merge_house)
        self.assertNotIn("merge_house_into_main", merge_house)
        apply_main = (function_dir / "apply" / "merge_house_for_main.mcfunction").read_text(encoding="utf-8")
        self.assertIn("Merging house into main", apply_main)
        self.assertIn("setblock 12 70 10 minecraft:oak_planks", apply_main)

        with commands.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-28 18:03:00.100 #4] function omg:switch_main\n")
            handle.write("[2026-12-28 18:03:10.100 #5] function omg:merge_house\n")
        stale = repo.status()
        self.assertEqual(stale["branch"], "house")
        self.assertEqual(stale["head"], house_commit["commit"]["id"])
        self.assertTrue(
            any("world did not change; run /reload" in warning for warning in stale["warnings"])
        )

        with commands.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-28 18:04:00.100 #6] function omg:switch_main\n")
            handle.write("[2026-12-28 18:04:10.100 #8] function omg:merge_house\n")
        with break_log.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-28 18:04:00.200 #7] BROKE minecraft:oak_planks at 12, 70, 10 replaced minecraft:air\n")
        with place_log.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-28 18:04:10.200 #9] PLACED minecraft:oak_planks at 12, 70, 10 replaced minecraft:air\n")
        merged = repo.status()
        self.assertEqual(merged["branch"], "main")
        self.assertEqual(merged["head"], house_commit["commit"]["id"])
        self.assertEqual(repo.store.read_branch("main"), house_commit["commit"]["id"])

    def test_rebase_already_based_keeps_commits_and_old_restore_detaches(self):
        repo = Repository.init(self.world, minecraft_dir=self.minecraft)
        logs = self.world / "activity_logs" / "players" / "player-1"
        place_log = logs / "block_place.txt"
        break_log = logs / "block_break.txt"
        commands = logs / "commands.txt"
        repo.commit("base")
        repo.create_branch("tower")
        with commands.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-28 18:01:00.100 #1] function omg:switch_tower\n")
        with place_log.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-28 18:01:00.200 #2] PLACED minecraft:air at 0, 80, 0 replaced minecraft:air\n")
        repo.status()
        with place_log.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-28 18:02:00.100 #3] PLACED minecraft:oak_planks at 12, 70, 10 replaced minecraft:air\n")
        tower_floor = repo.commit("tower floor")
        with place_log.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-28 18:02:30.100 #4] PLACED minecraft:glass at 13, 70, 10 replaced minecraft:air\n")
        tower_commit = repo.commit("tower glass")
        function_dir = Path(repo.config()["datapack_dir"]) / "data" / "omg" / "function"
        rebase_apply = (function_dir / "apply" / "rebase_tower_onto_main.mcfunction").read_text(encoding="utf-8")
        self.assertIn("Already based on main", rebase_apply)
        self.assertNotIn("Run /reload before the next switch, merge, or rebase", rebase_apply)

        with commands.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-28 18:03:00.100 #5] function omg:rebase_main\n")
        with place_log.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-28 18:03:00.200 #6] PLACED minecraft:glass at 13, 70, 10 replaced minecraft:air\n")
        rebased = repo.status()
        self.assertEqual(rebased["branch"], "tower")
        self.assertEqual(rebased["head"], tower_commit["commit"]["id"])
        self.assertEqual(repo.store.read_branch("tower"), tower_commit["commit"]["id"])
        self.assertEqual(len(repo.store.list_commits()), 3)

        restore_name = tower_commit["export"]["function"].split(":", 1)[1]
        tip_restore = (function_dir / f"{restore_name}.mcfunction").read_text(encoding="utf-8")
        self.assertIn('data modify storage omg:state branch set value "tower"', tip_restore)
        old_name = tower_floor["export"]["function"].split(":", 1)[1]
        old_restore = (function_dir / f"{old_name}.mcfunction").read_text(encoding="utf-8")
        self.assertIn("data modify storage omg:state detached set value 1b", old_restore)
        self.assertNotIn('data modify storage omg:state branch set value "tower"', old_restore)

        with commands.open("a", encoding="utf-8") as handle:
            handle.write(f"[2026-12-28 18:04:00.100 #7] function {tower_floor['export']['function']}\n")
        with break_log.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-28 18:04:00.200 #8] BROKE minecraft:glass at 13, 70, 10 replaced minecraft:air\n")
        detached = repo.status()
        self.assertEqual(detached["branch"], "(detached)")
        self.assertEqual(detached["head"], tower_floor["commit"]["id"])

        with commands.open("a", encoding="utf-8") as handle:
            handle.write(f"[2026-12-28 18:05:00.100 #9] function {tower_commit['export']['function']}\n")
        with place_log.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-28 18:05:00.200 #10] PLACED minecraft:glass at 13, 70, 10 replaced minecraft:air\n")
        attached = repo.status()
        self.assertEqual(attached["branch"], "tower")
        self.assertEqual(attached["head"], tower_commit["commit"]["id"])

    def test_mistyped_restore_and_schematic_commands_are_not_status_warnings(self):
        repo = Repository.init(self.world, minecraft_dir=self.minecraft)
        repo.commit("base")
        commands = self.world / "activity_logs" / "players" / "player-1" / "commands.txt"
        with commands.open("a", encoding="utf-8") as handle:
            handle.write("[2026-12-28 18:10:00.100 #1] function omg:com_16\n")
            handle.write("[2026-12-28 18:10:01.100 #2] //schem load missing_house.schem\n")
            handle.write("[2026-12-28 18:10:02.100 #3] fill -7 -61 7\n")
        status = repo.status()
        self.assertEqual(status["warnings"], [])
        self.assertEqual(status["unsupported"], 0)


if __name__ == "__main__":
    unittest.main()
