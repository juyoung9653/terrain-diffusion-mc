"""CSV inputs and geometry shared by the offline river reports."""
from __future__ import annotations

import csv
import math
from dataclasses import dataclass
from pathlib import Path

EPSILON = 1e-9
Node = tuple[int, int]  # X/Z quantized to sixteenths of a block.


@dataclass(frozen=True)
class Segment:
    x1: float
    z1: float
    y1: float
    w1: float
    x2: float
    z2: float
    y2: float
    w2: float


def _number(row: dict[str, str], name: str, row_number: int) -> float:
    try:
        value = float(row[name])
    except (KeyError, ValueError) as error:
        raise ValueError(f"row {row_number}: invalid or missing {name}") from error
    if not math.isfinite(value):
        raise ValueError(f"row {row_number}: {name} must be finite")
    return value


def read_segments(path: Path) -> list[Segment]:
    with path.open(encoding="utf-8", newline="") as source:
        reader = csv.DictReader(source)
        required = ("x1", "z1", "y1", "w1", "x2", "z2", "y2", "w2")
        if reader.fieldnames is None or any(name not in reader.fieldnames for name in required):
            raise ValueError("CSV header must contain " + ",".join(required))
        result = []
        for row_number, row in enumerate(reader, start=2):
            values = [_number(row, name, row_number) for name in required]
            if values[3] < 0 or values[7] < 0:
                raise ValueError(f"row {row_number}: widths must be nonnegative")
            result.append(Segment(*values))
    return result


def clip_parameters(segment: Segment, bounds: tuple[float, float, float, float]) -> tuple[float, float] | None:
    """Liang-Barsky clip parameters for a closed X/Z rectangle."""
    min_x, min_z, max_x, max_z = bounds
    if not min_x < max_x or not min_z < max_z:
        raise ValueError("bounds require minX < maxX and minZ < maxZ")
    dx, dz = segment.x2 - segment.x1, segment.z2 - segment.z1
    start, end = 0.0, 1.0
    for p, q in ((-dx, segment.x1 - min_x), (dx, max_x - segment.x1),
                 (-dz, segment.z1 - min_z), (dz, max_z - segment.z1)):
        if abs(p) <= EPSILON:
            if q < 0:
                return None
            continue
        value = q / p
        if p < 0:
            if value > end:
                return None
            start = max(start, value)
        else:
            if value < start:
                return None
            end = min(end, value)
    return (start, end) if end >= start else None


def point_at(segment: Segment, t: float) -> tuple[float, float, float, float]:
    return (segment.x1 + (segment.x2 - segment.x1) * t,
            segment.z1 + (segment.z2 - segment.z1) * t,
            segment.y1 + (segment.y2 - segment.y1) * t,
            segment.w1 + (segment.w2 - segment.w1) * t)


def clip_segment(segment: Segment, bounds: tuple[float, float, float, float]) -> Segment | None:
    parameters = clip_parameters(segment, bounds)
    if parameters is None:
        return None
    start, end = parameters
    x1, z1, y1, w1 = point_at(segment, start)
    x2, z2, y2, w2 = point_at(segment, end)
    return Segment(x1, z1, y1, w1, x2, z2, y2, w2)


def _sixteenths(value: float) -> int:
    """Match Java Math.round: floor(value * 16 + 0.5), including negatives."""
    return math.floor(value * 16.0 + .5)


def node_key(x: float, z: float) -> Node:
    return (_sixteenths(x), _sixteenths(z))


def node_json(node: Node) -> dict[str, float]:
    return {"x": node[0] / 16.0, "z": node[1] / 16.0}


def inside_bounds(node: Node, bounds: tuple[float, float, float, float]) -> bool:
    x, z = node[0] / 16.0, node[1] / 16.0
    return bounds[0] <= x <= bounds[2] and bounds[1] <= z <= bounds[3]


def width_bin(width: float) -> str:
    if width < 2: return "lt_2"
    if width < 4: return "2_to_4"
    if width < 8: return "4_to_8"
    if width < 16: return "8_to_16"
    return "ge_16"


def _is_true(value: str) -> bool:
    return value.strip().lower() in {"1", "true", "yes", "y", "on"}


def read_marine_terminals(path: Path) -> dict[Node, bool]:
    """Read NaturalRiverAudit x,z,...,marineWithin32 rows (or legacy x,z,true)."""
    with path.open(encoding="utf-8", newline="") as source:
        reader = csv.DictReader(source)
        required = ("x", "z")
        if reader.fieldnames is None or any(name not in reader.fieldnames for name in required):
            raise ValueError("marine-terminal CSV header must contain x,z and marineWithin32 (or legacy true)")
        flag = "marineWithin32" if "marineWithin32" in reader.fieldnames else "true" if "true" in reader.fieldnames else None
        if flag is None:
            raise ValueError("marine-terminal CSV header must contain marineWithin32 (or legacy true)")
        result: dict[Node, bool] = {}
        for row_number, row in enumerate(reader, start=2):
            key = node_key(_number(row, "x", row_number), _number(row, "z", row_number))
            result[key] = result.get(key, False) or _is_true(row[flag])
    return result
