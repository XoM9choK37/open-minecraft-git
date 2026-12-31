"""Global OMG settings, similar to git's user-level config."""

from __future__ import annotations

import json
import os
from pathlib import Path

from omg.paths import default_minecraft_dir
from omg.store import RepoError


def global_config_path() -> Path:
    override = os.environ.get("OMG_CONFIG")
    if override:
        return Path(override).expanduser().resolve()
    return Path.home() / "AppData" / "Roaming" / "omg" / "config.json"


def default_global_config() -> dict:
    return {
        "minecraft_dir": str(default_minecraft_dir()),
    }


def load_global_config(create: bool = True) -> dict:
    path = global_config_path()
    if not path.exists():
        config = default_global_config()
        if create:
            save_global_config(config)
        return config
    data = json.loads(path.read_text(encoding="utf-8"))
    config = default_global_config()
    config.update(data)
    return config


def save_global_config(config: dict) -> Path:
    path = global_config_path()
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(config, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    return path


def minecraft_dir_from_global() -> Path:
    config = load_global_config()
    path = Path(config.get("minecraft_dir") or "").expanduser()
    if not path.exists():
        raise RepoError(
            f"Minecraft folder from global config does not exist: {path}. "
            "Set it with `omg config minecraft_dir <path>`."
        )
    return path.resolve()


def set_minecraft_dir(path: str) -> Path:
    resolved = Path(path).expanduser().resolve()
    if not resolved.exists():
        raise RepoError(f"Minecraft folder does not exist: {resolved}")
    config = load_global_config()
    config["minecraft_dir"] = str(resolved)
    save_global_config(config)
    return resolved
