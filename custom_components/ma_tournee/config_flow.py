"""Configuration de Ma tournée depuis l'interface."""

from __future__ import annotations

from typing import Any

import voluptuous as vol

from homeassistant.config_entries import ConfigEntry, ConfigFlow, ConfigFlowResult, OptionsFlow
from homeassistant.const import CONF_NAME
from homeassistant.core import callback
from homeassistant.helpers import selector

from .const import (
    CONF_CONSUMPTION,
    CONF_MAX_ACCURACY,
    CONF_STOP_MINUTES,
    CONF_TRACKER,
    CONF_WORK_ZONE,
    DEFAULT_CONSUMPTION,
    DEFAULT_MAX_ACCURACY,
    DEFAULT_NAME,
    DEFAULT_STOP_MINUTES,
    DOMAIN,
)


def _box(min_: float, max_: float, step: float, unit: str) -> selector.NumberSelector:
    return selector.NumberSelector(
        selector.NumberSelectorConfig(
            min=min_, max=max_, step=step, unit_of_measurement=unit,
            mode=selector.NumberSelectorMode.BOX,
        )
    )


def _options_schema(values: dict[str, Any]) -> dict:
    return {
        vol.Optional(
            CONF_WORK_ZONE, description={"suggested_value": values.get(CONF_WORK_ZONE)}
        ): selector.EntitySelector(selector.EntitySelectorConfig(domain="zone")),
        vol.Required(
            CONF_STOP_MINUTES, default=values.get(CONF_STOP_MINUTES, DEFAULT_STOP_MINUTES)
        ): _box(1, 30, 1, "min"),
        vol.Required(
            CONF_CONSUMPTION, default=values.get(CONF_CONSUMPTION, DEFAULT_CONSUMPTION)
        ): _box(5, 300, 1, "Wh/km"),
        vol.Required(
            CONF_MAX_ACCURACY, default=values.get(CONF_MAX_ACCURACY, DEFAULT_MAX_ACCURACY)
        ): _box(10, 1000, 10, "m"),
    }


class TourConfigFlow(ConfigFlow, domain=DOMAIN):
    VERSION = 1

    async def async_step_user(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        if user_input is not None:
            await self.async_set_unique_id(user_input[CONF_TRACKER])
            self._abort_if_unique_id_configured()
            name = user_input.pop(CONF_NAME)
            return self.async_create_entry(title=name, data=user_input)
        schema = vol.Schema(
            {
                vol.Required(CONF_NAME, default=DEFAULT_NAME): str,
                vol.Required(CONF_TRACKER): selector.EntitySelector(
                    selector.EntitySelectorConfig(domain=["device_tracker", "person"])
                ),
                **_options_schema({}),
            }
        )
        return self.async_show_form(step_id="user", data_schema=schema)

    @staticmethod
    @callback
    def async_get_options_flow(config_entry: ConfigEntry) -> OptionsFlow:
        return TourOptionsFlow()


class TourOptionsFlow(OptionsFlow):
    async def async_step_init(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        if user_input is not None:
            return self.async_create_entry(data=user_input)
        values = {**self.config_entry.data, **self.config_entry.options}
        return self.async_show_form(step_id="init", data_schema=vol.Schema(_options_schema(values)))
