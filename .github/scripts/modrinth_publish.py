"""Publishes a released jar as a new version of the Modrinth project.

Usage: modrinth_publish.py JAR VERSION
Reads MODRINTH_TOKEN, MODRINTH_PROJECT and CHANGELOG from the environment.

Loaders, Minecraft versions and the environment are copied from the newest
version already on Modrinth, so support for a new Minecraft version is added
there by hand, once. A version that is already published is left alone.
"""
import json
import os
import sys
import urllib.error
import urllib.parse
import urllib.request
import uuid

API = "https://api.modrinth.com/v2"
USER_AGENT = "quick-systems/minecraft-plugin release workflow"


def call(path, token, body=None, content_type=None):
    headers = {"Authorization": token, "User-Agent": USER_AGENT}
    if content_type:
        headers["Content-Type"] = content_type
    request = urllib.request.Request(API + path, data=body, headers=headers)
    try:
        with urllib.request.urlopen(request, timeout=60) as response:
            return json.load(response)
    except urllib.error.HTTPError as error:
        detail = error.read(500).decode("utf-8", "replace")
        sys.exit("Modrinth answered %d for %s: %s" % (error.code, path, detail))


def version_data(project_id, version, changelog, versions):
    """The metadata of the new version, or None when it is already published."""
    if any(item["version_number"] == version for item in versions):
        return None
    if not versions:
        sys.exit("The Modrinth project has no version to copy the loaders and Minecraft versions from.")
    newest = max(versions, key=lambda item: item["date_published"])
    data = {
        "name": "quickshop webstore " + version,
        "version_number": version,
        "changelog": changelog,
        "dependencies": [],
        "game_versions": newest["game_versions"],
        "version_type": "release",
        "loaders": newest["loaders"],
        "featured": False,
        "project_id": project_id,
        "file_parts": ["jar"],
        "primary_file": "jar",
    }
    if newest.get("environment") not in (None, "unknown"):
        data["environment"] = newest["environment"]
    return data


def multipart(data, filename, jar):
    boundary = uuid.uuid4().hex
    body = b"".join([
        b"--%s\r\n" % boundary.encode(),
        b'Content-Disposition: form-data; name="data"\r\nContent-Type: application/json\r\n\r\n',
        json.dumps(data).encode("utf-8"),
        b"\r\n--%s\r\n" % boundary.encode(),
        b'Content-Disposition: form-data; name="jar"; filename="%s"\r\n' % filename.encode(),
        b"Content-Type: application/java-archive\r\n\r\n",
        jar,
        b"\r\n--%s--\r\n" % boundary.encode(),
    ])
    return body, "multipart/form-data; boundary=" + boundary


def main():
    path, version = sys.argv[1:]
    token = os.environ["MODRINTH_TOKEN"]
    project_path = "/project/" + urllib.parse.quote(os.environ["MODRINTH_PROJECT"], safe="")
    with open(path, "rb") as file:
        jar = file.read()

    project = call(project_path, token)
    versions = call(project_path + "/version", token)
    data = version_data(project["id"], version, os.environ.get("CHANGELOG", ""), versions)
    if data is None:
        print("Version %s is already on Modrinth, nothing to publish." % version)
        return
    body, content_type = multipart(data, os.path.basename(path), jar)
    created = call("/version", token, body, content_type)
    print("Published %s on Modrinth as version %s." % (version, created["id"]))


if __name__ == "__main__":
    main()
