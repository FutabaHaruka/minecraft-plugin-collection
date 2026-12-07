import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
from tempfile import TemporaryDirectory
from time import sleep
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


def gh_api(route, *args, **kwargs):
    return subprocess.run(["gh", "api", "--hostname", "github.com", route, *args], check=True, **kwargs)


def api(route, *args):
    response = gh_api(route, *args, stdout=subprocess.PIPE)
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


def verify_release(release, tag, release_id=None):
    actual_id = release.get("id")
    require(type(actual_id) is int and actual_id > 0 and (release_id is None or actual_id == release_id),
            f"Unexpected release ID for {tag}: {actual_id!r}")
    require(release.get("tag_name") == tag, f"Release {actual_id} does not match tag {tag!r}")
    require(type(release.get("draft")) is bool, f"Release {actual_id} has an invalid draft status")
    return actual_id


def get_release(repo, tag, release_id):
    release = api(f"repos/{repo}/releases/{release_id}")
    verify_release(release, tag, release_id)
    return release


def verify_draft(release):
    require(release["draft"] and release.get("prerelease") is True,
            "Release must be a prerelease draft")


def verify_recovery_source(release, commit, hash_name):
    body = release.get("body") or ""
    source_lines = [line for line in body.splitlines() if line.startswith("Source commit:")]
    require(source_lines == [f"Source commit: `{commit}`. Use `{hash_name}` to verify the JAR."],
            "Draft release notes do not identify this source commit and checksum")
    # A draft created for an existing tag may record a branch as its target.
    target = release.get("target_commitish") or ""
    require(not re.fullmatch(r"[0-9a-fA-F]{40}", target) or target.lower() == commit,
            "Draft targets a different source commit")


def upload_endpoint(repo, release_id, release):
    endpoint = f"https://uploads.github.com/repos/{repo}/releases/{release_id}/assets"
    template = release.get("upload_url") or ""
    require(template.lower() == endpoint.lower() + "{?name,label}", "Unexpected release asset upload URL")
    return endpoint


def upload_asset(endpoint, asset):
    url = f"{endpoint}?name={quote(asset.name, safe='')}"
    gh_api(url, "-X", "POST", "-H", "Content-Type: application/octet-stream", "--input", str(asset),
           stdout=subprocess.DEVNULL)


def download_asset(repo, asset, path):
    asset_id = asset["id"]
    for attempt in range(3):
        try:
            with path.open("wb") as target:
                gh_api(f"repos/{repo}/releases/assets/{asset_id}", "-H", "Accept: application/octet-stream",
                       stdout=target, stderr=subprocess.PIPE)
            return
        except subprocess.CalledProcessError as exc:
            # The download redirect can fail temporarily and put a signed URL in stderr.
            transient = re.search(rb"timeout|deadline exceeded|connection reset|unexpected eof|http (429|5\d\d)\b",
                                  (exc.stderr or b"").lower())
            if not transient or attempt == 2:
                raise ValueError(f"Could not download release attachment {asset_id}") from None
            sleep(2 ** attempt)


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
    for name in present:
        require(assets[name]["state"] == "uploaded", f"Release attachment {name} is incomplete")

    published_jar = scratch / jar.name
    checksum_text = checksum(jar)
    jar_digest = f"sha256:{checksum_text.split(maxsplit=1)[0]}"
    if jar.name not in present:
        shutil.copyfile(jar, published_jar)
    elif assets[jar.name].get("digest") != jar_digest:
        # An earlier build can contain the same files with different ZIP timestamps.
        download_asset(repo, assets[jar.name], published_jar)
        require(same_jar_contents(published_jar, jar), f"Existing JAR contents differ from this build: {jar.name}")
        checksum_text = checksum(published_jar)

    expected_checksum = checksum_text.encode("ascii")
    published_checksum = scratch / hash_name
    if hash_name not in present:
        published_checksum.write_bytes(expected_checksum)
    else:
        asset = assets[hash_name]
        digest = asset.get("digest")
        if digest is None:
            download_asset(repo, asset, published_checksum)
            valid = published_checksum.read_bytes() == expected_checksum
        else:
            valid = digest == f"sha256:{hashlib.sha256(expected_checksum).hexdigest()}"
        require(valid, f"Existing {hash_name} does not match the release JAR bytes")
    # Upload the JAR first so interrupted runs can recover its checksum from its bytes.
    return [scratch / name for name in (jar.name, hash_name) if name not in present]


def create_draft(repo, tag, commit, project, hash_name):
    notes = (f"{RELEASE_NOTES[project]}\n\n"
             "GitHub Actions verified the build, JAR metadata, Java bytecode and contents. "
             "Server startup and gameplay validation are pending.\n\n"
             f"Source commit: `{commit}`. Use `{hash_name}` to verify the JAR.\n")
    release = api(f"repos/{repo}/releases", "-X", "POST", "-f", f"tag_name={tag}",
                  "-f", f"target_commitish={commit}", "-f", f"name={tag}", "-f", f"body={notes}",
                  "-F", "draft=true", "-F", "prerelease=true", "-f", "make_latest=false")
    verify_release(release, tag)
    verify_draft(release)
    return release


def publish(repo, tag, commit, project, jar, release_id=None):
    require(re.fullmatch(r"[A-Za-z0-9-]+/[A-Za-z0-9_.-]+", repo) and repo.rsplit("/", 1)[-1] not in {".", ".."},
            "Expected a GitHub repository in OWNER/REPO format")
    require(project in PUBLISHABLE and tag.startswith(f"{project}-v"), f"Project is not eligible for release: {tag}")
    recovering = release_id is not None
    if not recovering:
        require(os.environ.get("GITHUB_EVENT_NAME") == "push" and os.environ.get("GITHUB_REF") == f"refs/tags/{tag}",
                "Publication requires a matching tag push")
    else:
        require(type(release_id) is int and release_id > 0, "Recovery requires a positive release ID")
        require(re.fullmatch(r"[0-9a-f]{40}", commit), "Recovery requires a full source commit SHA")

    local_checksum = jar.with_suffix(".jar.sha256")
    require(local_checksum.read_bytes() == checksum(jar).encode("ascii"), "Actions artifact SHA-256 mismatch")
    with ZipFile(jar) as archive:
        packaged_files(archive)
        require(archive.testzip() is None, "Actions artifact contains a corrupt JAR entry")
    verify_remote_tag(repo, tag, commit)

    if recovering:
        release = get_release(repo, tag, release_id)
        verify_draft(release)
        verify_recovery_source(release, commit, local_checksum.name)
    else:
        existing = find_release(repo, tag)
        if existing is None:
            release = create_draft(repo, tag, commit, project, local_checksum.name)
            release_id = release["id"]
        else:
            release_id = verify_release(existing, tag)
            release = get_release(repo, tag, release_id)

    release_route = f"repos/{repo}/releases/{release_id}"
    with TemporaryDirectory() as directory:
        scratch = Path(directory)
        missing = check_assets(repo, release, jar, scratch)
        if not release["draft"]:
            verify_remote_tag(repo, tag, commit)
            print(f"Existing release and both attachments verified: {release['html_url']}")
            return
        verify_draft(release)
        if missing:
            endpoint = upload_endpoint(repo, release_id, release)
            verify_remote_tag(repo, tag, commit)
            for asset in missing:
                upload_asset(endpoint, asset)
        release = get_release(repo, tag, release_id)
        verify_draft(release)
        if recovering:
            verify_recovery_source(release, commit, local_checksum.name)
        require(not check_assets(repo, release, jar, scratch), "Uploaded assets are incomplete")
        verify_remote_tag(repo, tag, commit)
        result = api(release_route, "-X", "PATCH", "-F", "draft=false",
                     "-F", "prerelease=true", "-f", "make_latest=false")
        verify_release(result, tag, release_id)
        require(not result["draft"] and result.get("prerelease") is True, "Release was not published as a prerelease")
        print(f"Published verified prerelease: {result['html_url']}")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("repo")
    parser.add_argument("tag")
    parser.add_argument("commit")
    parser.add_argument("project", choices=sorted(PUBLISHABLE))
    parser.add_argument("jar", type=Path)
    parser.add_argument("--release-id", type=int, help="Recover an existing prerelease draft using its database ID")
    args = parser.parse_args()
    publish(args.repo, args.tag, args.commit, args.project, args.jar, args.release_id)


if __name__ == "__main__":
    try:
        main()
    except (ValueError, OSError, BadZipFile, subprocess.CalledProcessError) as exc:
        raise SystemExit(f"Release verification failed: {exc}") from exc
