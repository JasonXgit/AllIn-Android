# AllIn: uploads the Google Play store listing (text + pictures) from play-store/ in one Play "edit".
# Needs the service account JSON in env PLAY_SERVICE_ACCOUNT_JSON, with "Manage store presence" for the app.
#   play-store/listing/{title,short_description,full_description}.txt
#   play-store/images/icon.png, featureGraphic.png, phoneScreenshots/*.png (sorted by name; replaced only if present)
import glob, json, os, sys
import requests
from google.oauth2 import service_account
from google.auth.transport.requests import Request

PKG = os.environ.get("PLAY_PACKAGE", "com.castleapps.allin")
ROOT = sys.argv[1] if len(sys.argv) > 1 else "play-store"
API = f"https://androidpublisher.googleapis.com/androidpublisher/v3/applications/{PKG}/edits"
UPLOAD = f"https://androidpublisher.googleapis.com/upload/androidpublisher/v3/applications/{PKG}/edits"

creds = service_account.Credentials.from_service_account_info(
    json.loads(os.environ["PLAY_SERVICE_ACCOUNT_JSON"]),
    scopes=["https://www.googleapis.com/auth/androidpublisher"])
creds.refresh(Request())
s = requests.Session()
s.headers["Authorization"] = f"Bearer {creds.token}"

def call(method, url, **kw):
    r = s.request(method, url, **kw)
    if r.status_code >= 300:
        sys.exit(f"{method} {url.split('/edits')[-1]} -> {r.status_code}: {r.text}")
    return r.json() if r.content else {}

def read(name):
    with open(os.path.join(ROOT, "listing", name), encoding="utf-8") as f:
        return f.read().strip()

edit = call("POST", API)["id"]
lang = call("GET", f"{API}/{edit}/details").get("defaultLanguage") or "en-US"
print("Default language:", lang)

listing = {"language": lang, "title": read("title.txt"),
           "shortDescription": read("short_description.txt"), "fullDescription": read("full_description.txt")}
assert len(listing["title"]) <= 30 and len(listing["shortDescription"]) <= 80 and len(listing["fullDescription"]) <= 4000
call("PUT", f"{API}/{edit}/listings/{lang}", json=listing)
print("Text updated")

def replace(kind, files):
    files = [f for f in files if os.path.isfile(f)]
    if not files:
        print(f"{kind}: no files, left as is")
        return
    call("DELETE", f"{API}/{edit}/listings/{lang}/{kind}")
    for f in files:
        ctype = "image/png" if f.lower().endswith(".png") else "image/jpeg"
        with open(f, "rb") as fh:
            call("POST", f"{UPLOAD}/{edit}/listings/{lang}/{kind}?uploadType=media",
                 data=fh.read(), headers={"Content-Type": ctype})
    print(f"{kind}: uploaded {len(files)}")

img = os.path.join(ROOT, "images")
replace("icon", [os.path.join(img, "icon.png")])
replace("featureGraphic", [os.path.join(img, "featureGraphic.png")])
replace("phoneScreenshots", sorted(glob.glob(os.path.join(img, "phoneScreenshots", "*.png"))
                                   + glob.glob(os.path.join(img, "phoneScreenshots", "*.jpg"))))

call("POST", f"{API}/{edit}:commit")
print("Committed: the store listing is live")
