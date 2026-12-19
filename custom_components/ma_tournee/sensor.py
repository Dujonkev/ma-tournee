"""Capteurs de Ma tournée : aujourd'hui, semaine, mois, dernière tournée."""

from __future__ import annotations

from collections.abc import Callable
from dataclasses import dataclass
from typing import Any

from homeassistant.components.sensor import (
    SensorDeviceClass,
    SensorEntity,
    SensorEntityDescription,
    SensorStateClass,
)
from homeassistant.const import UnitOfEnergy, UnitOfLength, UnitOfTime
from homeassistant.util import dt as dt_util

from .entity import TourEntity

PARALLEL_UPDATES = 0


@dataclass(frozen=True, kw_only=True)
class TourSensorDescription(SensorEntityDescription):
    value_fn: Callable[[Any], float | int | None]


def _km(m: float) -> float:
    return round(m / 1000, 2)


def _last_trip_value(manager, attr: str):
    trip = manager.tracker.state.last
    if trip is None:
        return None
    if attr == "distance":
        return _km(trip.distance_m)
    if attr == "duration":
        return round(trip.duration_s(dt_util.utcnow()) / 60)
    return trip.stops


SENSORS: tuple[TourSensorDescription, ...] = (
    TourSensorDescription(
        key="distance_aujourdhui",
        device_class=SensorDeviceClass.DISTANCE,
        native_unit_of_measurement=UnitOfLength.KILOMETERS,
        state_class=SensorStateClass.TOTAL_INCREASING,
        suggested_display_precision=1,
        value_fn=lambda m: _km(m.tracker.state.today.distance_m),
    ),
    TourSensorDescription(
        key="temps_dehors_aujourdhui",
        device_class=SensorDeviceClass.DURATION,
        native_unit_of_measurement=UnitOfTime.MINUTES,
        state_class=SensorStateClass.TOTAL_INCREASING,
        suggested_display_precision=0,
        value_fn=lambda m: round(m.tracker.state.today.seconds / 60, 1),
    ),
    TourSensorDescription(
        key="arrets_aujourdhui",
        state_class=SensorStateClass.TOTAL_INCREASING,
        value_fn=lambda m: m.tracker.state.today.stops,
    ),
    TourSensorDescription(
        key="tournees_aujourdhui",
        state_class=SensorStateClass.TOTAL_INCREASING,
        value_fn=lambda m: m.tracker.state.today.trips,
    ),
    TourSensorDescription(
        key="energie_aujourdhui",
        device_class=SensorDeviceClass.ENERGY,
        native_unit_of_measurement=UnitOfEnergy.KILO_WATT_HOUR,
        state_class=SensorStateClass.TOTAL_INCREASING,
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
        state_class=SensorStateClass.TOTAL_INCREASING,
        suggested_display_precision=1,
        value_fn=lambda m: _km(m.tracker.state.this_week.distance_m),
    ),
    TourSensorDescription(
        key="temps_dehors_semaine",
        device_class=SensorDeviceClass.DURATION,
        native_unit_of_measurement=UnitOfTime.HOURS,
        state_class=SensorStateClass.TOTAL_INCREASING,
        suggested_display_precision=1,
        value_fn=lambda m: round(m.tracker.state.this_week.seconds / 3600, 2),
    ),
    TourSensorDescription(
        key="pourboires_aujourdhui",
        device_class=SensorDeviceClass.MONETARY,
        suggested_display_precision=2,
        value_fn=lambda m: round(m.tracker.state.today.tips, 2),
    ),
    TourSensorDescription(
        key="pourboires_semaine",
        device_class=SensorDeviceClass.MONETARY,
        suggested_display_precision=2,
        value_fn=lambda m: round(m.tracker.state.this_week.tips, 2),
    ),
    TourSensorDescription(
        key="distance_mois",
        device_class=SensorDeviceClass.DISTANCE,
        native_unit_of_measurement=UnitOfLength.KILOMETERS,
        state_class=SensorStateClass.TOTAL_INCREASING,
        suggested_display_precision=1,
        value_fn=lambda m: _km(m.tracker.state.this_month.distance_m),
    ),
    TourSensorDescription(
        key="temps_dehors_mois",
        device_class=SensorDeviceClass.DURATION,
        native_unit_of_measurement=UnitOfTime.HOURS,
        state_class=SensorStateClass.TOTAL_INCREASING,
        suggested_display_precision=1,
        value_fn=lambda m: round(m.tracker.state.this_month.seconds / 3600, 2),
    ),
    TourSensorDescription(
        key="arrets_mois",
        state_class=SensorStateClass.TOTAL_INCREASING,
        value_fn=lambda m: m.tracker.state.this_month.stops,
    ),
    TourSensorDescription(
        key="tournees_mois",
        state_class=SensorStateClass.TOTAL_INCREASING,
        value_fn=lambda m: m.tracker.state.this_month.trips,
    ),
    TourSensorDescription(
        key="pourboires_mois",
        device_class=SensorDeviceClass.MONETARY,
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
)


COMMUTE_SENSORS: tuple[TourSensorDescription, ...] = (
    TourSensorDescription(
        key="trajet_distance_aujourdhui",
        device_class=SensorDeviceClass.DISTANCE,
        native_unit_of_measurement=UnitOfLength.KILOMETERS,
        state_class=SensorStateClass.TOTAL_INCREASING,
        suggested_display_precision=1,
        value_fn=lambda m: _km(m.tracker.state.today.commute_distance_m),
    ),
    TourSensorDescription(
        key="trajet_temps_aujourdhui",
        device_class=SensorDeviceClass.DURATION,
        native_unit_of_measurement=UnitOfTime.MINUTES,
        state_class=SensorStateClass.TOTAL_INCREASING,
        suggested_display_precision=0,
        value_fn=lambda m: round(m.tracker.state.today.commute_seconds / 60, 1),
    ),
    TourSensorDescription(
        key="trajet_distance_semaine",
        device_class=SensorDeviceClass.DISTANCE,
        native_unit_of_measurement=UnitOfLength.KILOMETERS,
        state_class=SensorStateClass.TOTAL_INCREASING,
        suggested_display_precision=1,
        value_fn=lambda m: _km(m.tracker.state.this_week.commute_distance_m),
    ),
    TourSensorDescription(
        key="trajet_distance_mois",
        device_class=SensorDeviceClass.DISTANCE,
        native_unit_of_measurement=UnitOfLength.KILOMETERS,
        state_class=SensorStateClass.TOTAL_INCREASING,
        suggested_display_precision=1,
        value_fn=lambda m: _km(m.tracker.state.this_month.commute_distance_m),
    ),
)


async def async_setup_entry(hass, entry, async_add_entities) -> None:
    manager = entry.runtime_data
    descriptions = SENSORS + (COMMUTE_SENSORS if manager.work_zone else ())
    async_add_entities(TourSensor(manager, d) for d in descriptions)


class TourSensor(TourEntity, SensorEntity):
    entity_description: TourSensorDescription

    def __init__(self, manager, description: TourSensorDescription) -> None:
        super().__init__(manager, description.key)
        self.entity_description = description

    @property
    def native_value(self):
        return self.entity_description.value_fn(self.manager)

    @property
    def native_unit_of_measurement(self) -> str | None:
        if self.entity_description.device_class == SensorDeviceClass.MONETARY:
            return self.hass.config.currency if self.hass else None
        return self.entity_description.native_unit_of_measurement

    @property
    def extra_state_attributes(self) -> dict[str, Any] | None:
        if not self.entity_description.key.startswith("derniere_tournee"):
            return None
        trip = self.manager.tracker.state.last
        if trip is None:
            return None
        return {"depart": trip.start, "retour": trip.end, "arrets": trip.stops}
