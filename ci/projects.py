import argparse
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import stat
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
    "SodaGuild": ("SodaGuild", "com.guild.bukkit.GuildPlugin", 8),
}
MIT_LICENSE_FILES = {"CrownControl", "MintControl"}
FORGE_PROJECT = "ImmortalersDelightRecipeFix"
SODA_GUILD = "SodaGuild"
SODA_SHADED_PACKAGES = {
    "com/guild/lib/hikari", "com/guild/lib/hikari/hibernate", "com/guild/lib/hikari/metrics",
    "com/guild/lib/hikari/metrics/dropwizard", "com/guild/lib/hikari/metrics/micrometer",
    "com/guild/lib/hikari/metrics/prometheus", "com/guild/lib/hikari/pool", "com/guild/lib/hikari/util",
    "org/slf4j", "org/slf4j/event", "org/slf4j/helpers", "org/slf4j/spi",
    "org/sqlite", "org/sqlite/core", "org/sqlite/date", "org/sqlite/javax",
    "org/sqlite/jdbc3", "org/sqlite/jdbc4", "org/sqlite/util",
}
SODA_SQLITE_NATIVES = {
    f"org/sqlite/native/{platform}/{filename}"
    for filename, platforms in (
        ("libsqlitejdbc.so", (
            "DragonFlyBSD/x86_64", "FreeBSD/x86", "FreeBSD/aarch64", "FreeBSD/x86_64",
            "Linux/ppc64", "Linux/android-arm", "Linux/armv7", "Linux/armv6", "Linux/x86",
            "Linux/arm", "Linux/aarch64", "Linux/x86_64", "Linux-Alpine/x86_64",
        )),
        ("libsqlitejdbc.jnilib", ("Mac/aarch64", "Mac/x86_64")),
        ("sqlitejdbc.dll", ("Windows/armv7", "Windows/x86", "Windows/aarch64", "Windows/x86_64")),
    )
    for platform in platforms
}
SODA_POM_METADATA = "META-INF/maven/com.guild/SodaGuild"
SODA_JDBC_PROVIDERS = "META-INF/services/java.sql.Driver"
SODA_MAVEN_RESOURCES = {
    SODA_JDBC_PROVIDERS,
    f"{SODA_POM_METADATA}/pom.xml",
    f"{SODA_POM_METADATA}/pom.properties",
    "META-INF/maven/com.zaxxer/HikariCP/pom.xml",
    "META-INF/maven/com.zaxxer/HikariCP/pom.properties",
    "META-INF/maven/org.slf4j/slf4j-api/pom.xml",
    "META-INF/maven/org.slf4j/slf4j-api/pom.properties",
    "META-INF/maven/org.xerial/sqlite-jdbc/pom.xml",
    "META-INF/maven/org.xerial/sqlite-jdbc/pom.properties",
    "META-INF/maven/org.xerial/sqlite-jdbc/LICENSE",
    "META-INF/maven/org.xerial/sqlite-jdbc/LICENSE.zentus",
    "META-INF/maven/org.xerial/sqlite-jdbc/VERSION",
    "META-INF/native-image/org.xerial/sqlite-jdbc/native-image.properties",
    "META-INF/native-image/org.xerial/sqlite-jdbc/jni-config.json",
    "META-INF/native-image/org.xerial/sqlite-jdbc/reflect-config.json",
    "META-INF/native-image/org.xerial/sqlite-jdbc/resource-config.json",
    "sqlite-jdbc.properties",
} | SODA_SQLITE_NATIVES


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
    descriptor_data = (resources / descriptor).read_text(encoding="utf-8")
    pom = root / "pom.xml"
    pom_data = ET.parse(pom).getroot() if pom.is_file() else None
    pom_version = pom_data.findtext("{*}version") if pom_data is not None else None
    if project == FORGE_PROJECT:
        mods = tomllib.loads(descriptor_data)
        require(mods.get("modLoader") == "javafml", "Expected Forge javafml mod loader")
        require(mods.get("license") == "MIT", "Forge publication requires the reviewed MIT declaration")
        require(len(mods.get("mods", [])) == 1, "Expected exactly one Forge mod declaration")
        require(mods["mods"][0].get("modId") == runtime_id, f"Expected Forge mod ID {runtime_id}")
        version = mods["mods"][0].get("version")
    else:
        plugin = bukkit_descriptor(descriptor_data)
        if project == SODA_GUILD:
            require(pom_data is not None and pom_data.findtext("{*}name") == runtime_id
                    and pom_data.findtext("{*}artifactId") == project,
                    f"Expected POM name {runtime_id} and artifactId {project}")
            require(plugin == {"name": "${project.name}", "version": "${project.version}", "main": entrypoint},
                    f"Expected Maven name and version placeholders and entry point {entrypoint} in {descriptor}")
            version = pom_version
        else:
            require(plugin["name"] == runtime_id and plugin["main"] == entrypoint,
                    f"Expected Bukkit plugin {runtime_id} with entry point {entrypoint}")
            version = plugin["version"]
    version_source = "pom.xml" if project == SODA_GUILD else descriptor
    require(isinstance(version, str) and re.fullmatch(r"\d+\.\d+\.\d+(?:-[A-Za-z0-9][A-Za-z0-9.-]*)?", version),
            f"Expected a literal release version in {version_source}")
    if pom_data is not None:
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
        require(ref_name == expected, f"Tag {ref_name!r} must exactly match the declared tag {expected!r}")
        projects = matches
        release = {"project": project, "jar": jar}
        print(f"Tag {expected} selects {project}.")
    include = [{"project": project, "java": str(PROJECTS[project][2])} for project in projects]
    output(matrix=json.dumps({"include": include}), **release)


def source_resources(root):
    resources = root / "src/main/resources"
    return {path.relative_to(resources).as_posix(): path for path in resources.rglob("*") if path.is_file()}


def packaged_files(archive):
    entries = set()
    files = set()
    directories = set()
    for info in archive.infolist():
        name = info.orig_filename
        path = name.removesuffix("/")
        require(not {"", ".", ".."}.intersection(path.split("/"))
                and not any(character in path for character in ("\\", ":", "\x00")),
                f"Invalid JAR entry path: {name!r}")
        require(name not in entries, f"JAR contains a duplicate entry: {name}")
        entries.add(name)
        mode = stat.S_IFMT(info.external_attr >> 16) if info.create_system == 3 else 0
        require(mode in (0, stat.S_IFDIR if info.is_dir() else stat.S_IFREG),
                f"Invalid JAR entry type: {name}")
        directories.update(parent.as_posix() for parent in PurePosixPath(path).parents if parent.parts)
        if info.is_dir():
            directories.add(path)
        else:
            files.add(path)
    require(files.isdisjoint(directories), "JAR contains conflicting file and directory paths")
    return files


def verify_soda_dependencies(archive, names, version):
    required = {
        "com/guild/lib/hikari/HikariDataSource.class",
        "org/slf4j/LoggerFactory.class",
        "org/sqlite/JDBC.class",
        "META-INF/licenses/HikariCP-3.4.5-LICENSE.txt",
        "META-INF/licenses/slf4j-api-1.7.25-LICENSE.txt",
        "META-INF/maven/org.xerial/sqlite-jdbc/LICENSE",
        "META-INF/maven/org.xerial/sqlite-jdbc/LICENSE.zentus",
        SODA_JDBC_PROVIDERS,
        f"{SODA_POM_METADATA}/pom.properties",
        f"{SODA_POM_METADATA}/pom.xml",
    } | SODA_SQLITE_NATIVES
    missing = required - names
    require(not missing, f"SodaGuild JAR is missing required Maven entries: {', '.join(sorted(missing))}")
    providers = archive.read(SODA_JDBC_PROVIDERS).decode("utf-8").splitlines()
    require(providers == ["org.sqlite.JDBC"], "Expected SQLite as the only bundled JDBC provider")
    properties = archive.read(f"{SODA_POM_METADATA}/pom.properties").decode("ascii").splitlines()
    require(sorted(line for line in properties if line and not line.startswith("#")) ==
            ["artifactId=SodaGuild", "groupId=com.guild", f"version={version}"],
            "Bundled Maven metadata differs from the declared SodaGuild artifact")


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
                expected = path.read_text(encoding="utf-8")
                if project == SODA_GUILD:
                    expected = expected.replace("${project.name}", runtime_id).replace("${project.version}", version)
                    require("${" not in expected, "SodaGuild plugin.yml has unsupported Maven placeholders")
                require(content.decode("utf-8").replace("\r\n", "\n") == expected,
                        f"JAR descriptor differs from the declared content: {name}")
            else:
                require(content == path.read_bytes(), f"JAR resource differs from the source: {name}")

        extra_files = names - resources.keys() - {"META-INF/MANIFEST.MF"}
        if project == SODA_GUILD:
            verify_soda_dependencies(archive, names, version)
            extra_files -= SODA_MAVEN_RESOURCES
        for name in sorted(extra_files):
            require(name.endswith(".class"), f"Unexpected packaged file (possible dependency): {name}")
            class_path = PurePosixPath(name)
            shaded = project == SODA_GUILD and class_path.parent.as_posix() in SODA_SHADED_PACKAGES
            if not shaded:
                require(project != SODA_GUILD or (name.startswith("com/guild/") and not name.startswith("com/guild/lib/")),
                        f"Unexpected dependency class in SodaGuild JAR: {name}")
                source_name = class_path.stem.split("$", 1)[0] + ".java"
                require((sources / class_path.with_name(source_name)).is_file(),
                        f"Packaged class is not from src/main/java (possible stub, test or dependency): {name}")
            with archive.open(name) as entry:
                header = entry.read(8)
            require(len(header) == 8, f"Truncated class file: {name}")
            magic, minor, major = struct.unpack(">IHH", header)
            minimum_major = 45 if shaded else java + 44
            require(magic == 0xCAFEBABE and minor == 0 and minimum_major <= major <= java + 44,
                    f"{name} has invalid bytecode for Java {java} ({major}.{minor})")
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
    summary = f"{project} {version} · `{jar.name}` · Java {java} · JAR verified\n\nSHA-256 `{checksum_text.split()[0]}`\n"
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
        output(version=version, jar=jar)
    else:
        verify(args.project, args.jar)


if __name__ == "__main__":
    try:
        main()
    except (ValueError, OSError, BadZipFile, ET.ParseError, subprocess.CalledProcessError) as exc:
        raise SystemExit(f"CI verification failed: {exc}") from exc
