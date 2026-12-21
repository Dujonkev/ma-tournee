"""Configuration pytest (compatible avec et sans pytest-homeassistant-custom-component)."""

from __future__ import annotations

from enum import StrEnum
import importlib.util
from pathlib import Path
import sys
import types

import pytest

if importlib.util.find_spec("pytest_homeassistant_custom_component") is not None:
    pytest_plugins = "pytest_homeassistant_custom_component"

    @pytest.fixture(autouse=True)
    def auto_enable_custom_integrations(enable_custom_integrations):
        yield
else:
    # Mode hors-ligne / tests unitaires purs sans dépendance Home Assistant installée.
    if "homeassistant" not in sys.modules:
        ha = types.ModuleType("homeassistant")
        ha_const = types.ModuleType("homeassistant.const")

        class Platform(StrEnum):
            BINARY_SENSOR = "binary_sensor"
            EVENT = "event"
            SENSOR = "sensor"

        ha_const.Platform = Platform  # type: ignore[attr-defined]
        ha.const = ha_const  # type: ignore[attr-defined]
        sys.modules["homeassistant"] = ha
        sys.modules["homeassistant.const"] = ha_const

    root = Path(__file__).resolve().parent.parent
    pkg_dir = root / "custom_components" / "ma_tournee"
    if "custom_components" not in sys.modules:
        cc = types.ModuleType("custom_components")
        cc.__path__ = [str(root / "custom_components")]
        sys.modules["custom_components"] = cc
    if "custom_components.ma_tournee" not in sys.modules:
        pkg = types.ModuleType("custom_components.ma_tournee")
        pkg.__path__ = [str(pkg_dir)]
        sys.modules["custom_components.ma_tournee"] = pkg
