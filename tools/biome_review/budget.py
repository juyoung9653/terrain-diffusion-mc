"""Persist each biome task's review budget across captures and rebuilt candidates."""
from __future__ import annotations

import hashlib
import json
from pathlib import Path
import re

LIMIT = 3
HISTORY = Path(__file__).resolve().parents[2] / "build/biome-review-history"


def task_id(plan: dict) -> str:
    if "reviewTask" not in plan:
        # Older captures predate named tasks. Keep their attempts, even when
        # revisions changed the biome/window list, bundle name, or build.
        if type(plan.get("seed")) is not int:
            raise ValueError("Biome review plans need a reviewTask or legacy integer seed")
        return f"legacy-seed-{plan['seed']}"
    task = plan["reviewTask"]
    if not isinstance(task, str) or not re.fullmatch(r"[a-z0-9][a-z0-9_-]{0,79}", task):
        raise ValueError("reviewTask must be a stable lowercase task ID (1-80 characters)")
    return task


def scope(plan: dict) -> dict | None:
    value = plan.get("reviewScope")
    if value is None:
        return None
    if not isinstance(value, dict) or set(value) != {"schema", "id", "roundLimit", "criteria", "baseline"}:
        raise ValueError("reviewScope must contain exactly schema, id, roundLimit, criteria, baseline")
    if value["schema"] != 1 or not isinstance(value["id"], str) or not re.fullmatch(r"[a-z0-9][a-z0-9_-]{0,79}", value["id"]):
        raise ValueError("reviewScope needs schema 1 and a stable lowercase id")
    if type(value["roundLimit"]) is not int or not 1 <= value["roundLimit"] <= 2:
        raise ValueError("scoped biome review limit must be 1 or 2")
    criteria, ids = value["criteria"], set()
    if not isinstance(criteria, list) or not criteria:
        raise ValueError("reviewScope needs one or more criteria")
    for criterion in criteria:
        if (not isinstance(criterion, dict) or not {"id", "siteIds", "description", "acceptance"}.issubset(criterion)
                or not isinstance(criterion["id"], str) or not re.fullmatch(r"[a-z0-9][a-z0-9_-]{0,79}", criterion["id"])
                or criterion["id"] in ids or not isinstance(criterion["siteIds"], list) or not criterion["siteIds"]
                or any(not isinstance(site, str) or not site for site in criterion["siteIds"])
                or any(not isinstance(criterion[key], str) or not criterion[key].strip() for key in ("description", "acceptance"))):
            raise ValueError("reviewScope criterion is malformed")
        ids.add(criterion["id"])
    baseline = value["baseline"]
    if (not isinstance(baseline, dict) or set(baseline) != {"bundleSha256", "artifactSha256", "sourceFingerprint", "facts"}
            or any(not isinstance(baseline.get(key), str) or not re.fullmatch(r"[0-9a-f]{64}", baseline[key])
                   for key in ("bundleSha256", "artifactSha256", "sourceFingerprint"))
            or not isinstance(baseline["facts"], dict) or set(baseline["facts"]) != {"path", "sha256"}
            or not isinstance(baseline["facts"].get("path"), str)
            or not isinstance(baseline["facts"].get("sha256"), str)
            or not re.fullmatch(r"[0-9a-f]{64}", baseline["facts"]["sha256"])):
        raise ValueError("reviewScope baseline must bind exact bundle, artifact, sources and facts")
    return value


def scope_identity(plan: dict) -> str | None:
    value = scope(plan)
    return None if value is None else hashlib.sha256(json.dumps(value, sort_keys=True, separators=(",", ":")).encode()).hexdigest()


def _digest(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def limit(plan: dict, history: Path = HISTORY) -> int:
    value = scope(plan)
    if value is None:
        return LIMIT
    base = value["roundLimit"]
    directory = history / ("task-" + task_id(plan))
    extension = directory / "one-additional-round.json"
    if not extension.exists():
        return base
    granted = json.loads(extension.read_text(encoding="utf-8"))
    prior = directory / f"round-{base}.json"
    if (granted.get("reviewTask") != task_id(plan) or granted.get("scopeIdentity") != scope_identity(plan)
            or granted.get("additionalRound") != base + 1 or not granted.get("authorization")
            or granted.get("priorSlotSha256") != _digest(prior)
            or granted.get("priorReviewSha256") != _digest(Path(granted["priorReview"]))
            or granted.get("priorHistorySha256") != _digest(Path(granted["priorHistory"]))):
        raise ValueError("Invalid authorization for an additional review round")
    return base + 1


def authorize_one_more(plan: dict, prior_review: Path, authorization: str, history: Path = HISTORY) -> Path:
    """Record one explicit extension against the completed final round of an unchanged scope."""
    frozen = scope(plan)
    if not frozen or not authorization.strip():
        raise ValueError("An additional round needs an explicit authorization and an existing frozen scope")
    task = task_id(plan)
    base = frozen["roundLimit"]
    directory = history / ("task-" + task)
    if not all((directory / f"round-{n}.json").is_file() for n in range(1, base + 1)):
        raise ValueError("The original review budget has not yet been used")
    identity = scope_identity(plan)
    slot = directory / f"round-{base}.json"
    last_slot = json.loads(slot.read_text(encoding="utf-8"))
    prior_review = prior_review.resolve()
    review = json.loads(prior_review.read_text(encoding="utf-8"))
    marker = Path(review["historyPath"]).resolve()
    record = json.loads(marker.read_text(encoding="utf-8"))
    if (load_scope_identity(history / task / "scope.json") != identity
            or last_slot.get("scopeIdentity") != identity or last_slot.get("round") != base
            or review.get("kind") != "independent-biome-review" or review.get("reviewTask") != task
            or review.get("reviewRound") != base or review.get("completion") != "complete"
            or review.get("processExit") != 0 or review.get("interrupted") is not False
            or marker.parent != history.resolve() or _digest(marker) != review.get("historySha256")
            or record.get("reviewTask") != task or record.get("reviewRound") != base
            or Path(record["outputPath"]).resolve() != prior_review.parent
            or record.get("semanticEvidenceIdentity") != last_slot.get("semanticEvidenceIdentity")
            or review.get("semanticEvidenceIdentity") != record.get("semanticEvidenceIdentity")):
        raise ValueError("Additional review must retain the completed last round and its frozen scope")
    target = directory / "one-additional-round.json"
    grant = dict(reviewTask=task, scopeIdentity=identity, additionalRound=base + 1,
                 authorization=authorization, priorSlotSha256=_digest(slot),
                 priorReview=str(prior_review), priorReviewSha256=_digest(prior_review),
                 priorHistory=str(marker), priorHistorySha256=_digest(marker))
    with target.open("x", encoding="utf-8") as stream:
        json.dump(grant, stream, ensure_ascii=False, indent=2)
    return target


def _legacy_count(task: str, history: Path) -> int:
    if not task.startswith("legacy-seed-"):
        return 0
    count = 0
    for marker in history.glob("*.json"):
        old = json.loads(marker.read_text(encoding="utf-8"))
        if "reviewTask" in old:
            continue  # New attempts already have a numbered slot.
        bundle = json.loads(Path(old["bundlePath"]).read_text(encoding="utf-8"))
        plan = json.loads(Path(bundle["plan"]["path"]).read_text(encoding="utf-8"))
        count += task_id(plan) == task
    return count


def slots(plan: dict, history: Path):
    task = task_id(plan)
    directory = history / ("task-" + task)
    old = _legacy_count(task, history)
    if "reviewTask" not in plan and not old:
        raise ValueError("New biome review tasks must set a stable reviewTask in the plan")
    for number in range(1 + old, limit(plan, history) + 1):
        yield number, directory / f"round-{number}.json"


def exhausted(plan: dict, history: Path) -> ValueError:
    return ValueError(f"Biome review limit ({limit(plan, history)} total rounds) reached for {task_id(plan)}. "
                      "Stop; report resolved and outstanding findings. No further automatic review.")


def check_budget(plan: dict, history: Path = HISTORY) -> None:
    scoped = scope_identity(plan)
    marker = history / task_id(plan) / "scope.json"
    if marker.exists() and (not scoped or load_scope_identity(marker) != scoped):
        raise ValueError("reviewScope changed after its first attempted round")
    if not any(not path.exists() for _, path in slots(plan, history)):
        raise exhausted(plan, history)


def claim_round(plan: dict, history: Path, identity: str) -> tuple[int, Path]:
    scoped = scope_identity(plan)
    directory = history / task_id(plan)
    directory.mkdir(parents=True, exist_ok=True)
    marker = directory / "scope.json"
    if scoped:
        marker_value = {"scopeIdentity": scoped, "scope": scope(plan)}
        try:
            with marker.open("x", encoding="utf-8") as scope_stream:
                json.dump(marker_value, scope_stream, ensure_ascii=False, indent=2)
        except FileExistsError:
            if load_scope_identity(marker) != scoped:
                raise ValueError("reviewScope changed after its first attempted round")
    for number, path in slots(plan, history):
        path.parent.mkdir(parents=True, exist_ok=True)
        try:
            stream = path.open("x", encoding="utf-8")
        except FileExistsError:
            continue
        with stream:
            json.dump({"round": number, "semanticEvidenceIdentity": identity, "scopeIdentity": scoped}, stream)
        return number, path
    raise exhausted(plan, history)


def load_scope_identity(marker: Path) -> str | None:
    try:
        value = json.loads(marker.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as error:
        raise ValueError("scoped review history marker is malformed") from error
    identity = value.get("scopeIdentity") if isinstance(value, dict) else None
    if not isinstance(identity, str) or not re.fullmatch(r"[0-9a-f]{64}", identity):
        raise ValueError("scoped review history marker is malformed")
    return identity


if __name__ == "__main__":
    import argparse
    parser = argparse.ArgumentParser(description="Record an explicitly authorized extra round for an exhausted scope")
    parser.add_argument("--plan", type=Path, required=True)
    parser.add_argument("--prior-review", type=Path, required=True)
    parser.add_argument("--authorization", required=True)
    args = parser.parse_args()
    print(authorize_one_more(json.loads(args.plan.read_text(encoding="utf-8")), args.prior_review, args.authorization))
