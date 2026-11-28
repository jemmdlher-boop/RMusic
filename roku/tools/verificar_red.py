# -*- coding: utf-8 -*-
"""
Reproduce desde la PC, paso a paso, las peticiones que hace el canal RMusic para Roku
(source/engine/*.brs): sesión anónima de Spotify Web, Inicio, búsqueda, álbum, artista,
playlist, coincidencia en YouTube Music, enlace de audio VISIONOS, descarga por bloques de 1 MB
y letras de LRCLIB. Mismas URL, mismas cabeceras, mismos cuerpos JSON.

Uso:  python tools/verificar_red.py
Solo usa la biblioteca estándar de Python.
"""
import base64, hashlib, hmac, json, re, struct, sys, time, unicodedata, urllib.parse, urllib.request, urllib.error, gzip, uuid

BROWSER_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
VISIONOS_UA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Safari/605.1.15"
ANDROID_UA = "com.google.android.youtube/20.10.38 (Linux; U; Android 11) gzip"
MUSIC_VERSION = "1.20240801.01.00"
QUERY_URL = "https://api-partner.spotify.com/pathfinder/v2/query"
TOTP_SECRET = [44, 55, 47, 42, 70, 40, 34, 114, 76, 74, 50, 111, 120, 97, 75, 76, 94, 102, 43, 69, 49, 120, 118, 80, 64, 78]
HASH = {
    "searchDesktop": "fcad5a3e0d5af727fb76966f06971c19cfa2275e6ff7671196753e008611873c",
    "home": "3a67ee0ea6abad2ebad2e588a9aa130fc98d6b553f5b05ac6467503d02133bdc",
    "getAlbum": "b9bfabef66ed756e5e13f68a942deb60bd4125ec1f1be8cc42769dc0259b4b10",
    "getTrack": "612585ae06ba435ad26369870deaae23b5c8800a256cd8a57e08eddc25a37294",
    "queryArtistOverview": "446130b4a0aa6522a686aafccddb0ae849165b5e0436fd802f96e0243617b5d8",
    "queryArtistDiscographyAll": "5e07d323febb57b4a56a42abbf781490e58764aa45feb6e3dc0591564fc56599",
    "fetchPlaylist": "bb67e0af06e8d6f52b531f97468ee4acd44cd0f82b988e15c2ea47b1148efc77",
}
ACCEPT_LANGUAGE = "es-MX,es;q=0.9,en;q=0.5"   # el canal lo arma con roDeviceInfo.GetCurrentLocale()

ok_count = 0
fail_count = 0


def check(label, cond, extra=""):
    global ok_count, fail_count
    if cond:
        ok_count += 1
        print("  OK   " + label + ("  " + extra if extra else ""))
    else:
        fail_count += 1
        print("  FALLA " + label + ("  " + extra if extra else ""))


def http(url, method="GET", headers=None, body=None, timeout=20):
    req = urllib.request.Request(url, data=body.encode("utf-8") if body is not None else None, method=method)
    for k, v in (headers or {}).items():
        req.add_header(k, v)
    req.add_header("Accept-Encoding", "gzip")  # roUrlTransfer.EnableEncodings(true)
    try:
        resp = urllib.request.urlopen(req, timeout=timeout)
        code = resp.status
    except urllib.error.HTTPError as e:
        resp = e
        code = e.code
    raw = resp.read()
    if resp.headers.get("Content-Encoding") == "gzip":
        raw = gzip.decompress(raw)
    return code, raw, resp.headers


# ------------------------------------------------------------------ Spotify (SpotifyWeb.brs)

def totp(now=None):
    joined = "".join(str(b ^ ((i % 33) + 9)) for i, b in enumerate(TOTP_SECRET))
    counter = int((now or time.time()) // 30)
    # el canal: 4 bytes en cero + contador de 32 bits big-endian
    msg = b"\x00\x00\x00\x00" + struct.pack(">I", counter)
    h = hmac.new(joined.encode("ascii"), msg, hashlib.sha1).digest()
    o = h[-1] & 0x0F
    code = ((h[o] & 0x7F) << 24) | (h[o + 1] << 16) | (h[o + 2] << 8) | h[o + 3]
    return "%06d" % (code % 1000000)


class Spotify:
    def __init__(self):
        self.cookies = {}
        self.client_version = ""
        self.device_id = ""
        self.access = ""
        self.client_id = ""
        self.client_token = ""

    def keep_cookies(self, headers):
        for line in headers.get_all("Set-Cookie") or []:
            m = re.match(r"^([^=;]+)=([^;]*)", line)
            if m:
                self.cookies[m.group(1).strip()] = m.group(2).strip()
                if m.group(1).strip() == "sp_t":
                    self.device_id = m.group(2).strip()

    def cookie_header(self):
        return "; ".join(k + "=" + v for k, v in self.cookies.items())

    def open_page(self):
        code, body, headers = http("https://open.spotify.com", headers={"User-Agent": BROWSER_UA, "Accept-Language": ACCEPT_LANGUAGE})
        check("open.spotify.com HTTP %d" % code, code == 200, "%d KB" % (len(body) // 1024))
        self.keep_cookies(headers)
        m = re.search(r'<script id="appServerConfig" type="text/plain">([^<]+)</script>', body.decode("utf-8", "replace"))
        if m:
            cfg = json.loads(base64.b64decode(m.group(1)))
            self.client_version = cfg.get("clientVersion", "")
        check("appServerConfig.clientVersion", bool(self.client_version), self.client_version)
        check("cookie sp_t", bool(self.device_id), self.device_id[:8] + "…")

    def token(self):
        code6 = totp()
        url = ("https://open.spotify.com/api/token?reason=init&productType=web-player&totp=%s&totpVer=61&totpServer=%s" % (code6, code6))
        headers = {"User-Agent": BROWSER_UA, "Accept": "application/json"}
        if self.cookies:
            headers["Cookie"] = self.cookie_header()
        code, body, h = http(url, headers=headers)
        self.keep_cookies(h)
        data = json.loads(body) if code == 200 else {}
        self.access = data.get("accessToken", "")
        self.client_id = data.get("clientId", "")
        check("api/token (TOTP v61) HTTP %d" % code, bool(self.access), "expira %s" % data.get("accessTokenExpirationTimestampMs"))

    def clienttoken(self):
        if not self.device_id:
            self.device_id = uuid.uuid4().hex
        payload = {"client_data": {"client_version": self.client_version, "client_id": self.client_id,
                                   "js_sdk_data": {"device_brand": "unknown", "device_model": "unknown", "os": "windows",
                                                   "os_version": "NT 10.0", "device_id": self.device_id, "device_type": "computer"}}}
        code, body, _ = http("https://clienttoken.spotify.com/v1/clienttoken", "POST",
                             {"Content-Type": "application/json", "Accept": "application/json", "User-Agent": BROWSER_UA}, json.dumps(payload))
        data = json.loads(body) if code == 200 else {}
        self.client_token = (data.get("granted_token") or {}).get("token", "")
        check("clienttoken HTTP %d" % code, data.get("response_type") == "RESPONSE_GRANTED_TOKEN_RESPONSE" and bool(self.client_token))

    def query(self, op, variables):
        payload = {"variables": variables, "operationName": op,
                   "extensions": {"persistedQuery": {"version": 1, "sha256Hash": HASH[op]}}}
        code, body, _ = http(QUERY_URL, "POST", {
            "Authorization": "Bearer " + self.access, "Client-Token": self.client_token,
            "Spotify-App-Version": self.client_version, "Content-Type": "application/json",
            "Accept": "application/json", "Accept-Language": ACCEPT_LANGUAGE, "User-Agent": BROWSER_UA}, json.dumps(payload))
        return code, (json.loads(body) if code == 200 else {})


def dig(obj, *path):
    for p in path:
        if isinstance(obj, dict) and isinstance(p, str):
            obj = obj.get(p)
        elif isinstance(obj, list) and isinstance(p, int):
            obj = obj[p] if 0 <= p < len(obj) else None
        else:
            return None
    return obj


def normalize(text):
    t = unicodedata.normalize("NFD", text or "")
    t = "".join(c for c in t if unicodedata.category(c) != "Mn").lower()
    return re.sub(r"[^\w]+|_", " ", t).strip()


def overlap(a, b):
    src = [w for w in normalize(a).split(" ") if w]
    if not src:
        return 0.0
    tgt = set(w for w in normalize(b).split(" ") if w)
    return sum(1 for w in src if w in tgt) / len(src)


# ------------------------------------------------------------------ YouTube (YouTube.brs)

def music_context():
    return {"client": {"clientName": "WEB_REMIX", "clientVersion": MUSIC_VERSION, "hl": "en", "gl": "US"}}


def music_headers():
    return {"Content-Type": "application/json", "User-Agent": BROWSER_UA, "Origin": "https://music.youtube.com",
            "X-YouTube-Client-Name": "67", "X-YouTube-Client-Version": MUSIC_VERSION}


def collect(obj, key, out):
    if isinstance(obj, dict):
        if isinstance(obj.get(key), dict):
            out.append(obj[key])
        for k, v in obj.items():
            if k != key:
                collect(v, key, out)
    elif isinstance(obj, list):
        for v in obj:
            collect(v, key, out)
    return out


def yt_rows(data):
    rows = []
    for item in collect(data, "musicResponsiveListItemRenderer", []):
        vid = dig(item, "playlistItemData", "videoId") or dig(item, "overlay", "musicItemThumbnailOverlayRenderer", "content",
                                                                "musicPlayButtonRenderer", "playNavigationEndpoint", "watchEndpoint", "videoId") or ""
        if not re.match(r"^[A-Za-z0-9_-]{11}$", vid):
            continue
        cols = [dig(c, "musicResponsiveListItemFlexColumnRenderer", "text", "runs") or [] for c in item.get("flexColumns", [])]
        title = "".join(r.get("text", "") for r in (cols[0] if cols else []))
        details = cols[1] if len(cols) > 1 else []
        linked = [r.get("text", "") for r in details if dig(r, "navigationEndpoint", "browseEndpoint", "browseEndpointContextSupportedConfigs",
                                                            "browseEndpointContextMusicConfig", "pageType") == "MUSIC_PAGE_TYPE_ARTIST"]
        artists = ", ".join(linked or [details[0].get("text", "")] if details else [""])
        dur = 0
        for r in details:
            t = r.get("text", "").strip()
            if re.match(r"^\d+(:\d{2}){1,2}$", t):
                dur = 0
                for part in t.split(":"):
                    dur = dur * 60 + int(part)
                dur *= 1000
        if title:
            rows.append((vid, title, artists, dur))
    return rows


def player(video_id, client, visitor):
    if client == "visionos":
        ctx = {"clientName": "VISIONOS", "clientVersion": "0.1", "osName": "visionOS", "osVersion": "1.3.21O771",
               "deviceMake": "Apple", "deviceModel": "RealityDevice14,1"}
        ua, name, version = VISIONOS_UA, "101", "0.1"
    else:
        ctx = {"clientName": "ANDROID", "clientVersion": "20.10.38", "osName": "Android", "osVersion": "11"}
        ua, name, version = ANDROID_UA, "3", "20.10.38"
    ctx.update({"hl": "en", "gl": "US", "visitorData": visitor})
    body = {"context": {"client": ctx}, "videoId": video_id, "contentCheckOk": True, "racyCheckOk": True}
    code, raw, _ = http("https://www.youtube.com/youtubei/v1/player?prettyPrint=false", "POST", {
        "Content-Type": "application/json", "User-Agent": ua, "Origin": "https://www.youtube.com",
        "X-YouTube-Client-Name": name, "X-YouTube-Client-Version": version, "X-Goog-Visitor-Id": visitor}, json.dumps(body))
    return code, (json.loads(raw) if code == 200 else {}), ua


def main():
    print("== Spotify: sesión anónima")
    sp = Spotify()
    sp.open_page()
    sp.token()
    sp.clienttoken()

    print("== Spotify: Inicio (timeZone de roDeviceInfo)")
    for tz in ["America/Mexico_City", "US/Central", "UTC"]:
        code, data = sp.query("home", {"timeZone": tz})
        sections = dig(data, "data", "home", "sectionContainer", "sections", "items") or []
        titled = [s for s in sections if dig(s, "data", "title", "text")]
        covers = 0
        for s in titled:
            for e in dig(s, "sectionItems", "items") or []:
                c = dig(e, "content", "data") or {}
                srcs = dig(c, "coverArt", "sources") or dig(c, "images", "items", 0, "sources") or dig(c, "albumOfTrack", "coverArt", "sources") or []
                covers += sum(1 for x in srcs if "ab67616d00001e02" in x.get("url", "") or x.get("width") == 300)
        check("home timeZone=%s HTTP %d" % (tz, code), len(titled) > 0, "%d secciones, %d portadas de 300 px; saludo: %s" % (
            len(titled), covers, dig(data, "data", "home", "greeting", "text")))

    print("== Spotify: búsqueda")
    code, data = sp.query("searchDesktop", {"searchTerm": "Soda Stereo", "offset": 0, "limit": 30, "numberOfTopResults": 5,
                                            "includeAudiobooks": False, "includeArtistHasConcertsField": False,
                                            "includePreReleases": True, "includeAuthors": False})
    s = dig(data, "data", "searchV2") or {}
    for field in ["tracksV2", "albumsV2", "artists", "playlists"]:
        items = dig(s, field, "items") or []
        check("search %s" % field, len(items) > 0, "%d resultados" % len(items))
    tracks = [dig(i, "item", "data") for i in dig(s, "tracksV2", "items") or []]
    track = tracks[0]
    album_uri = dig(s, "albumsV2", "items", 0, "data", "uri")
    artist_uri = dig(s, "artists", "items", 0, "data", "uri")
    playlist_uri = dig(s, "playlists", "items", 0, "data", "uri")

    print("== Spotify: álbum, artista, playlist, canción")
    code, data = sp.query("getAlbum", {"uri": album_uri, "locale": "", "offset": 0, "limit": 300})
    check("getAlbum " + album_uri, len(dig(data, "data", "albumUnion", "tracksV2", "items") or []) > 0, dig(data, "data", "albumUnion", "name") or "")
    code, data = sp.query("queryArtistOverview", {"uri": artist_uri, "locale": ""})
    check("queryArtistOverview", len(dig(data, "data", "artistUnion", "discography", "topTracks", "items") or []) > 0, dig(data, "data", "artistUnion", "profile", "name") or "")
    code, data = sp.query("queryArtistDiscographyAll", {"uri": artist_uri, "offset": 0, "limit": 50, "order": "DATE_DESC"})
    check("queryArtistDiscographyAll", len(dig(data, "data", "artistUnion", "discography", "all", "items") or []) > 0)
    code, data = sp.query("fetchPlaylist", {"uri": playlist_uri, "offset": 0, "limit": 300, "enableWatchFeedEntrypoint": False})
    check("fetchPlaylist", len(dig(data, "data", "playlistV2", "content", "items") or []) > 0, dig(data, "data", "playlistV2", "name") or "")
    code, data = sp.query("getTrack", {"uri": track["uri"]})
    check("getTrack", bool(dig(data, "data", "trackUnion", "name")))

    name = track["name"]
    artists = ", ".join(dig(a, "profile", "name") for a in dig(track, "artists", "items") or [])
    duration = dig(track, "duration", "totalMilliseconds") or 0
    print("== YouTube Music: '%s' de %s (%d ms)" % (name, artists, duration))
    code, raw, _ = http("https://music.youtube.com/youtubei/v1/visitor_id?prettyPrint=false", "POST", music_headers(),
                        json.dumps({"context": music_context()}))
    visitor = urllib.parse.unquote(dig(json.loads(raw), "responseContext", "visitorData") or "")
    check("visitor_id HTTP %d" % code, bool(visitor), visitor[:12] + "…")
    code, raw, _ = http("https://music.youtube.com/youtubei/v1/search?prettyPrint=false", "POST", music_headers(),
                        json.dumps({"context": music_context(), "query": artists + " " + name, "params": "EgWKAQIIAQ=="}))
    rows = yt_rows(json.loads(raw))
    tol = max(15000, int(duration * 0.08))
    found = [r for r in rows if overlap(name, r[1]) >= 0.7 and overlap(artists, r[2]) >= 0.5 and (r[3] <= 0 or abs(r[3] - duration) < tol)]
    found.sort(key=lambda r: -(overlap(name, r[1]) * 3 + overlap(artists, r[2]) - min(1.0, abs((r[3] or duration) - duration) / 15000.0)))
    check("búsqueda de canciones", len(rows) > 0, "%d filas" % len(rows))
    check("coincidencia título/artista/duración", len(found) > 0, ", ".join("%s %s" % (r[0], r[1]) for r in found[:3]))
    if not found:
        return
    vid = found[0][0]

    print("== YouTube: enlace de audio VISIONOS (itag 140 AAC primero)")
    code, data, ua = player(vid, "visionos", visitor)
    status = dig(data, "playabilityStatus", "status")
    check("player VISIONOS HTTP %d status=%s" % (code, status), status == "OK", dig(data, "playabilityStatus", "reason") or "")
    formats = (dig(data, "streamingData", "adaptiveFormats") or []) + (dig(data, "streamingData", "formats") or [])
    direct = [f for f in formats if f.get("url", "").startswith("https://") and "n" not in urllib.parse.parse_qs(urllib.parse.urlparse(f["url"]).query)]
    itags = sorted(set(f["itag"] for f in direct))
    check("formatos directos sin n ni cifrado", 140 in itags, "itags %s" % itags)
    fmt = next((f for f in direct if f["itag"] == 140), None) or next((f for f in direct if f["itag"] == 251), None)
    total = int(fmt.get("contentLength", "0"))
    print("     itag %d %s %d bytes" % (fmt["itag"], fmt["mimeType"], total))

    print("== googlevideo: descarga por bloques de 1 MB con el User-Agent del cliente")
    url = fmt["url"]
    offset = 0
    t0 = time.time()
    out = bytearray()
    while offset < total:
        end = min(offset + 1024 * 1024 - 1, total - 1)
        code, raw, h = http(url, headers={"User-Agent": ua, "Range": "bytes=%d-%d" % (offset, end)}, timeout=20)
        if code != 206:
            check("rango %d-%d" % (offset, end), False, "HTTP %d" % code)
            break
        out += raw
        offset += len(raw)
    dt = time.time() - t0
    check("archivo completo por rangos (206)", len(out) == total, "%d bytes en %.1f s" % (len(out), dt))
    check("cabecera MP4 (ftyp)", out[4:8] == b"ftyp", out[4:12].decode("latin-1"))
    # Prueba de lo que pasa sin rango acotado: solo medimos el primer segundo de lectura.
    req = urllib.request.Request(url, headers={"User-Agent": ua, "Range": "bytes=0-"})
    t0 = time.time()
    try:
        r = urllib.request.urlopen(req, timeout=10)
        got = r.read(256 * 1024)
        print("     (informativo) rango abierto bytes=0-: HTTP %d, 256 KB en %.1f s" % (r.status, time.time() - t0))
    except Exception as e:
        print("     (informativo) rango abierto bytes=0-: %s tras %.1f s" % (e, time.time() - t0))

    print("== Videoclip: VISIONOS video H.264 (137/136/135) con rangos")
    vfmt = next((f for f in direct if f["itag"] in (137, 136, 135)), None)
    if vfmt:
        code, raw, _ = http(vfmt["url"], headers={"User-Agent": ua, "Range": "bytes=0-1048575"})
        check("video itag %d rango 0-1MB" % vfmt["itag"], code == 206, "%s indexRange=%s" % (vfmt.get("mimeType"), vfmt.get("indexRange")))
    else:
        print("     (sin formatos de video H.264 en este video)")

    print("== Respaldo ANDROID 20.10.38 itag 18")
    code, data, ua2 = player(vid, "android", visitor)
    st = dig(data, "playabilityStatus", "status")
    f18 = [f for f in (dig(data, "streamingData", "formats") or []) if f.get("itag") == 18 and f.get("url")]
    print("     status=%s itag18=%s" % (st, "sí" if f18 else "no"))

    print("== LRCLIB")
    album_name = dig(track, "albumOfTrack", "name") or ""
    q = urllib.parse.urlencode({"artist_name": artists.split(",")[0], "track_name": name, "album_name": album_name, "duration": round(duration / 1000)})
    code, raw, _ = http("https://lrclib.net/api/get?" + q, headers={"User-Agent": "RMusic/1.0"})
    data = json.loads(raw) if code == 200 else {}
    check("lrclib get HTTP %d" % code, code in (200, 404), "letra sincronizada: %s" % ("sí" if data.get("syncedLyrics") else "no"))

    print()
    print("Resultado: %d OK, %d fallas" % (ok_count, fail_count))
    sys.exit(1 if fail_count else 0)


if __name__ == "__main__":
    main()
