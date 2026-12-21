"""Capteurs de Ma tournée : aujourd'hui, semaine, mois, tournée en cours et indicateurs."""

from __future__ import annotations

from collections.abc import Callable
from dataclasses import dataclass
from typing import TYPE_CHECKING, Any

from homeassistant.components.sensor import (
    SensorDeviceClass,
    SensorEntity,
    SensorEntityDescription,
    SensorStateClass,
)
from homeassistant.const import UnitOfEnergy, UnitOfLength, UnitOfTime
from homeassistant.core import HomeAssistant
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback
from homeassistant.util import dt as dt_util

from . import TourConfigEntry
from .entity import TourEntity
from .tracker import Totals

if TYPE_CHECKING:
    from . import TourManager

PARALLEL_UPDATES = 0


@dataclass(frozen=True, kw_only=True)
class TourSensorDescription(SensorEntityDescription):
    """Description d'un capteur Ma tournée."""

    value_fn: Callable[[TourManager], float | int | None]
    per_hour_currency: bool = False


def _km(meters: float) -> float:
    return round(meters / 1000, 2)


def _last_trip_value(manager: TourManager, attr: str) -> float | int | None:
    trip = manager.tracker.state.last
    if trip is None:
        return None
    if attr == "distance":
        return _km(trip.distance_m)
    if attr == "duration":
        return round(trip.duration_s(dt_util.utcnow()) / 60)
    return trip.stops


def _current_distance(manager: TourManager) -> float:
    trip = manager.tracker.state.current
    if trip is None:
        return 0.0
    return _km(trip.distance_m)


def _current_duration(manager: TourManager) -> float:
    trip = manager.tracker.state.current
    if trip is None:
        return 0.0
    return round(trip.duration_s(dt_util.utcnow()) / 60, 1)


def _stops_per_hour(totals: Totals) -> float | None:
    if totals.seconds < 60:
        return None
    return round(totals.stops / (totals.seconds / 3600), 2)


def _tips_per_hour(totals: Totals) -> float | None:
    if totals.seconds < 60:
        return None
    return round(totals.tips / (totals.seconds / 3600), 2)


def _distance_per_stop(totals: Totals) -> float | None:
    if totals.stops <= 0:
        return None
    return round((totals.distance_m / 1000) / totals.stops, 2)


SENSORS: tuple[TourSensorDescription, ...] = (
    TourSensorDescription(
        key="distance_aujourdhui",
        device_class=SensorDeviceClass.DISTANCE,
        native_unit_of_measurement=UnitOfLength.KILOMETERS,
        state_class=SensorStateClass.TOTAL,
        suggested_display_precision=1,
        value_fn=lambda m: _km(m.tracker.state.today.distance_m),
    ),
    TourSensorDescription(
        key="temps_dehors_aujourdhui",
        device_class=SensorDeviceClass.DURATION,
        native_unit_of_measurement=UnitOfTime.MINUTES,
        state_class=SensorStateClass.TOTAL,
        suggested_display_precision=0,
        value_fn=lambda m: round(m.tracker.state.today.seconds / 60, 1),
    ),
    TourSensorDescription(
        key="arrets_aujourdhui",
        state_class=SensorStateClass.TOTAL,
        value_fn=lambda m: m.tracker.state.today.stops,
    ),
    TourSensorDescription(
        key="tournees_aujourdhui",
        state_class=SensorStateClass.TOTAL,
        value_fn=lambda m: m.tracker.state.today.trips,
    ),
    TourSensorDescription(
        key="energie_aujourdhui",
        device_class=SensorDeviceClass.ENERGY,
        native_unit_of_measurement=UnitOfEnergy.KILO_WATT_HOUR,
        state_class=SensorStateClass.TOTAL,
        suggested_display_precision=2,
        value_fn=lambda m: round(
            (m.tracker.state.today.distance_m + m.tracker.state.today.commute_distance_m)
            / 1000
            * m.consumption_wh_km
            / 1000,
            3,
        ),
    ),
    TourSensorDescription(
        key="distance_semaine",
        device_class=SensorDeviceClass.DISTANCE,
        native_unit_of_measurement=UnitOfLength.KILOMETERS,
        state_class=SensorStateClass.TOTAL,
        suggested_display_precision=1,
        value_fn=lambda m: _km(m.tracker.state.this_week.distance_m),
    ),
    TourSensorDescription(
        key="temps_dehors_semaine",
        device_class=SensorDeviceClass.DURATION,
        native_unit_of_measurement=UnitOfTime.HOURS,
        state_class=SensorStateClass.TOTAL,
        suggested_display_precision=1,
        value_fn=lambda m: round(m.tracker.state.this_week.seconds / 3600, 2),
    ),
    TourSensorDescription(
        key="pourboires_aujourdhui",
        device_class=SensorDeviceClass.MONETARY,
        state_class=SensorStateClass.TOTAL,
        suggested_display_precision=2,
        value_fn=lambda m: round(m.tracker.state.today.tips, 2),
    ),
    TourSensorDescription(
        key="pourboires_semaine",
        device_class=SensorDeviceClass.MONETARY,
        state_class=SensorStateClass.TOTAL,
        suggested_display_precision=2,
        value_fn=lambda m: round(m.tracker.state.this_week.tips, 2),
    ),
    TourSensorDescription(
        key="distance_mois",
        device_class=SensorDeviceClass.DISTANCE,
        native_unit_of_measurement=UnitOfLength.KILOMETERS,
        state_class=SensorStateClass.TOTAL,
        suggested_display_precision=1,
        value_fn=lambda m: _km(m.tracker.state.this_month.distance_m),
    ),
    TourSensorDescription(
        key="temps_dehors_mois",
        device_class=SensorDeviceClass.DURATION,
        native_unit_of_measurement=UnitOfTime.HOURS,
        state_class=SensorStateClass.TOTAL,
        suggested_display_precision=1,
        value_fn=lambda m: round(m.tracker.state.this_month.seconds / 3600, 2),
    ),
    TourSensorDescription(
        key="arrets_mois",
        state_class=SensorStateClass.TOTAL,
        value_fn=lambda m: m.tracker.state.this_month.stops,
    ),
    TourSensorDescription(
        key="tournees_mois",
        state_class=SensorStateClass.TOTAL,
        value_fn=lambda m: m.tracker.state.this_month.trips,
    ),
    TourSensorDescription(
        key="pourboires_mois",
        device_class=SensorDeviceClass.MONETARY,
        state_class=SensorStateClass.TOTAL,
        suggested_display_precision=2,
        value_fn=lambda m: round(m.tracker.state.this_month.tips, 2),
    ),
    TourSensorDescription(
        key="derniere_tournee_distance",
        device_class=SensorDeviceClass.DISTANCE,
        native_unit_of_measurement=UnitOfLength.KILOMETERS,
        suggested_display_precision=1,
        value_fn=lambda m: _last_trip_value(m, "distance"),
    ),
    TourSensorDescription(
        key="derniere_tournee_duree",
        device_class=SensorDeviceClass.DURATION,
        native_unit_of_measurement=UnitOfTime.MINUTES,
        value_fn=lambda m: _last_trip_value(m, "duration"),
    ),
    TourSensorDescription(
        key="tournee_en_cours_distance",
        device_class=SensorDeviceClass.DISTANCE,
        native_unit_of_measurement=UnitOfLength.KILOMETERS,
        state_class=SensorStateClass.MEASUREMENT,
        suggested_display_precision=2,
        value_fn=_current_distance,
    ),
    TourSensorDescription(
        key="tournee_en_cours_duree",
        device_class=SensorDeviceClass.DURATION,
        native_unit_of_measurement=UnitOfTime.MINUTES,
        state_class=SensorStateClass.MEASUREMENT,
        suggested_display_precision=0,
        value_fn=_current_duration,
    ),
    TourSensorDescription(
        key="arrets_par_heure",
        native_unit_of_measurement="stops/h",
        state_class=SensorStateClass.MEASUREMENT,
        suggested_display_precision=1,
        value_fn=lambda m: _stops_per_hour(m.tracker.state.this_month),
    ),
    TourSensorDescription(
        key="pourboires_par_heure",
        state_class=SensorStateClass.MEASUREMENT,
        suggested_display_precision=2,
        per_hour_currency=True,
        value_fn=lambda m: _tips_per_hour(m.tracker.state.this_month),
    ),
    TourSensorDescription(
        key="distance_moyenne_livraison",
        device_class=SensorDeviceClass.DISTANCE,
        native_unit_of_measurement=UnitOfLength.KILOMETERS,
        state_class=SensorStateClass.MEASUREMENT,
        suggested_display_precision=2,
        value_fn=lambda m: _distance_per_stop(m.tracker.state.this_month),
    ),
)


COMMUTE_SENSORS: tuple[TourSensorDescription, ...] = (
    TourSensorDescription(
        key="trajet_distance_aujourdhui",
        device_class=SensorDeviceClass.DISTANCE,
        native_unit_of_measurement=UnitOfLength.KILOMETERS,
        state_class=SensorStateClass.TOTAL,
        suggested_display_precision=1,
        value_fn=lambda m: _km(m.tracker.state.today.commute_distance_m),
    ),
    TourSensorDescription(
        key="trajet_temps_aujourdhui",
        device_class=SensorDeviceClass.DURATION,
        native_unit_of_measurement=UnitOfTime.MINUTES,
        state_class=SensorStateClass.TOTAL,
        suggested_display_precision=0,
        value_fn=lambda m: round(m.tracker.state.today.commute_seconds / 60, 1),
    ),
    TourSensorDescription(
        key="trajet_distance_semaine",
        device_class=SensorDeviceClass.DISTANCE,
        native_unit_of_measurement=UnitOfLength.KILOMETERS,
        state_class=SensorStateClass.TOTAL,
        suggested_display_precision=1,
        value_fn=lambda m: _km(m.tracker.state.this_week.commute_distance_m),
    ),
    TourSensorDescription(
        key="trajet_distance_mois",
        device_class=SensorDeviceClass.DISTANCE,
        native_unit_of_measurement=UnitOfLength.KILOMETERS,
        state_class=SensorStateClass.TOTAL,
        suggested_display_precision=1,
        value_fn=lambda m: _km(m.tracker.state.this_month.commute_distance_m),
    ),
)


async def async_setup_entry(
    hass: HomeAssistant,
    entry: TourConfigEntry,
    async_add_entities: AddConfigEntryEntitiesCallback,
) -> None:
    """Configure les capteurs de Ma tournée."""
    manager = entry.runtime_data
    descriptions = SENSORS + (COMMUTE_SENSORS if manager.work_zone else ())
    async_add_entities(TourSensor(manager, d) for d in descriptions)


class TourSensor(TourEntity, SensorEntity):
    """Capteur de statistique ou d'indicateur Ma tournée."""

    entity_description: TourSensorDescription

    def __init__(self, manager: TourManager, description: TourSensorDescription) -> None:
        super().__init__(manager, description.key)
        self.entity_description = description

    @property
    def native_value(self) -> float | int | None:
        return self.entity_description.value_fn(self.manager)

    @property
    def native_unit_of_measurement(self) -> str | None:
        if self.entity_description.per_hour_currency:
            return f"{self.hass.config.currency}/h" if self.hass else None
        if self.entity_description.device_class == SensorDeviceClass.MONETARY:
            return self.hass.config.currency if self.hass else None
        return self.entity_description.native_unit_of_measurement

    @property
    def extra_state_attributes(self) -> dict[str, Any] | None:
        key = self.entity_description.key
        state = self.manager.tracker.state
        if key.startswith("derniere_tournee"):
            trip = state.last
            if trip is None:
                return None
            return {"depart": trip.start, "retour": trip.end, "arrets": trip.stops}
        if key == "arrets_par_heure":
            return {
                "today": _stops_per_hour(state.today),
                "week": _stops_per_hour(state.this_week),
                "month": _stops_per_hour(state.this_month),
            }
        if key == "pourboires_par_heure":
            return {
                "today": _tips_per_hour(state.today),
                "week": _tips_per_hour(state.this_week),
                "month": _tips_per_hour(state.this_month),
            }
        if key == "distance_moyenne_livraison":
            return {
                "today": _distance_per_stop(state.today),
                "week": _distance_per_stop(state.this_week),
                "month": _distance_per_stop(state.this_month),
            }
        return None
