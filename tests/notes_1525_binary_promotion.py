"""One-time binary audit for the restored, pre-signed Notes 1.5.25. No source rebuild."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess as sp
import sys

REPO = "georg1995105-hash/PhantomNotes"
ROOT = f"repos/{REPO}"
PKG = "pro.veor.notes"
CERT = "510f4c5ae71bc76fd88213261d43b4efc0b8014b67f902a937961b48c48dcb63"
NEW = ("v1.5.25", 69, "0baf35027d0dcea2559616ea15efd626c69656db648bcb23f00dfc83484b678f", 17426437)
OLD = ("v1.5.13", 57, "5eea630140ed251fcc776deca25aee76111fb1e2e376557ddf65f8c22c396708", 17405567)
PROVENANCE = "\n\nПроверен и опубликован ранее подписанный APK. Исходное дерево именно этого APK не сохранилось; тег фиксирует процедуру проверки, а не соответствующие APK исходники."

def require(ok, message):
    if not ok:
        raise SystemExit(message)

def api(path, args=(), payload=None):
    cmd = ["gh", "api", *args, f"{ROOT}/{path}"]
    return sp.check_output(cmd, input=None if payload is None else json.dumps(payload).encode(),
                           timeout=120)

def js(path):
    return json.loads(api(path))

def sha(path):
    with open(path, "rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()

def positive_id(s):
    require(re.fullmatch(r"[1-9]\d{0,19}", s) is not None, "Invalid GitHub ID")
    return int(s)

def asset(release, name):
    hits = [a for a in release.get("assets", []) if a.get("name") == name]
    require(len(hits) == 1 and type(hits[0].get("id")) is int
            and hits[0]["id"] > 0 and hits[0].get("state") == "uploaded",
            f"Missing or invalid asset {name}")
    return hits[0]

def check_apk_meta(release, spec):
    tag, _, digest, size = spec
    require(release.get("tag_name") == tag and release.get("prerelease") is False,
            f"Unexpected release identity for {tag}")
    apk = asset(release, "Notes.apk")
    expected = f"https://github.com/{REPO}/releases/download/{tag}/Notes.apk"
    # GitHub can assign an untagged URL to a private release before promotion.
    # The audited draft is always fetched by its authenticated numeric asset ID.
    url = apk.get("browser_download_url")
    draft_path = (release.get("draft") is True and isinstance(url, str)
                  and re.fullmatch(r"https://github\.com/"+re.escape(REPO)
                                   +r"/releases/download/untagged-[0-9a-f]{12,40}/Notes\.apk",url) is not None)
    require(apk.get("digest") == "sha256:" + digest and apk.get("size") == size
            and (url == expected or draft_path), f"Unexpected APK metadata for {tag}")
    return apk

def retrieve(info, file, expected_size):
    require(info.get("size") == expected_size and 0 < expected_size <= 32*1024*1024,
            "Unexpected or unbounded download size")
    # Use the known asset ID from this repo, never a URL supplied by an input.
    with open(file, "wb") as stream:
        sp.run(["gh", "api", "-H", "Accept: application/octet-stream",
                f"{ROOT}/releases/assets/{info['id']}"],
               stdout=stream, timeout=120, check=True)
    require(file.stat().st_size == expected_size, "Wrong downloaded size")

def verify_asset(info, file, spec):
    retrieve(info, file, spec[3])
    require(sha(file) == spec[2], f"Wrong exact APK SHA-256 for {spec[0]}")

def verify_signature(file, spec):
    tools = Path(os.environ["ANDROID_TOOLS"])
    signed = sp.check_output([tools/"apksigner", "verify", "--print-certs", file], text=True, timeout=30)
    fingerprints = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-f]{64})$", signed, re.M)
    require(fingerprints == [CERT], "Unexpected official APK certificate or signer count")
    listing = sp.check_output([tools/"aapt2", "dump", "badging", file], text=True, timeout=30)
    match = re.search(r"^package: name='([^']+)' versionCode='([^']+)' versionName='([^']+)'", listing, re.M)
    require(match is not None and match.groups() == (PKG, str(spec[1]), spec[0][1:])
            and "application-debuggable" not in listing, "Bad APK package/version or debuggable APK")
    sp.run([tools/"zipalign", "-c", "-P", "16", "4", file], check=True, timeout=30)

def no_existing_tag():
    found = sp.run(["gh", "api", "--include", f"{ROOT}/git/ref/tags/{NEW[0]}"],
                   stdout=sp.PIPE, stderr=sp.STDOUT, text=True, timeout=35)
    require(found.returncode != 0 and re.search(r"^HTTP/\S+ +404\b", found.stdout, re.M) is not None,
            "Target tag exists or absence could not be verified")

def assert_main():
    sha_value = os.environ.get("GITHUB_SHA", "")
    require(os.environ.get("GITHUB_REPOSITORY") == REPO
            and os.environ.get("GITHUB_REF") == "refs/heads/main"
            and re.fullmatch(r"[a-f0-9]{40}", sha_value) is not None, "Not an authorized main workflow")
    require(js("git/ref/heads/main").get("object", {}).get("sha") == sha_value, "Main changed during audit")
    return sha_value

def snapshot(identifier):
    main = assert_main()
    no_existing_tag()
    draft = js(f"releases/{identifier}")
    require(draft.get("id") == identifier and draft.get("draft") is True
            and draft.get("target_commitish") in ("main", main), "Not the matching unpublished main draft")
    require(sorted(a.get("name","") for a in draft.get("assets",[])) == ["Notes.apk", "Notes.apk.sha256"],
            "Expected the two canonical draft assets only")
    candidate = check_apk_meta(draft, NEW)
    check_file = asset(draft, "Notes.apk.sha256")
    latest = js("releases/latest")
    require(latest.get("draft") is False, "Baseline Latest is not public stable")
    previous = check_apk_meta(latest, OLD)
    return main, draft, candidate, check_file, latest, previous

def guard_checkout():
    # Keep the existing compiled-binary allowlist and test it separately from
    # the GitHub metadata pin. The app code is not compiled from this checkout.
    from require_local_release import local_source, read_binary, validate
    require(local_source(), "Main's local production policy is not active")
    validate(read_binary(Path("candidate.apk"), Path(os.environ["ANDROID_TOOLS"])/"aapt2"), NEW[1])
    print("PASS exact audited binary: expected production local entrypoints only.")

def audit_or_publish(identifier, publish):
    main, draft, candidate, check_file, latest, previous = snapshot(identifier)
    pins = {"draft_id": identifier, "apk_id": candidate["id"], "checksum_id": check_file["id"],
            "previous_id": latest["id"], "previous_apk_id": previous["id"]}
    requires = {"AUDITED_"+k.upper(): str(v) for k,v in pins.items()}
    if publish:
        require(all(os.environ.get(k)==v for k,v in requires.items()), "Draft or baseline changed since Android audit")
    verify_asset(candidate, Path("candidate.apk"), NEW)
    n = check_file.get("size", 0)
    require(type(n) is int and 0 < n <= 256, "Invalid SHA sidecar size")
    sidecar = Path("candidate.sha256")
    retrieve(check_file, sidecar, n)
    lines = sidecar.read_text(encoding="ascii").splitlines()
    require(len(lines) == 1 and lines[0].split() == [NEW[2],"Notes.apk"], "Canonical SHA sidecar does not match")

    if not publish:
        verify_asset(previous, Path("previous.apk"), OLD)
        verify_signature(Path("previous.apk"), OLD)
        verify_signature(Path("candidate.apk"), NEW)
        guard_checkout()
        with open(os.environ["GITHUB_OUTPUT"], "a", encoding="ascii") as outputs:
            for k,v in pins.items(): print(f"{k}={v}", file=outputs)
        print("PASS official signatures, exact candidate and stable baseline; awaiting Android audit.")
        return

    # Last ref check before releasing, after the second full candidate download.
    second = snapshot(identifier)
    require((second[2]["id"], second[3]["id"], second[4]["id"], second[5]["id"])
            == tuple(pins[k] for k in ("apk_id","checksum_id","previous_id","previous_apk_id")),
            "Draft or baseline changed during final readback")
    body = second[1].get("body") or ""
    if PROVENANCE.strip() not in body: body = body.rstrip()+PROVENANCE
    body += "\n\nПрошёл аудит точного APK на Android: "+os.environ["GITHUB_SERVER_URL"]+"/"+REPO+"/actions/runs/"+os.environ["GITHUB_RUN_ID"]
    result = json.loads(api(f"releases/{identifier}", ("--method","PATCH","--input","-"),
                            {"draft":False,"prerelease":False,"make_latest":"true",
                             "target_commitish":main,"body":body}))
    require(result.get("id")==identifier and result.get("draft") is False
            and check_apk_meta(result,NEW)["id"]==candidate["id"], "Publication response differs")
    published = js("releases/latest")
    require(published.get("id")==identifier and published.get("draft") is False
            and check_apk_meta(published,NEW)["id"]==candidate["id"], "Public Latest differs")
    sp.run(["curl","--fail","--silent","--show-error","--location","--retry","3","--max-time","120",
            "--proto","=https","--proto-redir","=https","--max-filesize",str(32*1024*1024),
            f"https://github.com/{REPO}/releases/latest/download/Notes.apk","-o","public.apk"],
           check=True, timeout=400)
    public = Path("public.apk")
    require(public.stat().st_size==NEW[3] and sha(public)==NEW[2], "Public downloadable bytes differ")
    print("PASS public Latest and exact downloadable APK:", NEW[0], NEW[2])

def select_draft(slug):
    assert_main()
    require(re.fullmatch(r"untagged-[0-9a-f]{12,40}", slug) is not None, "Invalid release draft slug")
    by_slug = f"https://github.com/{REPO}/releases/tag/{slug}"
    drafts = [release for release in js("releases?per_page=100")
              if release.get("draft") is True and release.get("html_url") == by_slug
              and release.get("tag_name") == NEW[0]]
    require(len(drafts) == 1, "The exact draft page did not resolve to one v1.5.25 release")
    draft = drafts[0]
    check_apk_meta(draft, NEW)
    print(positive_id(str(draft.get("id"))))

if __name__ == "__main__":
    require(len(sys.argv)==3 and sys.argv[1] in ("audit","publish","select"), "Use audit|publish ID or select SLUG")
    if sys.argv[1] == "select":
        select_draft(sys.argv[2])
    else:
        audit_or_publish(positive_id(sys.argv[2]), sys.argv[1]=="publish")
