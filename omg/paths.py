"""Detect Minecraft worlds and build install paths for OMG artifacts."""

from __future__ import annotations

import re
from pathlib import Path


PACK_FORMAT_1_21_1 = 48


def default_minecraft_dir() -> Path:
    return Path.home() / "AppData" / "Roaming" / ".minecraft"


def default_saves_dir(minecraft_dir: Path | None = None) -> Path:
    return (minecraft_dir or default_minecraft_dir()) / "saves"


def default_worldedit_schematics(minecraft_dir: Path | None = None) -> Path:
    return (minecraft_dir or default_minecraft_dir()) / "config" / "worldedit" / "schematics"


def is_world_dir(path: Path) -> bool:
    return path.is_dir() and (path / "level.dat").exists()


def find_world_root(start: Path | None = None) -> Path | None:
    current = (start or Path.cwd()).resolve()
    for candidate in [current, *current.parents]:
        if is_world_dir(candidate):
            return candidate
        if candidate.name == "saves":
            break
    return None


def validate_world_for_init(world_dir: Path, minecraft_dir: Path) -> None:
    from omg.store import RepoError

    world_dir = world_dir.resolve()
    minecraft_dir = minecraft_dir.resolve()
    saves_dir = default_saves_dir(minecraft_dir).resolve()

    if not minecraft_dir.exists():
        raise RepoError(f"Configured Minecraft folder does not exist: {minecraft_dir}")
    if not saves_dir.exists():
        raise RepoError(f"Minecraft saves folder does not exist: {saves_dir}")
    if not is_world_dir(world_dir):
        raise RepoError(
            f"Current folder is not a Minecraft world: {world_dir}. "
            "Open the world folder that contains level.dat and run `omg init` there."
        )
    if world_dir.parent != saves_dir:
        raise RepoError(
            f"World folder must be inside {saves_dir}. "
            f"Got: {world_dir}"
        )

    worldedit_root = default_worldedit_schematics(minecraft_dir).parent
    if not worldedit_root.exists():
        raise RepoError(
            f"WorldEdit config folder was not found: {worldedit_root}. "
            "Install WorldEdit in this Minecraft instance first."
        )


def world_from_logs(logs_path: Path) -> Path | None:
    logs_path = logs_path.resolve()
    if logs_path.name == "activity_logs" and is_world_dir(logs_path.parent):
        return logs_path.parent
    if is_world_dir(logs_path) and (logs_path / "activity_logs").exists():
        return logs_path
    return None


def detect_world_dir(
    start: Path | None = None,
    world: str | None = None,
    world_path: str | None = None,
    logs: str | None = None,
    minecraft_dir: Path | None = None,
) -> Path | None:
    if world_path:
        path = Path(world_path).expanduser().resolve()
        if is_world_dir(path):
            return path
        if path.name == "activity_logs" and is_world_dir(path.parent):
            return path.parent

    if logs:
        inferred = world_from_logs(Path(logs).expanduser())
        if inferred:
            return inferred

    if world:
        candidate = default_saves_dir(minecraft_dir) / world
        if is_world_dir(candidate):
            return candidate.resolve()

    current = (start or Path.cwd()).resolve()
    for candidate in [current, *current.parents]:
        if is_world_dir(candidate) and (candidate / "activity_logs").exists():
            return candidate
        if candidate.name == "activity_logs" and is_world_dir(candidate.parent):
            return candidate.parent

    saves = default_saves_dir(minecraft_dir)
    if saves.exists():
        worlds = [
            path
            for path in saves.iterdir()
            if is_world_dir(path) and (path / "activity_logs").exists()
        ]
        worlds.sort(key=lambda path: path.stat().st_mtime, reverse=True)
        if worlds:
            return worlds[0].resolve()
    return None


def find_world_repos(minecraft_dir: Path | None = None) -> list[Path]:
    saves = default_saves_dir(minecraft_dir)
    if not saves.exists():
        return []
    repos = [
        path
        for path in saves.iterdir()
        if is_world_dir(path) and (path / ".omg" / "config.json").exists()
    ]
    repos.sort(key=lambda path: (path / ".omg").stat().st_mtime, reverse=True)
    return repos


def sanitize_folder_name(name: str) -> str:
    cleaned = re.sub(r'[<>:"/\\|?*]', "_", name).strip(" .")
    return cleaned or "world"


def slugify(text: str) -> str:
    slug = re.sub(r"[^a-zA-Z0-9]+", "_", text.strip()).strip("_").lower()
    return slug or "commit"


def schematic_stem(
    commit_id: str,
    message: str,
    origin: tuple[int, int, int] | None,
    branch: str = "main",
) -> str:
    if origin:
        coords = f"{origin[0]}_{origin[1]}_{origin[2]}"
    else:
        coords = "0_0_0"
    return f"{slugify(branch)}_{slugify(message)}_at_{coords}_{commit_id}"


def function_name(commit_id: str, message: str, branch: str = "main") -> str:
    return f"{slugify(branch)}_{slugify(message)}_{commit_id}"


def switch_function_name(branch: str) -> str:
    return f"switch_{slugify(branch)}"


def merge_function_name(branch: str) -> str:
    return f"merge_{slugify(branch)}"


def merge_apply_function_name(source: str, target: str) -> str:
    return f"apply/merge_{slugify(source)}_for_{slugify(target)}"


def rebase_function_name(onto: str) -> str:
    return f"rebase_{slugify(onto)}"


def rebase_apply_function_name(branch: str, onto: str) -> str:
    return f"apply/rebase_{slugify(branch)}_onto_{slugify(onto)}"


def worldedit_folder_name(world_name: str) -> str:
    return f"omg_{slugify(world_name)}"


def build_world_config(
    world_dir: Path | None,
    logs_path: Path | None,
    minecraft_dir: Path | None = None,
    install_to_minecraft: bool = True,
) -> dict:
    minecraft_dir = (minecraft_dir or default_minecraft_dir()).resolve()
    config = {
        "minecraft_dir": str(minecraft_dir),
        "minecraft_version": "1.21.1",
        "assume_place_replaces_air": True,
        "install_to_minecraft": bool(install_to_minecraft and world_dir),
        "world_name": None,
        "world_path": None,
        "logs_path": str(logs_path.resolve()) if logs_path else "",
        "datapack_dir": None,
        "schematics_dir": None,
        "worldedit_schematics_dir": None,
    }
    if world_dir:
        world_dir = world_dir.resolve()
        config["world_name"] = world_dir.name
        config["world_path"] = str(world_dir)
        config["logs_path"] = str((world_dir / "activity_logs").resolve())
        config["datapack_dir"] = str((world_dir / "datapacks" / "omg").resolve())
        config["schematics_dir"] = str((world_dir / ".omg" / "schematics").resolve())
        config["worldedit_schematics_dir"] = str(
            (default_worldedit_schematics(minecraft_dir) / worldedit_folder_name(world_dir.name)).resolve()
        )
    return config
