#!/usr/bin/env python3
"""Checks the hand-maintained Xcode project. Runs anywhere Python 3 runs (no Xcode needed).

    python3 ios/HandStrudel/Tools/check_pbxproj.py

Fails with a list when:
  * an object id is defined twice;
  * a build file, group child or build phase entry points to an id that does not exist;
  * a Swift file reference is in no group, or in more than one;
  * a Swift file in a group does not exist on disk;
  * a .swift file under HandStrudel/, HandStrudelTests/ or HandStrudelUITests/ is not in exactly one
    Sources phase of the matching target;
  * a file named App/ContentView+*.swift declares a stored property inside `extension ContentView`
    (Swift refuses that, and the only compiler is CI).
"""
import os
import re
import sys
from collections import Counter

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))  # ios/HandStrudel
PBX = os.path.join(ROOT, "HandStrudel.xcodeproj", "project.pbxproj")
ID = r"[0-9A-Z]{16,32}"
TARGET_OF_FOLDER = {"HandStrudel": "HandStrudel", "HandStrudelTests": "HandStrudelTests",
                    "HandStrudelUITests": "HandStrudelUITests"}
WRAPPERS = ("@State", "@StateObject", "@ObservedObject", "@EnvironmentObject", "@Environment", "@AppStorage",
            "@SceneStorage", "@Binding", "@FocusState", "@GestureState", "@Namespace", "@Published")


def section(text, name):
    m = re.search(r"/\* Begin %s section \*/\n(.*?)/\* End %s section \*/" % (name, name), text, flags=re.S)
    return m.group(1) if m else ""


def main():
    text = open(PBX, encoding="utf8").read()
    problems = []

    defined = re.findall(r"^\t\t(%s)(?: /\*.*?\*/)? = \{" % ID, text, flags=re.M)
    for object_id, count in Counter(defined).items():
        if count > 1:
            problems.append("object id defined %d times: %s" % (count, object_id))
    known = set(defined)

    # Every id followed by a comment, or used as a value, must be defined.
    used = set(re.findall(r"\b(%s) /\*" % ID, text)) | set(re.findall(r"= (%s);" % ID, text))
    for object_id in sorted(used - known):
        problems.append("reference to an id that is not defined: %s" % object_id)

    file_refs = {}
    for m in re.finditer(r"^\t\t(%s) /\* (.*?) \*/ = \{isa = PBXFileReference;(.*?)\};$" % ID,
                         section(text, "PBXFileReference"), flags=re.M):
        path = re.search(r'path = "?([^";]+)"?;', m.group(3))
        file_refs[m.group(1)] = path.group(1) if path else m.group(2)

    build_files = {}
    for m in re.finditer(r"^\t\t(%s) /\* .*? \*/ = \{isa = PBXBuildFile;(.*?)\};$" % ID,
                         section(text, "PBXBuildFile"), flags=re.M):
        ref = re.search(r"fileRef = (%s)" % ID, m.group(2))
        build_files[m.group(1)] = ref.group(1) if ref else None

    # Groups: id -> (path, children)
    groups = {}
    for m in re.finditer(r"^\t\t(%s)(?: /\* (.*?) \*/)? = \{\n\t\t\tisa = PBXGroup;\n\t\t\tchildren = \(\n(.*?)\t\t\t\);\n(.*?)^\t\t\};"
                         % ID, section(text, "PBXGroup"), flags=re.M | re.S):
        path = re.search(r'^\t\t\tpath = "?([^";]+)"?;', m.group(4), flags=re.M)
        groups[m.group(1)] = (path.group(1) if path else None, re.findall(r"^\t\t\t\t(%s)" % ID, m.group(3), flags=re.M))

    # Path on disk of every file reference, by walking the groups from the top.
    parent = {}
    for group_id, (_, children) in groups.items():
        for child in children:
            parent.setdefault(child, []).append(group_id)

    def disk_path(object_id):
        parts = []
        current = object_id
        while current in parent:
            current = parent[current][0]
            if groups[current][0]:
                parts.append(groups[current][0])
        return os.path.join(*reversed(parts), file_refs[object_id]) if parts else file_refs[object_id]

    swift_refs = {i: p for i, p in file_refs.items() if p.endswith(".swift")}
    on_disk_by_ref = {}
    for object_id, name in swift_refs.items():
        owners = parent.get(object_id, [])
        if len(owners) != 1:
            problems.append("%s is a child of %d groups (must be 1)" % (name, len(owners)))
            continue
        relative = disk_path(object_id)
        on_disk_by_ref[object_id] = relative
        if not os.path.isfile(os.path.join(ROOT, relative)):
            problems.append("file reference points to a missing file: %s" % relative)

    # Sources phase of each target.
    phases = {}
    for m in re.finditer(r"^\t\t(%s) /\* Sources \*/ = \{\n\t\t\tisa = PBXSourcesBuildPhase;.*?files = \(\n(.*?)\t\t\t\);" % ID,
                         text, flags=re.M | re.S):
        phases[m.group(1)] = re.findall(r"^\t\t\t\t(%s)" % ID, m.group(2), flags=re.M)
    target_sources = {}
    for m in re.finditer(r"^\t\t%s /\* (.*?) \*/ = \{\n\t\t\tisa = PBXNativeTarget;.*?buildPhases = \(\n(.*?)\t\t\t\);" % ID,
                         section(text, "PBXNativeTarget"), flags=re.M | re.S):
        files = []
        for phase_id in re.findall(r"^\t\t\t\t(%s)" % ID, m.group(2), flags=re.M):
            for build_id in phases.get(phase_id, []):
                ref = build_files.get(build_id)
                if ref is None:
                    problems.append("target %s: build file %s has no file reference" % (m.group(1), build_id))
                elif ref in on_disk_by_ref:
                    files.append(on_disk_by_ref[ref])
        target_sources[m.group(1)] = files

    for folder, target in TARGET_OF_FOLDER.items():
        compiled = Counter(target_sources.get(target, []))
        for directory, _, names in os.walk(os.path.join(ROOT, folder)):
            for name in names:
                if not name.endswith(".swift"):
                    continue
                relative = os.path.relpath(os.path.join(directory, name), ROOT)
                if compiled[relative] != 1:
                    problems.append("%s is compiled %d times by target %s (must be 1)" % (relative, compiled[relative], target))
        for relative, count in compiled.items():
            if not relative.startswith(folder + os.sep):
                problems.append("target %s compiles a file outside %s/: %s" % (target, folder, relative))

    # Stored properties in ContentView extensions.
    app_dir = os.path.join(ROOT, "HandStrudel", "App")
    for name in sorted(os.listdir(app_dir)) if os.path.isdir(app_dir) else []:
        if not (name.startswith("ContentView+") and name.endswith(".swift")):
            continue
        inside = False
        for number, line in enumerate(open(os.path.join(app_dir, name), encoding="utf8"), 1):
            if re.match(r"^extension ContentView\b", line):
                inside = True
                continue
            if inside and line.startswith("}"):
                inside = False
                continue
            # Members of the extension are indented by exactly four spaces.
            if not inside or not re.match(r"^ {4}\S", line):
                continue
            body = line.strip()
            if body.startswith(WRAPPERS) and not body.startswith("@ViewBuilder"):
                problems.append("%s:%d: property wrapper in an extension of ContentView: %s" % (name, number, body))
            elif re.match(r"^(?:(?:private|fileprivate|internal|public)\s+)?(?:let|var)\s", body) \
                    and "static" not in body and "=" in body and "{" not in body:
                problems.append("%s:%d: stored property in an extension of ContentView: %s" % (name, number, body))

    if problems:
        print("project.pbxproj check failed (%d):" % len(problems))
        for problem in problems:
            print("  - " + problem)
        return 1
    print("project.pbxproj check passed: %d objects, %s" % (
        len(known), ", ".join("%s %d" % (t, len(f)) for t, f in sorted(target_sources.items()) if f)))
    return 0


sys.exit(main())
