"""Present native candidate photos and record the player's explicit decision."""
import argparse
import json
from pathlib import Path

from .contract import ROOT, _validate_bundle, checked_file, digest, file_ref, load
from .gallery import paired_views, write_gallery


def write_new(path, data):
    with path.open("x", encoding="utf-8") as stream:
        json.dump(data, stream, ensure_ascii=False, indent=2)


def selected_images(bundle, ids):
    images = {image["id"]: image for image in bundle["images"]}
    if not ids or len(set(ids)) != len(ids) or any(key not in images for key in ids):
        raise ValueError("Select distinct original native photographs")
    selected = [images[key] for key in ids]
    if not set(bundle["requiredBiomes"]).issubset({image["biome"] for image in selected}):
        raise ValueError("Include a representative photograph of every required biome")
    return selected


def present(bundle_path, output, ids, labels, font_path=None):
    bundle = _validate_bundle(bundle_path, ROOT, historical_source=None)
    if not ids:
        ids = paired_views(bundle["images"])
    images = selected_images(bundle, ids)
    labels = labels or [image["biome"].split(":")[-1].split("/")[-1] for image in images]
    if len(labels) != len(images):
        raise ValueError("Supply one caption per selected photo")
    output = output.resolve()
    if not output.is_relative_to(ROOT):
        raise ValueError("Save the player review in this checkout")
    output.mkdir(parents=True)
    gallery = output / "photos.html"
    write_gallery(gallery, images, labels)
    pending = output / "photos.json"
    write_new(pending, dict(kind="player-biome-photos", schema=2, bundle=file_ref(bundle_path),
                            gallery=file_ref(gallery), imageIds=ids, captions=labels))
    return pending


def validate_player_review(path, row, root, artifact, historical):
    if (row.get("kind") != "player-biome-review" or row.get("schema") != 1
            or row.get("verdict") != "pass" or not isinstance(row.get("playerReply"), str)
            or not row["playerReply"].strip()):
        raise ValueError("Explicit player approval of these photos is required")
    photos = load(checked_file(row.get("photos"), root))
    if photos.get("kind") != "player-biome-photos" or photos.get("schema") not in (1, 2):
        raise ValueError("Missing player photo selection")
    checked_file(photos.get("sheet" if photos["schema"] == 1 else "gallery"), root)
    bundle_path = checked_file(photos.get("bundle"), root)
    if photos["bundle"] != {"path": row.get("bundlePath"), "sha256": row.get("bundleSha256")}:
        raise ValueError("Player approval refers to different photos")
    bundle = _validate_bundle(bundle_path, root, historical_source=row["sourceFingerprint"] if historical else None)
    selected_images(bundle, photos["imageIds"])
    if (row.get("artifactSha256") != bundle["artifactSha256"] or row.get("sourceFingerprint") != bundle["sourceFingerprint"]
            or artifact is not None and artifact != row["artifactSha256"]):
        raise ValueError("Player approval does not match the release artifact")
    return dict(file_ref(path), artifactSha256=row["artifactSha256"], sourceFingerprint=row["sourceFingerprint"],
                verdict="pass")


def approve(photos_path, reply):
    photos = load(photos_path)
    bundle = load(checked_file(photos.get("bundle"), ROOT))
    path = photos_path.resolve().with_name("player-review.json")
    row = dict(schema=1, kind="player-biome-review", verdict="pass", photos=file_ref(photos_path),
               playerReply=reply, sourceFingerprint=bundle["sourceFingerprint"], artifactSha256=bundle["artifactSha256"],
               bundlePath=photos["bundle"]["path"], bundleSha256=photos["bundle"]["sha256"])
    # Validate the underlying material before publishing the decision.
    validate_player_review(photos_path, row, ROOT, bundle["artifactSha256"], False)
    write_new(path, row)
    return path


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    sub = cli.add_subparsers(dest="action", required=True)
    show = sub.add_parser("present")
    show.add_argument("bundle", type=Path)
    show.add_argument("output", type=Path)
    show.add_argument("--image", action="append")
    show.add_argument("--caption", action="append")
    show.add_argument("--font", type=Path)
    accept = sub.add_parser("approve")
    accept.add_argument("photos", type=Path)
    accept.add_argument("--reply", required=True)
    args = cli.parse_args()
    if args.action == "present":
        print(present(args.bundle, args.output, args.image, args.caption, args.font))
    else:
        print(approve(args.photos, args.reply))
