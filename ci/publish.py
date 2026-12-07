import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
from tempfile import TemporaryDirectory
from urllib.parse import quote
from zipfile import BadZipFile, ZipFile

from projects import PUBLISHABLE, checksum, packaged_files, require


RELEASE_NOTES = {
    "CrownControl": "Minecraft 1.12.2 · Bukkit/Forge hybrid (CatServer) · Pixelmon 8.x · Java 8. "
                    "Optional integrations: Vault, PlayerPoints and PlaceholderAPI.",
    "MintControl": "Minecraft 1.12.2 · Bukkit/Forge hybrid (CatServer) · Pixelmon 8.x · Java 8. "
                   "Optional integrations: Vault, PlayerPoints and PlaceholderAPI.",
    "ImmortalersDelightRecipeFix": "Minecraft 1.20.1 · Forge 47.x · Java 17. "
                                  "Server-side patch for Immortalers Delight, which is an optional dependency.",
}


def gh(*args, **kwargs):
    return subprocess.run(["gh", *args], check=True, **kwargs)


def api(route, *args):
    response = gh("api", route, *args, stdout=subprocess.PIPE)
    return json.loads(response.stdout)


def verify_remote_tag(repo, tag, commit):
    pointer = api(f"repos/{repo}/git/ref/tags/{quote(tag, safe='')}")["object"]
    while pointer["type"] == "tag":
        pointer = api(f"repos/{repo}/git/tags/{pointer['sha']}")["object"]
    require(pointer["type"] == "commit" and pointer["sha"] == commit,
            f"Remote tag {tag!r} no longer points to built commit {commit}")


def find_release(repo, tag):
    pages = api(f"repos/{repo}/releases?per_page=100", "--paginate", "--slurp")
    matches = [release for page in pages for release in page if release["tag_name"] == tag]
    require(len(matches) <= 1, f"Multiple releases found for {tag}")
    return matches[0] if matches else None


def download_asset(repo, asset, path):
    with path.open("wb") as target:
        gh("api", "-H", "Accept: application/octet-stream", f"repos/{repo}/releases/assets/{asset['id']}",
           stdout=target)


def same_jar_contents(first, second):
    # Rebuilt archives can have different ZIP timestamps. Compare every file's bytes.
    with ZipFile(first) as left, ZipFile(second) as right:
        names = packaged_files(left)
        return names == packaged_files(right) and all(left.read(name) == right.read(name) for name in names)


def check_assets(repo, release, jar, scratch):
    hash_name = jar.name + ".sha256"
    names = {jar.name, hash_name}
    assets = {asset["name"]: asset for asset in release["assets"]}
    require(len(assets) == len(release["assets"]), "Release has duplicate asset names")
    require(not release["draft"] or assets.keys() <= names, "Draft has unexpected attachments; publication suspended")
    present = names & assets.keys()
    require(release["draft"] or present == names, "Published release is missing an expected attachment")
    for name in sorted(present):
        require(assets[name]["state"] == "uploaded", f"Release attachment {name} is incomplete")
        download_asset(repo, assets[name], scratch / name)

    published_jar = scratch / jar.name
    if jar.name in present:
        require(same_jar_contents(published_jar, jar), f"Existing JAR contents differ from this build: {jar.name}")
    else:
        shutil.copyfile(jar, published_jar)

    expected_checksum = checksum(published_jar).encode("ascii")
    published_checksum = scratch / hash_name
    if hash_name in present:
        require(published_checksum.read_bytes() == expected_checksum,
                f"Existing {hash_name} does not match the release JAR bytes")
    else:
        published_checksum.write_bytes(expected_checksum)
    return [scratch / name for name in sorted(names - present)]


def publish(repo, tag, commit, project, jar):
    require(project in PUBLISHABLE and tag.startswith(f"{project}-v"), f"Project is not eligible for release: {tag}")
    require(os.environ["GITHUB_EVENT_NAME"] == "push" and os.environ["GITHUB_REF"] == f"refs/tags/{tag}",
            "Publication requires a matching tag push")
    local_checksum = jar.with_suffix(".jar.sha256")
    require(local_checksum.read_bytes() == checksum(jar).encode("ascii"), "Actions artifact SHA-256 mismatch")
    verify_remote_tag(repo, tag, commit)
    release = find_release(repo, tag)
    if release is None:
        notes = (f"{RELEASE_NOTES[project]}\n\n"
                 "GitHub Actions verified the build, JAR metadata, Java bytecode and contents. "
                 "Server startup and gameplay validation are pending.\n\n"
                 f"Source commit: `{commit}`. Use `{local_checksum.name}` to verify the JAR.\n")
        gh("release", "create", tag, "--repo", repo, "--verify-tag", "--draft", "--prerelease",
           "--latest=false", "--title", tag, "--notes", notes)
        release = find_release(repo, tag)
        require(release is not None, f"Could not retrieve draft release for {tag}")

    with TemporaryDirectory() as directory:
        missing = check_assets(repo, release, jar, Path(directory))
        if not release["draft"]:
            verify_remote_tag(repo, tag, commit)
            print(f"Existing release and both attachments verified: {release['html_url']}")
            return
        require(release["prerelease"], "Existing draft is not marked as a prerelease")
        release_id = release["id"]
        verify_remote_tag(repo, tag, commit)
        # Upload the JAR first so interrupted runs can recover its checksum from its bytes.
        for asset in missing:
            gh("release", "upload", tag, "--repo", repo, str(asset))
        release = find_release(repo, tag)
        require(release is not None and release["id"] == release_id and release["draft"] and release["prerelease"],
                "Prerelease draft changed before publication")
        require(not check_assets(repo, release, jar, Path(directory)), "Uploaded assets are incomplete")
        verify_remote_tag(repo, tag, commit)
        result = api(f"repos/{repo}/releases/{release['id']}", "-X", "PATCH", "-F", "draft=false",
                     "-F", "prerelease=true", "-f", "make_latest=false")
        print(f"Published verified prerelease: {result['html_url']}")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("repo")
    parser.add_argument("tag")
    parser.add_argument("commit")
    parser.add_argument("project", choices=sorted(PUBLISHABLE))
    parser.add_argument("jar", type=Path)
    args = parser.parse_args()
    publish(args.repo, args.tag, args.commit, args.project, args.jar)


if __name__ == "__main__":
    try:
        main()
    except (ValueError, OSError, BadZipFile, subprocess.CalledProcessError) as exc:
        raise SystemExit(f"Release verification failed: {exc}") from exc
