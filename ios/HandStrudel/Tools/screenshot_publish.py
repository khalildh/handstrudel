#!/usr/bin/env python3
"""Collects the screenshots of one ScreenshotSuite run and writes the index of a published set.

    screenshot_publish.py collect --bundle <.xcresult> --direct <dir> --device <key> --orientation <o> --out <dir>
    screenshot_publish.py index   --out <dir> --sha <commit> --branch <name> [--run-url <url>] [--baseline <dir>]

collect (macOS only: uses xcresulttool and sips)
    Exports the attachments of the result bundle, keeps the ones named "SHOT-<screen>", and writes each as
    <out>/<screen>__<device>__<orientation>.jpg at half the pixel size. A screen missing from the bundle is
    taken from <direct>/<screen>.png, which the suite also writes.

index (anywhere)
    With Pillow installed, first rewrites the images that carry an EXIF orientation (the landscape ones) so
    that their pixels are upright. Then writes <out>/index.md: the source commit and one row per screen.
    With --baseline (a folder holding the files of the branch ci-screens/iphone-baseline) and Pillow
    installed, every iPhone image is compared with the baseline image of the same name.
"""
import argparse
import datetime
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile

HERE = os.path.dirname(os.path.abspath(__file__))
NAME = re.compile(r"^SHOT-([A-Za-z0-9][A-Za-z0-9-]*)$")
UUID_TAIL = re.compile(r"[-_]\d+[-_][0-9A-Fa-f]{8}(?:-[0-9A-Fa-f]{4}){3}-[0-9A-Fa-f]{12}$")
PUBLISHED = re.compile(r"^(?P<screen>[A-Za-z0-9][A-Za-z0-9-]*)__(?P<device>[a-z0-9]+)__(?P<orientation>[a-z]+)\.jpg$")
# A pixel counts as changed when a channel differs by more than this (JPEG noise stays far below it).
CHANNEL_TOLERANCE = 24
# An image counts as changed when more than this many pixels changed. Zero: the same build draws the same
# pixels, and a changed button colour is only about 0.01% of an image, which a share threshold hid.
PIXEL_COUNT = 0


def run(arguments):
    return subprocess.run(arguments, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)


def exported_shots(bundle):
    """{screen: png path} from the result bundle, or {} when the export is not understood."""
    if not bundle or not os.path.isdir(bundle):
        print("collect: no result bundle at %s" % bundle)
        return {}
    folder = tempfile.mkdtemp(prefix="shots-export-")
    result = run(["xcrun", "xcresulttool", "export", "attachments", "--path", bundle, "--output-path", folder])
    print(result.stdout.strip())
    manifest = os.path.join(folder, "manifest.json")
    if result.returncode != 0 or not os.path.isfile(manifest):
        print("collect: xcresulttool export attachments did not produce a manifest (exit %d)" % result.returncode)
        return {}
    shots = {}
    try:
        for test in json.load(open(manifest, encoding="utf8")):
            for attachment in test.get("attachments", []):
                # The suggested name is "SHOT-<screen>_<n>_<uuid>.png".
                suggested = os.path.splitext(attachment.get("suggestedHumanReadableName") or "")[0]
                match = NAME.match(UUID_TAIL.sub("", suggested))
                exported = attachment.get("exportedFileName")
                if match and exported and os.path.isfile(os.path.join(folder, exported)):
                    shots[match.group(1)] = os.path.join(folder, exported)
    except (ValueError, AttributeError, TypeError) as error:
        print("collect: could not read %s: %s" % (manifest, error))
        return {}
    return shots


def pixel_size(path):
    output = run(["sips", "-g", "pixelWidth", "-g", "pixelHeight", path]).stdout
    width = re.search(r"pixelWidth: (\d+)", output)
    height = re.search(r"pixelHeight: (\d+)", output)
    return (int(width.group(1)), int(height.group(1))) if width and height else None


def collect(arguments):
    shots = exported_shots(arguments.bundle)
    from_bundle = len(shots)
    if arguments.direct and os.path.isdir(arguments.direct):
        for name in sorted(os.listdir(arguments.direct)):
            screen, extension = os.path.splitext(name)
            if extension == ".png" and screen not in shots:
                shots[screen] = os.path.join(arguments.direct, name)
    print("collect: %d screenshots (%d from the result bundle, %d written by the suite)"
          % (len(shots), from_bundle, len(shots) - from_bundle))
    os.makedirs(arguments.out, exist_ok=True)
    written = 0
    for screen, source in sorted(shots.items()):
        size = pixel_size(source)
        if not size:
            print("collect: cannot read %s" % source)
            continue
        target = os.path.join(arguments.out, "%s__%s__%s.jpg" % (screen, arguments.device, arguments.orientation))
        result = run(["sips", "-s", "format", "jpeg", "-s", "formatOptions", "70", "-Z", str(max(size) // 2),
                      source, "--out", target])
        if result.returncode != 0 or not os.path.isfile(target):
            print("collect: sips failed for %s: %s" % (screen, result.stdout.strip()))
            continue
        written += 1
    print("collect: wrote %d images to %s" % (written, arguments.out))
    return 0 if written else 1


def compare(new, old):
    """A short verdict on two image files, or None when Pillow is missing."""
    try:
        from PIL import Image, ImageChops
    except ImportError:
        return None
    a, b = Image.open(new).convert("RGB"), Image.open(old).convert("RGB")
    if a.size != b.size:
        return "size changed (%dx%d, was %dx%d)" % (a.size + b.size)
    red, green, blue = ImageChops.difference(a, b).split()
    largest = ImageChops.lighter(ImageChops.lighter(red, green), blue)
    count = sum(largest.histogram()[CHANNEL_TOLERANCE + 1:])
    if count <= PIXEL_COUNT:
        return "same"
    box = largest.point(lambda v: 255 if v > CHANNEL_TOLERANCE else 0).getbbox()
    return "CHANGED (%d pixels, %.2f%%, in x %d-%d y %d-%d)" % (
        count, count * 100.0 / (a.size[0] * a.size[1]), box[0], box[2], box[1], box[3])


def make_upright(folder):
    """Rewrites every published image that carries an EXIF orientation so that its pixels are upright.

    A simulator screenshot taken in landscape is stored turned, with a tag that says so, and sips keeps
    both. Not every tool reads the tag. Needs Pillow; without it the images stay as they are.
    """
    try:
        from PIL import Image, ImageOps
    except ImportError:
        print("index: Pillow is missing, so landscape images keep their EXIF orientation")
        return
    turned = 0
    for name in sorted(os.listdir(folder)):
        if not PUBLISHED.match(name):
            continue
        path = os.path.join(folder, name)
        with Image.open(path) as image:
            if image.getexif().get(0x0112, 1) in (None, 1):
                continue
            upright = ImageOps.exif_transpose(image).convert("RGB")
        upright.save(path, "JPEG", quality=80)
        turned += 1
    print("index: turned %d images upright" % turned)


def index(arguments):
    make_upright(arguments.out)
    moving = set()
    listing = os.path.join(HERE, "screenshot_nongating.txt")
    if os.path.isfile(listing):
        moving = {line.strip() for line in open(listing, encoding="utf8") if line.strip() and not line.startswith("#")}
    images = {}
    columns = []
    for name in sorted(os.listdir(arguments.out)):
        match = PUBLISHED.match(name)
        if not match:
            continue
        column = (match.group("device"), match.group("orientation"))
        if column not in columns:
            columns.append(column)
        images.setdefault(match.group("screen"), {})[column] = name
    columns.sort(key=lambda column: (not column[0].startswith("iphone"), column[0], column[1] != "portrait"))
    lines = [
        "# HandStrudel screenshots",
        "",
        "- Source branch: `%s`" % arguments.branch,
        "- Source commit: `%s`" % arguments.sha,
        "- Taken: %s" % datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%d %H:%M UTC"),
    ]
    if arguments.run_url:
        lines.append("- CI run: %s" % arguments.run_url)
    lines += [
        "- Images: %d (%d screens)" % (sum(len(row) for row in images.values()), len(images)),
        "",
        "File names are `<screen>__<device>__<orientation>.jpg`, half the simulator's pixel size.",
        "\"iPhone vs baseline\" compares the iPhone image with the one of the same name on the branch",
        "`ci-screens/iphone-baseline`. Screens marked \"moving\" show video, a live stage or an animation, so",
        "they differ from run to run and a change there means nothing by itself.",
        "",
        "| Screen | " + " | ".join("%s %s" % column for column in columns) + " | iPhone vs baseline |",
        "|---|" + "---|" * (len(columns) + 1),
    ]
    changed = []
    for screen in sorted(images):
        row = images[screen]
        verdict = "-"
        phone = row.get(("iphone", "portrait"))
        if phone and arguments.baseline:
            old = os.path.join(arguments.baseline, phone)
            if not os.path.isfile(old):
                verdict = "new (not in the baseline)"
            else:
                verdict = compare(os.path.join(arguments.out, phone), old) or "not compared (Pillow missing)"
            if screen in moving:
                verdict += " (moving)"
            elif verdict.startswith(("CHANGED", "size")):
                changed.append(screen)
        lines.append("| %s | " % screen + " | ".join("yes" if column in row else "MISSING" for column in columns)
                     + " | %s |" % verdict)
    lines.append("")
    if arguments.baseline:
        lines.append("iPhone screens that changed against the baseline (moving screens left out): %s"
                     % (", ".join(changed) if changed else "none"))
        lines.append("")
    open(os.path.join(arguments.out, "index.md"), "w", encoding="utf8").write("\n".join(lines))
    print("\n".join(lines))
    return 0


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    c = commands.add_parser("collect")
    c.add_argument("--bundle")
    c.add_argument("--direct")
    c.add_argument("--device", required=True)
    c.add_argument("--orientation", required=True)
    c.add_argument("--out", required=True)
    i = commands.add_parser("index")
    i.add_argument("--out", required=True)
    i.add_argument("--sha", required=True)
    i.add_argument("--branch", required=True)
    i.add_argument("--run-url")
    i.add_argument("--baseline")
    arguments = parser.parse_args()
    return collect(arguments) if arguments.command == "collect" else index(arguments)


if __name__ == "__main__":
    sys.exit(main())
