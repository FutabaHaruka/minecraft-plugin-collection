import argparse
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import struct
import subprocess
import tomllib
import xml.etree.ElementTree as ET
from zipfile import BadZipFile, ZipFile


PROJECTS = {
    "BreedConsumeControl": ("BreedConsumeControl", "cn.licry.breedconsume.BreedConsumePlugin", 8),
    "CrownControl": ("CrownControl", "cn.licry.crowncontrol.CrownControlPlugin", 8),
    "FakeCreativeGuard": ("FakeCreativeGuard", "cn.licry.fakecreativeguard.FakeCreativeGuard", 8),
    "HarukaExchange": ("harukaexchange", "HarukaEdit.exchange.HarukaExchange", 8),
    "ImmortalersDelightRecipeFix": (
        "immortalers_delight_recipe_fix",
        "com.wangzhu.immortalersdelightfix.ImmortalersDelightRecipeFix",
        17,
    ),
    "MintControl": ("MintControl", "cn.licry.mintcontrol.MintControlPlugin", 8),
}
MIT_LICENSE_FILES = {"CrownControl", "MintControl"}
FORGE_PROJECT = "ImmortalersDelightRecipeFix"
PUBLISHABLE = MIT_LICENSE_FILES | {FORGE_PROJECT}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def bukkit_descriptor(text):
    # These three fields are literal, top-level scalars in the repository's plugin.yml files.
    result = {}
    for name in ("name", "version", "main"):
        values = re.findall(rf"(?m)^{name}:[ \t]*([^\r\n#]+)", text)
        require(len(values) == 1, f"Expected one top-level {name} in plugin.yml")
        value = values[0].strip()
        if value[:1] in {"'", '"'}:
            require(len(value) >= 2 and value[-1] == value[0], f"Invalid quoted {name} in plugin.yml")
            value = value[1:-1]
        result[name] = value
    return result


def declaration(project):
    runtime_id, entrypoint, _ = PROJECTS[project]
    root = Path("projects") / project
    resources = root / "src/main/resources"
    descriptor = "META-INF/mods.toml" if project == FORGE_PROJECT else "plugin.yml"
    descriptor_data = (resources / descriptor).read_bytes()
    if project == FORGE_PROJECT:
        mods = tomllib.loads(descriptor_data.decode("utf-8"))
        require(mods.get("modLoader") == "javafml", "Expected Forge javafml mod loader")
        require(mods.get("license") == "MIT", "Forge publication requires the reviewed MIT declaration")
        require(len(mods.get("mods", [])) == 1, "Expected exactly one Forge mod declaration")
        require(mods["mods"][0].get("modId") == runtime_id, f"Expected Forge mod ID {runtime_id}")
        version = mods["mods"][0].get("version")
    else:
        plugin = bukkit_descriptor(descriptor_data.decode("utf-8"))
        require(plugin["name"] == runtime_id and plugin["main"] == entrypoint,
                f"Expected Bukkit plugin {runtime_id} with entry point {entrypoint}")
        version = plugin["version"]
    require(isinstance(version, str) and re.fullmatch(r"\d+\.\d+\.\d+(?:-[A-Za-z0-9][A-Za-z0-9.-]*)?", version),
            f"Expected a literal release version in {descriptor}")

    pom = root / "pom.xml"
    if pom.is_file():
        pom_version = ET.parse(pom).getroot().findtext("{*}version")
        require(pom_version == version, f"POM version {pom_version!r} differs from {descriptor} version {version}")
    source_manifest = root / "MANIFEST.MF"
    if source_manifest.is_file():
        require(manifest_version(source_manifest.read_text(encoding="utf-8")) == version,
                f"Source manifest differs from {descriptor} version {version}")

    if project == FORGE_PROJECT:
        jar = f"{runtime_id}-1.20.1-forge-{version}.jar"
    else:
        jar = f"{project}-{version}.jar"
    return version, jar


def manifest_version(text):
    main_section = text.replace("\r\n", "\n").split("\n\n", 1)[0]
    versions = re.findall(r"(?im)^Implementation-Version: ([^\n]+)$", main_section)
    require(len(versions) == 1, "Expected one Implementation-Version in the manifest")
    return versions[0]


def output(**values):
    with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as target:
        for key, value in values.items():
            print(f"{key}={value}", file=target)


def plan(event, ref_type, ref_name):
    projects = PROJECTS
    release = {}
    if event == "push" and ref_type == "tag":
        matches = [project for project in PROJECTS if ref_name.startswith(f"{project}-v")]
        require(len(matches) == 1, f"Tag does not match an allowed project: {ref_name!r}")
        project = matches[0]
        version, jar = declaration(project)
        expected = f"{project}-v{version}"
        require(ref_name == expected, f"Tag {ref_name!r} must exactly match {expected!r} from the descriptor")
        projects = matches
        release = {"project": project, "jar": jar, "publish": str(project in PUBLISHABLE).lower()}
        print(f"Tag {expected} selects {project}. Public release eligible: {release['publish']}.")
    include = [{"project": project, "java": str(PROJECTS[project][2])} for project in projects]
    output(matrix=json.dumps({"include": include}), **release)


def source_resources(root):
    resources = root / "src/main/resources"
    return {path.relative_to(resources).as_posix(): path for path in resources.rglob("*") if path.is_file()}


def packaged_files(archive):
    names = [info.filename for info in archive.infolist() if not info.is_dir()]
    require(len(set(names)) == len(names), "JAR contains duplicate file entries")
    return set(names)


def sha256(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def checksum(jar):
    return f"{sha256(jar)}  {jar.name}\n"


def verify(project, jar):
    version, expected_jar = declaration(project)
    require(jar.name == expected_jar, f"Expected deployment JAR {expected_jar}, got {jar.name}")
    runtime_id, entrypoint, java = PROJECTS[project]
    entrypoint_class = entrypoint.replace(".", "/") + ".class"
    root = Path("projects") / project
    resources = source_resources(root)
    if project in MIT_LICENSE_FILES:
        license_file = root / "LICENSE"
        license_text = license_file.read_text(encoding="utf-8")
        for phrase in ("MIT License", "Permission is hereby granted", "THE SOFTWARE IS PROVIDED", "Copyright"):
            require(phrase in license_text, f"{project} LICENSE is missing MIT text: {phrase!r}")
        resources["META-INF/LICENSE"] = license_file

    sources = root / "src/main/java"
    with ZipFile(jar) as archive:
        names = packaged_files(archive)
        require(entrypoint_class in names, f"Missing entry point {entrypoint_class} in {jar.name}")
        require("META-INF/MANIFEST.MF" in names, f"Missing manifest in {jar.name}")
        require(manifest_version(archive.read("META-INF/MANIFEST.MF").decode("utf-8")) == version,
                f"JAR manifest differs from declared version {version}")
        missing = resources.keys() - names
        require(not missing, f"JAR is missing source resources: {', '.join(sorted(missing))}")
        for name, path in resources.items():
            require(not name.lower().endswith((".class", ".jar")), f"Unexpected binary resource: {name}")
            content = archive.read(name)
            if name in {"plugin.yml", "META-INF/mods.toml"}:
                require(content.decode("utf-8").replace("\r\n", "\n") == path.read_text(encoding="utf-8"),
                        f"JAR descriptor differs from the source: {name}")
            else:
                require(content == path.read_bytes(), f"JAR resource differs from the source: {name}")

        for name in sorted(names - resources.keys() - {"META-INF/MANIFEST.MF"}):
            require(name.endswith(".class"), f"Unexpected packaged file (possible dependency): {name}")
            class_path = PurePosixPath(name)
            require(not class_path.is_absolute() and ".." not in class_path.parts and "\\" not in name,
                    f"Invalid JAR class path: {name}")
            source_name = class_path.stem.split("$", 1)[0] + ".java"
            require((sources / class_path.with_name(source_name)).is_file(),
                    f"Packaged class is not from src/main/java (possible stub or dependency): {name}")
            with archive.open(name) as entry:
                header = entry.read(8)
            require(len(header) == 8, f"Truncated class file: {name}")
            magic, minor, major = struct.unpack(">IHH", header)
            require((magic, minor, major) == (0xCAFEBABE, 0, java + 44),
                    f"{name} has class-file version {major}.{minor}; expected Java {java} ({java + 44}.0)")
        bad_entry = archive.testzip()
        require(bad_entry is None, f"JAR ZIP integrity check failed: {bad_entry}")

    if project == FORGE_PROJECT:
        listing = subprocess.check_output(["javap", "-v", "-classpath", str(jar), entrypoint], text=True)
        annotations = listing.split("\n}\n", 1)[-1]
        expected = rf'(?m)^\s+net\.minecraftforge\.fml\.common\.Mod\(\n\s+value="{re.escape(runtime_id)}"\n\s+\)'
        require("RuntimeVisibleAnnotations:" in annotations and re.search(expected, annotations),
                f"{entrypoint} lacks the runtime Forge @Mod annotation for {runtime_id}")

    checksum_path = jar.with_suffix(".jar.sha256")
    checksum_text = checksum(jar)
    checksum_path.write_bytes(checksum_text.encode("ascii"))
    status = "MIT evidence verified; Actions artifact eligible" if project in PUBLISHABLE else "Build only; JAR upload disabled pending distribution rights"
    summary = f"{project} {version} · `{jar.name}` · Java {java} · {status}\n\nSHA-256 `{checksum_text.split()[0]}`\n"
    print(summary)
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as target:
            print(summary, file=target)


def main():
    parser = argparse.ArgumentParser()
    commands = parser.add_subparsers(dest="command", required=True)
    plan_args = commands.add_parser("plan")
    plan_args.add_argument("event")
    plan_args.add_argument("ref_type")
    plan_args.add_argument("ref_name")
    for name in ("declare", "verify"):
        command = commands.add_parser(name)
        command.add_argument("project", choices=PROJECTS)
        if name == "verify":
            command.add_argument("jar", type=Path)
    args = parser.parse_args()
    if args.command == "plan":
        plan(args.event, args.ref_type, args.ref_name)
    elif args.command == "declare":
        version, jar = declaration(args.project)
        output(version=version, jar=jar, upload=str(args.project in PUBLISHABLE).lower())
    else:
        verify(args.project, args.jar)


if __name__ == "__main__":
    try:
        main()
    except (ValueError, OSError, BadZipFile, ET.ParseError, subprocess.CalledProcessError) as exc:
        raise SystemExit(f"CI verification failed: {exc}") from exc
