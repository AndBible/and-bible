#!/usr/bin/env python3
"""Update AndBible's Microsoft Store listings (product 9MZ52K1LQRBZ) through the Partner Center submission API.

Two steps, run by .github/workflows/ms-store-listing.yml:

  build   Offline, no credentials: reads the listing texts (packaging/windows/store/translations/<play>.yaml), the
          fixed fields (English column of packaging/windows/store/listing.csv) and the desktop screenshots
          (store-screenshots/windows/<lang>/NN-*.png, English when a language has no folder), checks them and
          writes <out>/listing.json and <out>/images.zip. Exit 1 with one line per problem.

            ms_store_listing.py build [--languages fi-FI,de-DE] [--out .local/store-listing]

  apply   With WINDOWS_STORE_TENANT_ID, WINDOWS_STORE_CLIENT_ID and WINDOWS_STORE_CLIENT_SECRET in the environment:
          refuses when the product has a pending submission, creates a new submission (the API clones the last
          published one), replaces only the listings named in listing.json (texts and desktop screenshots), uploads
          images.zip and then, by --mode:
            draft         leaves the submission uncommitted (review it in Partner Center, do not edit it there);
            submit        commits it to certification and waits until the Store accepted it (PreProcessing);
            fill-draft    writes the listing into the EXISTING pending submission named by --submission-id (for
                          example after languages were added to it in Partner Center), never commits or deletes it;
            commit-draft  commits an earlier draft, named by --submission-id, after checking it is the product's
                          pending submission and that its listings match listing.json (built from the same repo
                          state and languages as the draft run): a submission someone else made or edited differs
                          and is refused.

            ms_store_listing.py apply --mode draft|submit|commit-draft|fill-draft [--submission-id ID] [--out DIR]

API reference: learn.microsoft.com/windows/uwp/monetize/create-and-manage-submissions-using-windows-store-services.
Design: docs/superpowers/specs/2026-12-19-ms-store-listing-api-design.md (private submodule).
"""
import argparse
import base64
import copy
import csv
import http.client
import json
import os
import re
import signal
import struct
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import store_locales  # noqa: E402

ANDROID_FOLDER = store_locales.ANDROID_FOLDER

PRODUCT_ID = "9MZ52K1LQRBZ"
TRANSLATIONS = Path("packaging/windows/store/translations")
LISTING_CSV = Path("packaging/windows/store/listing.csv")
SCREENSHOTS = Path("store-screenshots/windows")
DEFAULT_OUT = Path(".local/store-listing")
ENGLISH = "en-US"

# Partner Center limits for the translated texts (see .claude/skills/release/references/stores.md).
TEXT_LIMITS = {"description": 10000, "short_description": 1000, "release_notes": 1500}
# Every submission this tool creates gets this friendlyName prefix. It is a label for humans only: the Store generates
# friendlyName itself (it is not a documented writable field), so nothing relies on it. commit-draft proves ownership by
# content instead: the pending submission must match the payload rebuilt from the repo (see apply_listing).
FRIENDLY_PREFIX = "andbible-listing-tool"
TEXT_FIELDS = {"description": "description", "short_description": "shortDescription", "release_notes": "releaseNotes"}
# listing.csv field -> base listing field; the same English value goes to every language.
FIXED_FIELDS = {
    "Title": "title", "ShortTitle": "shortTitle", "SortTitle": "sortTitle", "VoiceTitle": "voiceTitle",
    "DevStudio": "devStudio", "CopyrightTrademarkInformation": "copyrightAndTrademarkInfo",
    "AdditionalLicenseTerms": "licenseTerms",
}
MAX_KEYWORDS, KEYWORD_MAX = 7, 30
MAX_FEATURES, FEATURE_MAX = 20, 200
MAX_SCREENSHOTS = 10
MIN_SIZE, MAX_SIZE = (1366, 768), (3840, 2160)
SCREENSHOT_RE = re.compile(r"^\d\d-[^/]+\.png$")
BETA_RE = re.compile(r"\bbeta\b", re.I)

TOKEN_URL = "https://login.microsoftonline.com/{tenant}/oauth2/token"
API_BASE = "https://manage.devcenter.microsoft.com/v1.0/my/applications/"
PARTNER_CENTER = f"https://partner.microsoft.com/dashboard/products/{PRODUCT_ID}/overview"
ACCEPTED = {"PreProcessing", "Certification", "Release", "PendingPublication", "Publishing", "Published"}


class ListingError(Exception):
    """The sources or the arguments are not usable."""


class Refused(Exception):
    """The Store is in a state this run must not change (pending submission, never published, wrong draft)."""


class ApiError(Exception):
    """The submission API or the upload failed."""


# ---------------------------------------------------------------------------------------------------------- build


def resolve_languages(spec):
    """Play locales for a comma list of Play or Store codes (any case); every language for an empty list."""
    if not spec or not spec.strip():
        return sorted(store_locales.MS_STORE_LOCALES)
    by_code = {}
    for play, (key, aliases) in store_locales.MS_STORE_LOCALES.items():
        for code in (play.lower(), key, *aliases):
            by_code[code] = play
    result, unknown = [], []
    for code in (c.strip() for c in spec.split(",")):
        if not code:
            continue
        play = by_code.get(code.lower())
        if play is None:
            unknown.append(code)
        elif play not in result:
            result.append(play)
    if unknown:
        raise ListingError(f"unknown language(s): {', '.join(unknown)}; use Play codes such as fi-FI or Store codes "
                           f"such as fi-fi (scripts/release/store_locales.py, MS_STORE_LOCALES)")
    return sorted(result)


def read_fixed_fields(csv_path):
    """Base listing fields that are the same in every language, plus English keywords and features."""
    with open(csv_path, encoding="utf-8-sig", newline="") as f:
        rows = list(csv.reader(f))
    header = rows[0]
    if "en" in header:
        column = header.index("en")
    elif "en-us" in header:
        column = header.index("en-us")
    else:
        raise ListingError(f"{csv_path}: no English column (en or en-us) in {header}")
    values = {row[0]: (row[column] if len(row) > column else "") for row in rows[1:] if row}
    fixed = {}
    for field, key in FIXED_FIELDS.items():
        if field not in values:
            raise ListingError(f"{csv_path}: row {field} is missing")
        fixed[key] = values[field]
    keywords = [values[f"SearchTerm{i}"] for i in range(1, 8) if values.get(f"SearchTerm{i}")]
    features = [values[f"Feature{i}"] for i in range(1, 21) if values.get(f"Feature{i}")]
    return fixed, keywords, features


def png_size(path):
    """(width, height) from a PNG's IHDR, or None when the file is not a PNG."""
    with open(path, "rb") as f:
        head = f.read(24)
    if len(head) < 24 or head[:8] != b"\x89PNG\r\n\x1a\n" or head[12:16] != b"IHDR":
        return None
    return struct.unpack(">II", head[16:24])


def screenshot_folder(shots_root, play):
    """The folder under store-screenshots/windows/ for a Play locale, or None. Any of these names matches,
    case-insensitively: the Play code (fi-FI), the Store key (fi-fi), the Store's other codes (de for de-DE,
    he for iw-IL) and the Android resource code the capture script writes (iw, pt-rBR, b+sr+RS, zh-rCN).
    No name outranks another: two different folders matching one language is a ListingError."""
    if not shots_root.is_dir():
        return None
    folders = {p.name.lower(): p.name for p in shots_root.iterdir() if p.is_dir()}
    key, aliases = store_locales.MS_STORE_LOCALES[play]
    names = (play, key, *aliases, *([ANDROID_FOLDER[play]] if play in ANDROID_FOLDER else []))
    found = sorted({folders[n.lower()] for n in names if n.lower() in folders})
    if len(found) > 1:
        raise ListingError(f"{SCREENSHOTS}: {', '.join(found)} all hold screenshots for {play}; keep one folder")
    return found[0] if found else None


def _load_yaml(path):
    import yaml  # only `build` needs PyYAML; `apply` runs on the standard library
    with open(path, encoding="utf-8") as f:
        return yaml.safe_load(f)


def build_listing(root, languages=None):
    """(payload, zip files {name: path}, problems) for the Play locales in `languages` (all when None)."""
    root = Path(root)
    problems = []
    wanted = languages or sorted(store_locales.MS_STORE_LOCALES)
    translations = root / TRANSLATIONS
    for path in sorted(translations.glob("*.yaml")):
        if path.stem not in store_locales.MS_STORE_LOCALES:
            problems.append(f"{TRANSLATIONS / path.name}: no Microsoft Store language for {path.stem} "
                            "(add it to store_locales.MS_STORE_LOCALES)")
    fixed, keywords, features = read_fixed_fields(root / LISTING_CSV)
    if len(keywords) > MAX_KEYWORDS:
        problems.append(f"{LISTING_CSV}: {len(keywords)} search terms, the Store takes at most {MAX_KEYWORDS}")
    problems += [f"{LISTING_CSV}: search term '{k}' is longer than {KEYWORD_MAX} characters"
                 for k in keywords if len(k) > KEYWORD_MAX]
    if len(features) > MAX_FEATURES:
        problems.append(f"{LISTING_CSV}: {len(features)} features, the Store takes at most {MAX_FEATURES}")
    problems += [f"{LISTING_CSV}: feature '{x[:40]}...' is longer than {FEATURE_MAX} characters"
                 for x in features if len(x) > FEATURE_MAX]

    shots_root = root / SCREENSHOTS
    english_folder = screenshot_folder(shots_root, ENGLISH)
    files, checked = {}, {}
    payload = {"productId": PRODUCT_ID, "languages": {}}
    for play in wanted:
        key, aliases = store_locales.MS_STORE_LOCALES[play]
        rel = TRANSLATIONS / f"{play}.yaml"
        if not (root / rel).is_file():
            problems.append(f"{rel}: missing")
            continue
        data = _load_yaml(root / rel) or {}
        base = dict(fixed)
        for field, api_field in TEXT_FIELDS.items():
            text = data.get(field)
            if not isinstance(text, str) or not text.strip():
                problems.append(f"{rel}: {field} is missing or empty")
                continue
            text = text.strip()
            if len(text) > TEXT_LIMITS[field]:
                problems.append(f"{rel}: {field} is {len(text)} characters, limit {TEXT_LIMITS[field]}")
            if BETA_RE.search(text):
                problems.append(f"{rel}: {field} contains the word 'beta'; the listing describes the released app")
            base[api_field] = text
        base["keywords"] = list(keywords)
        if play == ENGLISH:
            base["features"] = list(features)

        folder = screenshot_folder(shots_root, play)
        fallback = folder is None or (play != ENGLISH and folder == english_folder)
        folder = folder or english_folder
        names = []
        if folder is None:
            problems.append(f"{SCREENSHOTS}: no screenshots for {play} and no English folder (en) to fall back to")
        else:
            pngs = sorted(p for p in (shots_root / folder).iterdir() if p.is_file() and SCREENSHOT_RE.match(p.name))
            if not pngs:
                problems.append(f"{SCREENSHOTS / folder}: no screenshots (NN-name.png) for {play}")
            if len(pngs) > MAX_SCREENSHOTS:
                problems.append(f"{SCREENSHOTS / folder}: {folder}: {len(pngs)} screenshots, "
                                f"the Store takes at most {MAX_SCREENSHOTS}")
            for p in pngs:
                name = f"{folder}-{p.name}"
                if name not in checked:
                    checked[name] = _check_png(p, SCREENSHOTS / folder / p.name)
                    if checked[name]:
                        problems.append(checked[name])
                    files[name] = p
                names.append(name)
        payload["languages"][key] = {
            "play": play, "aliases": list(aliases), "baseListing": base, "screenshots": names,
            "screenshotFolder": folder, "screenshotFallback": fallback,
        }
    return payload, files, problems


def _check_png(path, rel):
    size = png_size(path)
    if size is None:
        return f"{rel}: not a PNG"
    w, h = size
    if not (MIN_SIZE[0] <= w <= MAX_SIZE[0] and MIN_SIZE[1] <= h <= MAX_SIZE[1]):
        return (f"{rel}: {w}x{h}, desktop screenshots must be between {MIN_SIZE[0]}x{MIN_SIZE[1]} and "
                f"{MAX_SIZE[0]}x{MAX_SIZE[1]} (landscape; ours are 1920x1080)")
    return None


def write_outputs(payload, files, out):
    """Write listing.json and images.zip (flat: file names are `<folder>-NN-name.png`) under `out`."""
    out = Path(out)
    out.mkdir(parents=True, exist_ok=True)
    (out / "listing.json").write_text(json.dumps(payload, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    with zipfile.ZipFile(out / "images.zip", "w", zipfile.ZIP_STORED) as z:
        for name in sorted(files):
            z.write(files[name], name)


def format_build_summary(payload):
    lines = [f"{'Store':<11} {'Play':<6} {'descr':>5} {'short':>5} {'notes':>5}  screenshots"]
    for key in sorted(payload["languages"]):
        e = payload["languages"][key]
        b = e["baseListing"]
        source = f"{len(e['screenshots'])} from {e['screenshotFolder']}" + (" (fallback)" if e["screenshotFallback"] else "")
        lines.append(f"{key:<11} {e['play']:<6} {len(b.get('description', '')):>5} "
                     f"{len(b.get('shortDescription', '')):>5} {len(b.get('releaseNotes', '')):>5}  {source}")
    return "\n".join(lines)


# ---------------------------------------------------------------------------------------------------------- merge


def merge_listings(submission, payload):
    """A copy of `submission` whose listings carry the payload's texts and screenshots. Nothing but `listings` changes;
    existing desktop screenshots become PendingDelete, other images (logos) stay, unmanaged languages stay."""
    merged = copy.deepcopy(submission)
    listings = merged.setdefault("listings", {}) or {}
    merged["listings"] = listings
    seed = _english_seed(listings, payload)
    for key, entry in payload["languages"].items():
        # Several existing listings may match one language (en and en-us after a CSV import): each gets the same texts
        # and screenshots, each its own image list.
        targets = listing_keys(listings, key, entry) or [key]
        for target in targets:
            listing = listings.get(target) or {"baseListing": {"features": [], **copy.deepcopy(seed)},
                                               "platformOverrides": {}}
            listings[target] = listing
            base = listing.setdefault("baseListing", {})
            for field, value in copy.deepcopy(entry["baseListing"]).items():
                base[field] = value
            images = []
            for image in base.get("images") or []:
                if image.get("imageType") == "Screenshot":
                    if image.get("fileStatus") == "PendingUpload":
                        continue  # an upload nobody made; it cannot be in our zip
                    image = dict(image, fileStatus="PendingDelete")
                images.append(image)
            images += [{"fileName": name, "fileStatus": "PendingUpload", "imageType": "Screenshot", "description": ""}
                       for name in entry["screenshots"]]
            base["images"] = images
    return merged


def _english_seed(listings, payload):
    """The unmanaged baseListing fields of the existing English listing (privacy policy, website, support contact,
    hardware, copyright, license terms ...): a new language's listing starts from them, because the Store wants them in
    every listing. Not what this tool manages, and never images or features."""
    managed = {"images", "features"}
    for entry in payload["languages"].values():
        managed |= set(entry["baseListing"])
    key, aliases = store_locales.MS_STORE_LOCALES[ENGLISH]
    target = listing_key(listings, key, {"aliases": aliases})
    base = (listings.get(target) or {}).get("baseListing") or {} if target else {}
    return {f: v for f, v in base.items() if f not in managed}


def listing_keys(listings, key, entry):
    """Every existing listing key that is this payload language (its key or an alias, case-insensitive)."""
    codes = {key, *entry.get("aliases", ())}
    return [k for k in listings if k.lower() in codes]


def listing_key(listings, key, entry):
    keys = listing_keys(listings, key, entry)
    return keys[0] if keys else None


# ------------------------------------------------------------------------------------------------------------ API


# Seconds a request may take; the cleanup after a cancel shortens it (the runner kills the step ~10 s after the first
# signal).
REQUEST_TIMEOUT = 300
CLEANUP_TIMEOUT = 4


def _default_transport(method, url, headers, body):
    """(status, body); a network failure (no HTTP answer) raises OSError, which never carries the URL here."""
    request = urllib.request.Request(url, data=body, method=method, headers=headers)
    try:
        with urllib.request.urlopen(request, timeout=REQUEST_TIMEOUT) as response:
            return response.status, response.read()
    except urllib.error.HTTPError as e:
        return e.code, e.read()


class StoreApi:
    """The submission API calls this tool needs. `transport(method, url, headers, body) -> (status, bytes)` is the
    network seam for tests. Error messages carry the API's answer, never the token, the secret or the SAS URL."""

    def __init__(self, tenant, client_id, client_secret, product_id=PRODUCT_ID, transport=_default_transport,
                 sleep=time.sleep):
        self.tenant, self.client_id, self.client_secret = tenant, client_id, client_secret
        self.sleep = sleep
        self.product_id = product_id
        self.transport = transport
        self._token = None

    def _send(self, method, url, headers, body, what, retry=True, retries=3, backoff=10):
        """One request. `retry` only for idempotent requests: a POST that creates or commits is sent once, because
        a lost answer can hide a success (a second create or commit would fail on the first one's result)."""
        attempts = retries if retry else 1
        for attempt in range(attempts):
            try:
                status, data = self.transport(method, url, headers, body)
            except (OSError, http.client.IncompleteRead) as e:  # no answer or a cut one; the message names the request, never the URL (SAS) or headers
                if attempt < attempts - 1:
                    self.sleep(backoff * (attempt + 1))
                    continue
                raise ApiError(f"{what}: network error ({type(e).__name__})") from None
            if status in (429, 500, 502, 503, 504) and attempt < attempts - 1:
                self.sleep(backoff * (attempt + 1))
                continue
            if status >= 400:
                text = data.decode("utf-8", "replace")[:2000] if data else ""
                raise ApiError(f"{what}: HTTP {status} {text}".strip())
            return data
        raise AssertionError("unreachable")

    def token(self):
        if self._token is None:
            form = urllib.parse.urlencode({
                "grant_type": "client_credentials", "client_id": self.client_id,
                "client_secret": self.client_secret, "resource": "https://manage.devcenter.microsoft.com",
            }).encode()
            data = self._send("POST", TOKEN_URL.format(tenant=urllib.parse.quote(self.tenant)),
                              {"Content-Type": "application/x-www-form-urlencoded"}, form, "token request")
            self._token = json.loads(data)["access_token"]
        return self._token

    def call(self, method, path="", body=None, retry=True, retries=3, backoff=10):
        headers = {"Authorization": f"Bearer {self.token()}"}
        data = None
        if body is not None:
            headers["Content-Type"] = "application/json"
            data = json.dumps(body, ensure_ascii=False).encode("utf-8")
        url = API_BASE + self.product_id + path
        answer = self._send(method, url, headers, data, f"{method} applications/{self.product_id}{path}", retry=retry,
                             retries=retries, backoff=backoff)
        return json.loads(answer) if answer and answer.strip() else None

    def get_app(self):
        return self.call("GET")

    def create_submission(self):
        return self.call("POST", "/submissions", retry=False)

    def get_submission(self, sid):
        return self.call("GET", f"/submissions/{sid}")

    def update_submission(self, sid, submission):
        return self.call("PUT", f"/submissions/{sid}", submission)

    def delete_submission(self, sid, quick=False):
        """`quick`: the cleanup after a cancel signal; one retry, short timeout, so it fits before the runner's SIGKILL.
        (The token was fetched by the first call of the run, so no login happens here.)"""
        if not quick:
            # Normal error path: a transient 5xx/timeout is retried a few times (waits 3 s, 6 s, 9 s).
            return self.call("DELETE", f"/submissions/{sid}", retries=4, backoff=3)
        global REQUEST_TIMEOUT
        saved, REQUEST_TIMEOUT = REQUEST_TIMEOUT, CLEANUP_TIMEOUT
        try:
            return self.call("DELETE", f"/submissions/{sid}", retries=2, backoff=1)
        finally:
            REQUEST_TIMEOUT = saved

    def commit(self, sid):
        return self.call("POST", f"/submissions/{sid}/commit", retry=False)

    def status(self, sid):
        return self.call("GET", f"/submissions/{sid}/status")

    def upload(self, sas_url, data, block_size=4 * 1024 * 1024):
        """Upload `data` to the submission's SAS blob URL as a block blob: Put Block per chunk, then Put Block List
        (works for any size and SAS version)."""
        sep = "&" if "?" in sas_url else "?"
        ids = []
        for n, start in enumerate(range(0, max(len(data), 1), block_size)):
            block_id = base64.b64encode(f"block-{n:08d}".encode()).decode()
            ids.append(block_id)
            url = f"{sas_url}{sep}comp=block&blockid={urllib.parse.quote(block_id, safe='')}"
            self._send("PUT", url, {"Content-Type": "application/octet-stream"},
                       data[start:start + block_size], f"upload of block {n}")
        xml = '<?xml version="1.0" encoding="utf-8"?>\n<BlockList>\n' + \
              "".join(f"<Latest>{i}</Latest>\n" for i in ids) + "</BlockList>\n"
        self._send("PUT", f"{sas_url}{sep}comp=blocklist", {"Content-Type": "application/xml"},
                   xml.encode(), "upload of the block list")


# ---------------------------------------------------------------------------------------------------------- apply


def pending_refusal(app):
    pending = (app.get("pendingApplicationSubmission") or {}).get("id")
    if pending:
        return (f"The product already has a pending submission ({pending}); only one can exist at a time. Wait until "
                f"it is published, or delete it in Partner Center ({PARTNER_CENTER}), then run this workflow again.")
    if not (app.get("lastPublishedApplicationSubmission") or {}).get("id"):
        return f"The product has no published submission yet; the first one is made in Partner Center ({PARTNER_CENTER})."
    return None


def _norm(text):
    """Text as compared after the round trip: the Store may store CRLF line ends or trim whitespace."""
    return "\n".join(line.rstrip() for line in (text or "").replace("\r\n", "\n").split("\n")).strip()


def _verify(submission, payload, log):
    """Per-language summary of what the Store holds after the update; raise when a language was dropped."""
    listings = submission.get("listings") or {}
    missing = []
    log(f"{'language':<11} {'key':<11} {'descr':>5} {'short':>5} {'notes':>5} {'shots':>5}  result")
    for key in sorted(payload["languages"]):
        entry = payload["languages"][key]
        targets = listing_keys(listings, key, entry)
        if not targets:
            missing.append(key)
            log(f"{key:<11} {'-':<11} {'':>5} {'':>5} {'':>5} {'':>5}  MISSING (the Store did not keep it)")
            continue
        expected = entry["baseListing"]
        source = entry["screenshotFolder"] + (" (fallback)" if entry["screenshotFallback"] else "")
        for target in targets:  # every matching listing must hold the payload
            base = listings[target].get("baseListing") or {}
            shots = [i for i in base.get("images") or [] if i.get("imageType") == "Screenshot"
                     and i.get("fileStatus") != "PendingDelete"]
            same = all(_norm(base.get(f)) == _norm(expected.get(f)) for f in ("description", "shortDescription", "releaseNotes"))
            result = "ok" if same and len(shots) == len(entry["screenshots"]) else "DIFFERS from the payload"
            if result != "ok" and key not in missing:
                missing.append(key)
            log(f"{key:<11} {target:<11} {len(base.get('description') or ''):>5} "
                f"{len(base.get('shortDescription') or ''):>5} {len(base.get('releaseNotes') or ''):>5} "
                f"{len(shots):>5}  {result}, screenshots from {source}")
    others = sorted(k for k in listings if all(listing_key({k: 0}, key, e) is None
                                               for key, e in payload["languages"].items()))
    if others:
        log(f"Listings left as they were: {', '.join(others)}")
    if missing:
        raise ApiError(f"the Store did not keep the listing of: {', '.join(missing)}")


def _wait_for_commit(api, sid, log, sleep, timeout=30 * 60, interval=30):
    waited = 0
    while True:
        status = api.status(sid) or {}
        state = status.get("status")
        log(f"Submission {sid}: {state}")
        if state in ACCEPTED:
            return state
        if state not in ("CommitStarted", "PendingCommit", None):
            details = status.get("statusDetails") or {}
            errors = "; ".join(f"{e.get('code')}: {e.get('details')}" for e in details.get("errors") or [])
            raise ApiError(f"submission {sid} ended in {state}: {errors or 'no details'} (see {PARTNER_CENTER})")
        if waited >= timeout:
            raise ApiError(f"submission {sid} still {state} after {timeout // 60} minutes; check it in {PARTNER_CENTER}")
        sleep(interval)
        waited += interval


def _fill_draft(api, app, out, submission_id, log, block_size):
    """Write the listing into the product's existing pending submission. It is not ours to delete and never committed:
    a failure leaves it as it is."""
    pending = (app.get("pendingApplicationSubmission") or {}).get("id")
    if not submission_id:
        raise Refused("mode fill-draft needs submission_id: the pending submission to fill")
    if pending != submission_id:
        raise Refused(f"Submission {submission_id} is not the product's pending submission "
                      f"(pending: {pending or 'none'}); nothing written.")
    payload = json.loads((out / "listing.json").read_text(encoding="utf-8"))
    archive = (out / "images.zip").read_bytes()
    try:
        submission = api.get_submission(submission_id) or {}
        upload_url = submission.get("fileUploadUrl")
        if upload_url:
            log(f"::add-mask::{upload_url}")
        if not upload_url:
            raise ApiError(f"submission {submission_id} has no fileUploadUrl for the images (Partner Center may have "
                           f"closed it for uploads)")
        # Existing keys keep their casing: merge_listings matches case-insensitively and writes into them.
        merged = merge_listings(submission, payload)
        merged["friendlyName"] = f"{FRIENDLY_PREFIX} {time.strftime('%Y-%m-%d %H:%M', time.gmtime())}"
        api.update_submission(submission_id, merged)
        api.upload(upload_url, archive, block_size=block_size)
        log(f"Uploaded images.zip ({len(archive) // 1024} KiB)")
        _verify(api.get_submission(submission_id) or {}, payload, log)
    except BaseException:
        log(f"fill-draft failed; submission {submission_id} was left as it is (not committed, not deleted).")
        raise
    log(f"Filled submission {submission_id}; it is NOT committed. Reload Partner Center ({PARTNER_CENTER}) to see the "
        f"listings. Press Submit there, or run:\n"
        f"  gh workflow run ms-store-listing.yml -f mode=commit-draft -f submission_id={submission_id}")
    return {"submissionId": submission_id, "status": "PendingCommit"}


def apply_listing(api, out, mode, submission_id="", log=print, sleep=time.sleep, block_size=4 * 1024 * 1024):
    """Run one listing update; returns {"submissionId", "status"}. See the module docstring for the modes."""
    if not callable(log):
        stream = log
        log = lambda line: print(line, file=stream)  # noqa: E731
    out = Path(out)
    app = api.get_app()
    if mode == "commit-draft":
        pending = (app.get("pendingApplicationSubmission") or {}).get("id")
        if not submission_id:
            raise Refused("mode commit-draft needs submission_id: the id the draft run printed")
        if pending != submission_id:
            raise Refused(f"Submission {submission_id} is not the product's pending submission "
                          f"(pending: {pending or 'none'}); nothing committed.")
        # Ownership by content: the pending submission must hold exactly what this repo's payload says (the same
        # inputs as the draft run). Someone else's submission, or one edited in Partner Center, differs.
        payload = json.loads((out / "listing.json").read_text(encoding="utf-8"))
        try:
            _verify(api.get_submission(submission_id) or {}, payload, log)
        except ApiError as e:
            raise Refused(f"Submission {submission_id} does not match the listing built from this repository ({e}); "
                          f"nothing committed. Run the draft again (same languages), or commit it in Partner Center "
                          f"({PARTNER_CENTER}) if it is yours.") from None
        api.commit(submission_id)
        state = _wait_for_commit(api, submission_id, log, sleep)
        log(f"Committed draft {submission_id}: {state}. Certification follows; see {PARTNER_CENTER}")
        return {"submissionId": submission_id, "status": state}
    if mode == "fill-draft":
        return _fill_draft(api, app, out, submission_id, log, block_size)
    if mode not in ("draft", "submit"):
        raise ListingError(f"unknown mode {mode}")

    refusal = pending_refusal(app)
    if refusal:
        raise Refused(refusal)
    payload = json.loads((out / "listing.json").read_text(encoding="utf-8"))
    archive = (out / "images.zip").read_bytes()

    try:
        created = api.create_submission()
    except ApiError as e:
        # The create is sent once; its answer may be lost after the Store made the submission. Name it, never delete it
        # (it cannot be told apart from someone else's).
        try:
            pending = (api.get_app().get("pendingApplicationSubmission") or {}).get("id")
        except ApiError:
            pending = None
        hint = (f" The product now has a pending submission {pending}; if this run made it, delete it in Partner "
                f"Center ({PARTNER_CENTER})." if pending else "")
        raise ApiError(f"{e}.{hint}") from None
    sid = created["id"]
    upload_url = created.get("fileUploadUrl")
    commit_attempted = False
    try:
        # Inside the try: a signal right after the create still deletes the submission.
        if upload_url:
            log(f"::add-mask::{upload_url}")  # the SAS URL is a credential; mask it before any other output
        log(f"Created submission {sid} (a copy of published submission {app['lastPublishedApplicationSubmission']['id']})")
        merged = merge_listings(created, payload)
        merged["friendlyName"] = f"{FRIENDLY_PREFIX} {time.strftime('%Y-%m-%d %H:%M', time.gmtime())}"  # label only
        api.update_submission(sid, merged)
        if not upload_url:
            raise ApiError("the new submission has no fileUploadUrl for the images")
        api.upload(upload_url, archive, block_size=block_size)
        log(f"Uploaded images.zip ({len(archive) // 1024} KiB)")
        _verify(api.get_submission(sid) or {}, payload, log)
        if mode == "submit":
            # From here on the submission may be in certification even when the commit call fails: never delete it.
            commit_attempted = True
            api.commit(sid)
            state = _wait_for_commit(api, sid, log, sleep)
            log(f"Submission {sid} committed: {state}. Certification follows; see {PARTNER_CENTER}")
            return {"submissionId": sid, "status": state}
    except BaseException as failure:
        signalled = isinstance(failure, (KeyboardInterrupt, SystemExit))  # _terminate raises KeyboardInterrupt
        if not commit_attempted:
            # The runner follows SIGINT with SIGTERM ~7 s later and SIGKILL ~2.5 s after that: a second signal must
            # not abort the delete.
            saved = _ignore_cancel_signals()
            try:
                api.delete_submission(sid, quick=signalled)
                log(f"Deleted the incomplete submission {sid} this run created.")
            except Exception as e:  # keep the original error
                log(f"Could not delete submission {sid} ({e}); delete it in Partner Center ({PARTNER_CENTER}).")
            finally:
                _restore_signals(saved)
        raise
    log(f"Draft submission {sid} is ready and NOT committed. Review it in Partner Center ({PARTNER_CENTER}) without "
        f"editing it there (an edit in Partner Center ends API control of the submission). Images are processed at "
        f"commit. To send it to certification run:\n"
        f"  gh workflow run ms-store-listing.yml -f mode=commit-draft -f submission_id={sid}\n"
        f"To drop it, delete the submission in Partner Center.")
    return {"submissionId": sid, "status": "PendingCommit"}


# ------------------------------------------------------------------------------------------------------------ CLI


def _terminate(signum, frame):
    raise KeyboardInterrupt(f"signal {signum}")


def _ignore_cancel_signals():
    saved = {}
    for sig in (signal.SIGINT, signal.SIGTERM):
        try:
            saved[sig] = signal.signal(sig, signal.SIG_IGN)
        except ValueError:  # not the main thread
            pass
    return saved


def _restore_signals(saved):
    for sig, handler in saved.items():
        signal.signal(sig, handler)


def _make_logger(path):
    """log(line): stdout (where the runner reads `::add-mask::`) and, when `path` is given, that file without the mask
    lines, so the masked SAS URL never reaches the step summary built from it."""
    def log(line, stdout=True):
        if stdout:
            print(line, flush=True)
        if path and not line.startswith("::add-mask::"):
            with open(path, "a", encoding="utf-8") as f:
                f.write(line + "\n")
    return log


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    sub = parser.add_subparsers(dest="command", required=True)
    b = sub.add_parser("build", help="build listing.json and images.zip offline")
    b.add_argument("--root", default=str(Path(__file__).resolve().parents[2]))
    b.add_argument("--out", default=None)
    b.add_argument("--languages", default="")
    b.add_argument("--dry-run", action="store_true", help="accepted for clarity; build never calls the Store")
    a = sub.add_parser("apply", help="update the Store listing (needs credentials)")
    a.add_argument("--out", default=None)
    a.add_argument("--mode", required=True, choices=["draft", "submit", "commit-draft", "fill-draft"])
    a.add_argument("--submission-id", default="")
    a.add_argument("--log-file", default=None,
                   help="also append the output here, without ::add-mask:: lines (the SAS URL must not reach the summary)")
    args = parser.parse_args(argv)

    try:
        if args.command == "build":
            root = Path(args.root)
            out = Path(args.out) if args.out else root / DEFAULT_OUT
            payload, files, problems = build_listing(root, resolve_languages(args.languages))
            for problem in problems:
                print(problem, file=sys.stderr)
            if problems:
                print(f"{len(problems)} problem(s); nothing written", file=sys.stderr)
                return 1
            write_outputs(payload, files, out)
            print(format_build_summary(payload))
            print(f"Wrote {out / 'listing.json'} ({len(payload['languages'])} languages) and "
                  f"{out / 'images.zip'} ({len(files)} images)")
            return 0
        out = Path(args.out) if args.out else Path(__file__).resolve().parents[2] / DEFAULT_OUT
        logger = _make_logger(args.log_file)
        if args.submission_id and not re.fullmatch(r"\d{1,30}", args.submission_id):
            raise ListingError("submission id must be digits")
        # A cancelled workflow run sends SIGINT, then SIGTERM: both unwind through the cleanup of apply_listing.
        signal.signal(signal.SIGTERM, _terminate)
        signal.signal(signal.SIGINT, _terminate)
        env = {k: os.environ.get(k, "") for k in
               ("WINDOWS_STORE_TENANT_ID", "WINDOWS_STORE_CLIENT_ID", "WINDOWS_STORE_CLIENT_SECRET")}
        missing = [k for k, v in env.items() if not v]
        if missing:
            raise ListingError(f"missing environment: {', '.join(missing)} (environment 'And Bible Builds')")
        api = StoreApi(env["WINDOWS_STORE_TENANT_ID"], env["WINDOWS_STORE_CLIENT_ID"],
                       env["WINDOWS_STORE_CLIENT_SECRET"])
        apply_listing(api, out, args.mode, submission_id=args.submission_id, log=logger)
        return 0
    except (ListingError, Refused, ApiError) as e:
        message = f"{type(e).__name__}: {e}"
        print(message, file=sys.stderr)
        if args.command == "apply":
            logger(message, stdout=False)
        return 1


if __name__ == "__main__":
    sys.exit(main())
