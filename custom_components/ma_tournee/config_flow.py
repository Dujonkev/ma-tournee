"""Configuration de Ma tournée depuis l'interface."""

from __future__ import annotations

from collections.abc import Mapping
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
    CONF_VEHICLE,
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
            min=min_,
            max=max_,
            step=step,
            unit_of_measurement=unit,
            mode=selector.NumberSelectorMode.BOX,
        )
    )


def _tracker_selector() -> selector.EntitySelector:
    return selector.EntitySelector(
        selector.EntitySelectorConfig(domain=["device_tracker", "person"])
    )


def _options_schema(values: dict[str, Any]) -> dict[Any, Any]:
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
    """Flux de configuration et de reconfiguration de Ma tournée."""

    VERSION = 1

    @callback
    def _async_save_and_abort(
        self,
        entry: ConfigEntry,
        reason: str = "reconfigure_successful",
        *,
        data_updates: Mapping[str, Any] | None = None,
        **changes: Any,
    ) -> ConfigFlowResult:
        """Enregistre les réglages, recharge une seule fois et termine.

        L'écouteur de mise à jour recharge déjà l'intégration : on ne le fait nous-mêmes
        que s'il n'est pas là (entrée en erreur) ou si rien n'a changé.
        """
        if data_updates is not None:
            changes["data"] = {**entry.data, **data_updates}
        listening = bool(entry.update_listeners)
        changed = self.hass.config_entries.async_update_entry(entry, **changes)
        if not (changed and listening):
            self.hass.config_entries.async_schedule_reload(entry.entry_id)
        return self.async_abort(reason=reason)

    async def async_step_user(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        if user_input is not None:
            await self.async_set_unique_id(user_input[CONF_TRACKER])
            self._abort_if_unique_id_configured()
            name = user_input.pop(CONF_NAME)
            return self.async_create_entry(title=name, data=user_input)
        schema = vol.Schema(
            {
                vol.Required(CONF_NAME, default=DEFAULT_NAME): str,
                vol.Required(CONF_TRACKER): _tracker_selector(),
                **_options_schema({}),
            }
        )
        return self.async_show_form(step_id="user", data_schema=schema)

    async def async_step_reconfigure(
        self, user_input: dict[str, Any] | None = None
    ) -> ConfigFlowResult:
        """Permet de changer le traceur GPS sans perdre l'historique."""
        entry = self._get_reconfigure_entry()
        if user_input is not None:
            new_tracker = user_input[CONF_TRACKER]
            if new_tracker != entry.unique_id:
                await self.async_set_unique_id(new_tracker)
                self._abort_if_unique_id_configured()
            return self._async_save_and_abort(
                entry,
                unique_id=new_tracker,
                data_updates={CONF_TRACKER: new_tracker},
            )
        schema = vol.Schema(
            {
                vol.Required(
                    CONF_TRACKER, default=entry.data.get(CONF_TRACKER)
                ): _tracker_selector(),
            }
        )
        return self.async_show_form(step_id="reconfigure", data_schema=schema)

    @staticmethod
    @callback
    def async_get_options_flow(config_entry: ConfigEntry) -> OptionsFlow:
        return TourOptionsFlow()


class TourOptionsFlow(OptionsFlow):
    """Options de Ma tournée."""

    async def async_step_init(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        if user_input is not None:
            # Mémoriser explicitement None quand la zone de travail est effacée
            # afin de ne pas retomber sur la valeur initiale de config_entry.data.
            options = dict(user_input)
            # Choisi avec l'entité « Deux-roues utilisé », pas dans ce formulaire.
            if vehicle := self.config_entry.options.get(CONF_VEHICLE):
                options[CONF_VEHICLE] = vehicle
            options[CONF_WORK_ZONE] = user_input.get(CONF_WORK_ZONE) or None
            return self.async_create_entry(data=options)
        values = {**self.config_entry.data, **self.config_entry.options}
        return self.async_show_form(step_id="init", data_schema=vol.Schema(_options_schema(values)))
