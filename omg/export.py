"""Export snapshots to absolute /setblock, Python CF, and .schem."""

from __future__ import annotations

from pathlib import Path

import mcschematic

from omg.world import AIR


def origin_of(blocks: dict[str, str]) -> tuple[int, int, int] | None:
    if not blocks:
        return None
    xs, ys, zs = [], [], []
    for key in blocks:
        x, y, z = (int(part) for part in key.split(","))
        xs.append(x)
        ys.append(y)
        zs.append(z)
    return (min(xs), min(ys), min(zs))


def parse_blocks(blocks: dict[str, str]) -> list[tuple[int, int, int, str]]:
    parsed = []
    for key, block in blocks.items():
        x, y, z = (int(part) for part in key.split(","))
        parsed.append((x, y, z, block))
    parsed.sort()
    return parsed


def write_mcfunction(path: Path, blocks: dict[str, str], comment: str) -> None:
    lines = [f"# {comment}", "# Absolute coordinates: paste without /tp."]
    for x, y, z, block in parse_blocks(blocks):
        lines.append(f"setblock {x} {y} {z} {block}")
    path.write_text("\n".join(lines) + "\n", encoding="utf-8")


def write_python_cf(path: Path, blocks: dict[str, str], origin: tuple[int, int, int] | None, meta: dict) -> None:
    origin = origin or (0, 0, 0)
    lines = [
        '"""OMG commit file: relative setBlock commands for mcschematic."""',
        "import mcschematic",
        "",
        f"ORIGIN = {origin!r}",
        f"META = {meta!r}",
        "",
        "def build():",
        "    schem = mcschematic.MCSchematic()",
    ]
    if not blocks:
        lines.append("    return schem")
    else:
        for x, y, z, block in parse_blocks(blocks):
            rx, ry, rz = x - origin[0], y - origin[1], z - origin[2]
            lines.append(f'    schem.setBlock(({rx}, {ry}, {rz}), "{block}")')
        lines.append("    return schem")
    lines.extend(
        [
            "",
            'if __name__ == "__main__":',
            "    schematic = build()",
            '    schematic.save(".", "commit", mcschematic.Version.JE_1_21_1)',
            "",
        ]
    )
    path.write_text("\n".join(lines), encoding="utf-8")


def write_schematic(folder: Path, name: str, blocks: dict[str, str]) -> Path | None:
    if not blocks:
        return None
    origin = origin_of(blocks) or (0, 0, 0)
    schem = mcschematic.MCSchematic()
    wrote_any = False
    for x, y, z, block in parse_blocks(blocks):
        # Keep explicit air so rollback/load can clear removed blocks.
        schem.setBlock((x - origin[0], y - origin[1], z - origin[2]), block or AIR)
        wrote_any = True
    if not wrote_any:
        return None
    folder.mkdir(parents=True, exist_ok=True)
    schem.save(str(folder), name, mcschematic.Version.JE_1_21_1)
    return folder / f"{name}.schem"


def export_snapshot(
    folder: Path,
    blocks: dict[str, str],
    stem: str,
    comment: str,
    meta: dict | None = None,
    schematic_name: str | None = None,
) -> dict:
    folder.mkdir(parents=True, exist_ok=True)
    origin = origin_of(blocks)
    mcfunction = folder / f"{stem}.mcfunction"
    python_cf = folder / f"{stem}.py"
    write_mcfunction(mcfunction, blocks, comment)
    write_python_cf(python_cf, blocks, origin, meta or {})
    schem_stem = schematic_name or stem
    schem_path = write_schematic(folder, schem_stem, blocks)
    origin_path = folder / f"{stem}.origin.txt"
    if origin:
        origin_path.write_text(
            f"{origin[0]} {origin[1]} {origin[2]}\n"
            "Stand here and //paste if you load the .schem without absolute Offset.\n"
            "Safer path: run the datapack function with absolute coordinates.\n",
            encoding="utf-8",
        )
    return {
        "folder": str(folder),
        "origin": origin,
        "mcfunction": str(mcfunction),
        "python": str(python_cf),
        "schematic": str(schem_path) if schem_path else None,
        "schematic_name": schem_stem if schem_path else None,
        "blocks": len(blocks),
        "worldedit_schematic": None,
        "datapack_function": None,
    }
