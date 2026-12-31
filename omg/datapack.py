"""Write an OMG datapack into a Minecraft world."""

from __future__ import annotations

import json
import shutil
from pathlib import Path

from omg.export import parse_blocks
from omg.paths import PACK_FORMAT_1_21_1, function_name


def function_dir(datapack_dir: Path) -> Path:
    return datapack_dir / "data" / "omg" / "function"


def ensure_datapack(datapack_dir: Path, world_name: str) -> Path:
    datapack_dir.mkdir(parents=True, exist_ok=True)
    pack_meta = {
        "pack": {
            "pack_format": PACK_FORMAT_1_21_1,
            "description": f"OMG datapack for {world_name}",
        }
    }
    (datapack_dir / "pack.mcmeta").write_text(
        json.dumps(pack_meta, ensure_ascii=False, indent=2) + "\n",
        encoding="utf-8",
    )
    functions = function_dir(datapack_dir)
    functions.mkdir(parents=True, exist_ok=True)
    load_tag = datapack_dir / "data" / "minecraft" / "tags" / "function"
    load_tag.mkdir(parents=True, exist_ok=True)
    (load_tag / "load.json").write_text(
        json.dumps({"values": ["omg:load"]}, indent=2) + "\n",
        encoding="utf-8",
    )
    return functions


def reset_functions(datapack_dir: Path) -> Path:
    functions = function_dir(datapack_dir)
    if functions.exists():
        shutil.rmtree(functions)
    functions.mkdir(parents=True, exist_ok=True)
    return functions


def branch_storage_lines(branch: str | None) -> list[str]:
    if not branch or branch == "detached":
        return [
            'data modify storage omg:state detached set value 1b',
            'data remove storage omg:state branch',
        ]
    safe_branch = branch.replace("\\", "\\\\").replace('"', '\\"')
    return [
        'data remove storage omg:state detached',
        f'data modify storage omg:state branch set value "{safe_branch}"',
    ]


def write_load_function(path: Path, branch: str | None) -> None:
    lines = [
        "# Remember the OMG branch after /reload if the world has no saved branch yet.",
        "execute unless data storage omg:state branch unless data storage omg:state detached run function omg:load_default",
    ]
    path.write_text("\n".join(lines) + "\n", encoding="utf-8")
    default_path = path.with_name("load_default.mcfunction")
    default_path.write_text("\n".join(branch_storage_lines(branch)) + "\n", encoding="utf-8")


def write_restore_function(
    path: Path,
    blocks: dict[str, str],
    commit_id: str,
    message: str,
    branch: str = "main",
    head_branch: str | None = None,
) -> None:
    safe_message = message.replace("\\", "\\\\").replace('"', '\\"')
    safe_branch = branch.replace("\\", "\\\\").replace('"', '\\"')
    lines = [
        f"# Restore the world to OMG commit {commit_id} on branch {branch}: {message}",
        "# Full tracked state at this commit, absolute coordinates.",
        *branch_storage_lines(head_branch),
        f'tellraw @a {{"text":"[OMG] Restoring {safe_branch} {safe_message} ({commit_id})"}}',
    ]
    for x, y, z, block in parse_blocks(blocks):
        lines.append(f"setblock {x} {y} {z} {block} replace")
    lines.append(
        f'tellraw @a {{"text":"[OMG] Restored {safe_branch} {safe_message} ({commit_id}), {len(blocks)} blocks"}}'
    )
    path.write_text("\n".join(lines) + "\n", encoding="utf-8")


RELOAD_HINT = "Run /reload before the next switch, merge, or rebase"


def write_action_function(
    path: Path,
    blocks: dict[str, str] | None,
    start_text: str,
    done_text: str,
    prelude: list[str] | None = None,
    reload_after: bool = False,
) -> None:
    safe_start = start_text.replace("\\", "\\\\").replace('"', '\\"')
    safe_done = done_text.replace("\\", "\\\\").replace('"', '\\"')
    lines = [
        f"# {start_text}",
        *(prelude or []),
        f'tellraw @a {{"text":"[OMG] {safe_start}"}}',
    ]
    if blocks is None:
        lines.append(f'tellraw @a {{"text":"[OMG] {safe_done}"}}')
    else:
        for x, y, z, block in parse_blocks(blocks):
            lines.append(f"setblock {x} {y} {z} {block} replace")
        lines.append(f'tellraw @a {{"text":"[OMG] {safe_done}, {len(blocks)} blocks"}}')
        if reload_after:
            lines.append(f'tellraw @a {{"text":"[OMG] {RELOAD_HINT}"}}')
    path.write_text("\n".join(lines) + "\n", encoding="utf-8")


def write_dispatch_function(
    path: Path,
    start_text: str,
    detached_text: str,
    branches: list[tuple[str, str | None, str]],
) -> None:
    safe_start = start_text.replace("\\", "\\\\").replace('"', '\\"')
    safe_detached = detached_text.replace("\\", "\\\\").replace('"', '\\"')
    lines = [
        f"# {start_text}",
        f'tellraw @a {{"text":"[OMG] {safe_start}"}}',
        "execute unless data storage omg:state branch unless data storage omg:state detached run function omg:load_default",
        f'execute if data storage omg:state {{detached:1b}} run tellraw @a {{"text":"[OMG] {safe_detached}"}}',
    ]
    for branch, function_name, refuse_text in branches:
        safe_branch = branch.replace("\\", "\\\\").replace('"', '\\"')
        if function_name:
            lines.append(
                f'execute if data storage omg:state {{branch:"{safe_branch}"}} run function {function_name}'
            )
        else:
            safe_refuse = refuse_text.replace("\\", "\\\\").replace('"', '\\"')
            lines.append(
                f'execute if data storage omg:state {{branch:"{safe_branch}"}} run tellraw @a {{"text":"[OMG] {safe_refuse}"}}'
            )
    path.write_text("\n".join(lines) + "\n", encoding="utf-8")


def restore_function_name(commit_id: str, message: str, branch: str = "main") -> str:
    return function_name(commit_id, message, branch)
