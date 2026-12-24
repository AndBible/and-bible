import re
from pathlib import Path

import pytest

from sitegen import paths
from sitegen.build import build
from sitegen.i18n import languages, prefix, resolve, strings

SITE_YAML = Path(__file__).resolve().parents[1] / "content" / "en" / "site.yaml"


@pytest.fixture
def content(tmp_path):
    en = tmp_path / "content" / "en"
    en.mkdir(parents=True)
    # The stable channel: the landing as #4022 left it. The beta entries are tested in test_channel.py.
    text, switched = re.subn(r"(?m)^  channel: \w+$", "  channel: stable", SITE_YAML.read_text())
    assert switched == 1, "site.yaml release.channel not found"
    en.joinpath("site.yaml").write_text(text)
    return tmp_path / "content"


def test_languages_english_first(content):
    fi = content / "fi"
    fi.mkdir()
    fi.joinpath("site.yaml").write_text("hero:\n  eyebrow: Ilmainen\n")
    assert languages(content) == ["en", "fi"]
    assert prefix("en") == "" and prefix("fi") == "/fi"
    merged = strings(content, "fi")
    assert merged["hero"]["eyebrow"] == "Ilmainen"
    assert merged["hero"]["docs_button"] == "Read the docs"  # English fallback


def test_resolve_falls_back_to_english(content):
    (content / "en" / "docs").mkdir()
    (content / "en" / "docs" / "a.md").write_text("A")
    (content / "fi").mkdir()
    assert resolve(content, "fi", "docs/a.md") == content / "en" / "docs" / "a.md"
    with pytest.raises(FileNotFoundError):
        resolve(content, "fi", "docs/missing.md")


def test_home_page_structure(content, tmp_path):
    out = tmp_path / "out"
    build(content, out, data=tmp_path / "data", docs=False)
    html = (out / "index.html").read_text()
    assert '<html lang="en"' in html
    assert 'class="hero__panel"' in html
    assert 'class="getapp"' in html
    for url in ["play.google.com", "f-droid.org", "apps.apple.com"]:
        assert url in html
    assert "<em>free</em>" in html
    assert 'href="/docs/"' in html and 'href="/videos/"' in html and 'href="/blog/"' in html
    assert 'rel="canonical" href="https://andbible.org/"' in html
    assert (out / "assets" / "css" / "site.css").is_file()
    assert (out / "CNAME").read_text() == "andbible.org\n"


def test_css_defines_both_themes():
    css = (Path(__file__).resolve().parents[1] / "assets" / "css" / "site.css").read_text()
    assert "--ground: #f7f1e3" in css
    assert "--ground: #161616" in css
    assert "prefers-color-scheme: dark" in css
    assert ':root[data-theme="dark"]' in css and ':root[data-theme="light"]' in css
    assert "prefers-reduced-motion" in css


CSS = (Path(__file__).resolve().parents[1] / "assets" / "css").glob("*.css")


def test_phone_shows_app_screens_in_order(content, tmp_path):
    out = tmp_path / "out"
    build(content, out, data=tmp_path / "data", docs=False)
    html = (out / "index.html").read_text()
    shots = re.findall(r'<li class="phone__shot"><img src="(/assets/img/appshots/\d\d\.webp)\?v=', html)
    assert shots == [f"/assets/img/appshots/{n:02d}.webp" for n in range(1, len(shots) + 1)] and len(shots) >= 2
    assert 'data-appshots aria-hidden="true"' in html
    assert html.count('loading="lazy"') >= len(shots) - 1  # only the first screen is eager
    assert "js/appshots.js" in html
    for path in shots:
        assert (out / path.lstrip("/")).exists()


def test_appshots_crop_to_the_display(tmp_path):
    from PIL import Image

    from sitegen import appshots

    source = tmp_path / "src"
    source.mkdir()
    for number in appshots.SHOTS:
        Image.new("RGB", (900, 1600), (250, 140, 0)).save(source / f"{number}_en-US.jpeg")
    written = appshots.build(source, tmp_path / "out")
    assert [p.name for p in written] == [f"{n:02d}.webp" for n in range(1, len(appshots.SHOTS) + 1)]
    with Image.open(written[0]) as image:
        assert image.size == (appshots.WIDTH, round(1455 * appshots.WIDTH / 700))


def test_raw_appshots_drop_the_status_and_gesture_bars(tmp_path):
    from PIL import Image

    from sitegen import appshots

    source = tmp_path / "raw"
    source.mkdir()
    for stem in appshots.RAW_SHOTS:
        image = Image.new("RGB", (1440, 3120), (255, 255, 255))
        image.paste((255, 0, 0), (0, 0, 1440, 110))      # status bar
        image.paste((0, 0, 255), (0, 3050, 1440, 3120))  # gesture bar
        image.save(source / f"{stem}.png")
    written = appshots.build_raw(source, tmp_path / "out")
    assert [p.name for p in written] == [f"{n:02d}.webp" for n in range(1, len(appshots.RAW_SHOTS) + 1)]
    with Image.open(written[0]) as image:
        assert image.size == (appshots.WIDTH, round(2940 * appshots.WIDTH / 1440))
        top, bottom = image.convert("RGB").getpixel((200, 1)), image.convert("RGB").getpixel((200, image.height - 2))
    assert min(top) > 200 and min(bottom) > 200, (top, bottom)


def test_raw_appshots_keep_the_old_set_when_a_capture_is_missing(tmp_path):
    from sitegen import appshots

    out = tmp_path / "out"
    out.mkdir()
    (out / "01.webp").write_bytes(b"old")
    with pytest.raises(FileNotFoundError):
        appshots.build_raw(tmp_path, out)
    assert (out / "01.webp").read_bytes() == b"old"


def test_no_literal_colours_outside_token_blocks():
    import re

    literal = re.compile(r"#[0-9a-fA-F]{3,8}\b|\brgba?\(|\bhsla?\(")
    for path in CSS:
        depth_root = False
        for n, line in enumerate(path.read_text().splitlines(), 1):
            stripped = line.strip()
            if re.match(r":root|@media \(prefers-color-scheme: dark\)", stripped):
                depth_root = True
            if not depth_root:
                assert not literal.search(line), f"{path.name}:{n}: literal colour {line!r}"
            if stripped == "}" and not line.startswith(" "):
                depth_root = False


def test_missing_asset_hash_fails_loudly():
    from sitegen.home import environment

    env = environment()
    assert env.from_string("{{ asset_url('css/site.css') }}").render().startswith("/assets/css/site.css?v=")
    with pytest.raises(KeyError):
        env.from_string("{{ asset_url('css/nope.css') }}").render()


def test_home_title_and_description_come_from_meta(content, tmp_path):
    out = tmp_path / "out"
    build(content, out, data=tmp_path / "data", docs=False)
    html = (out / "index.html").read_text()
    assert "<title>AndBible: Free &amp; open source Bible study</title>" in html
    assert "Mac, Windows and Linux, with no ads and no tracking." in html  # meta description
    assert "Open source · No ads · No tracking" in html  # new eyebrow


def _luminance(hex_colour: str) -> float:
    channels = [int(hex_colour[i:i + 2], 16) / 255 for i in (1, 3, 5)]
    r, g, b = [c / 12.92 if c <= 0.03928 else ((c + 0.055) / 1.055) ** 2.4 for c in channels]
    return 0.2126 * r + 0.7152 * g + 0.0722 * b


def _contrast(a: str, b: str) -> float:
    hi, lo = sorted((_luminance(a), _luminance(b)), reverse=True)
    return (hi + 0.05) / (lo + 0.05)


@pytest.mark.parametrize("selector", [r"\.pager__num\[aria-current\]", r"\.news__label"])
def test_badge_text_meets_wcag_aa_in_both_themes(selector):
    css = (Path(__file__).resolve().parents[1] / "assets" / "css" / "site.css").read_text()
    rule = re.search(selector + r"\s*\{([^}]*)\}", css).group(1)
    background = re.search(r"background:\s*var\(--([\w-]+)\)", rule).group(1)
    foreground = re.search(r"(?<![-\w])color:\s*var\(--([\w-]+)\)", rule).group(1)
    for block in (re.search(r':root, :root\[data-theme="light"\] \{(.*?)\n\}', css, re.S).group(1),
                  re.search(r':root\[data-theme="dark"\] \{(.*?)\n\}', css, re.S).group(1)):
        token = lambda name: re.search(rf"--{name}:\s*(#[0-9a-fA-F]{{6}})", block).group(1)
        assert _contrast(token(background), token(foreground)) >= 4.5


def test_footer_has_no_translate_link(content, tmp_path):
    out = tmp_path / "out"
    build(content, out, data=tmp_path / "data", docs=False)
    html = (out / "index.html").read_text()
    assert "Translating-User-Interface" not in html and "Help translate" not in html
    assert not [k for k in strings(content, "en")["footer"] if "translate" in k]


def test_embeds_css_is_linked_with_its_own_content_hash_not_imported(content, tmp_path):
    from sitegen.home import asset_hashes
    out = tmp_path / "out"
    build(content, out, data=tmp_path / "data", docs=False)
    html = (out / "index.html").read_text()
    assert f'href="/assets/css/embeds.css?v={asset_hashes()["css/embeds.css"]}"' in html
    assert f'src="/assets/js/lite-yt.js?v={asset_hashes()["js/lite-yt.js"]}"' in html
    assert f'src="/assets/js/analytics.js?v={asset_hashes()["js/analytics.js"]}"' in html
    assert "@import" not in (paths.ASSETS / "css" / "site.css").read_text()


def test_phone_nav_is_visible_without_javascript():
    css = (paths.ASSETS / "css" / "site.css").read_text()
    block = re.search(r"@media \(max-width: 899px\) and \(scripting: none\) \{(.*?)\n\}", css, re.S)
    assert block, "no `scripting: none` rule: the phone menu stays hidden when JS is off"
    assert ".topbar nav { display: flex;" in block.group(1) and "[data-menu-toggle] { display: none; }" in block.group(1)


def test_other_stores_each_link_to_their_own_page(content, tmp_path):
    out = tmp_path / "out"
    build(content, out, data=tmp_path / "data", docs=False)
    hint = re.search(r'<p class="getapp__hint">(.*?)</p>', (out / "index.html").read_text(), re.S).group(1)
    for store in strings(content, "en")["getapp"]["others"]:
        if "url" in store:
            assert f'<a href="{store["url"]}">{store["name"]}</a>' in hint, store
        else:
            assert store["name"] in hint and f'>{store["name"]}<' not in hint, store
    assert "amazon.com" in hint and "accrescent.app" in hint
    assert hint.count("<a ") == len([s for s in strings(content, "en")["getapp"]["others"] if "url" in s])


def test_every_store_button_shows_its_platform_logo(content, tmp_path):
    out = tmp_path / "out"
    build(content, out, data=tmp_path / "data", docs=False)
    buttons = re.findall(r'<a class="store(?: store--wide)?"[^>]*>(.*?)</a>', (out / "index.html").read_text(), re.S)
    assert buttons and len(buttons) == len(strings(content, "en")["getapp"]["stores"])
    for button in buttons:
        assert re.search(r'<svg class="os-icon"[^>]*><path d="[^"]+"/></svg>', button), button
    known = {"android", "apple", "windows", "linux", "github"}   # the branches of _macros.html os_icon
    for lang in languages(content):
        g = strings(content, lang)["getapp"]
        for store in g["stores"] + g.get("beta", {}).get("stores", []):
            assert store.get("icon") in known, store


def test_every_feature_card_has_its_icon(content, tmp_path):
    out = tmp_path / "out"
    build(content, out, data=tmp_path / "data", docs=False)
    cards = re.findall(r'<ul class="features">(.*?)</ul>', (out / "index.html").read_text(), re.S)[0].split("<li>")[1:]
    features = strings(content, "en")["features"]
    assert len(cards) == len(features)
    for f in features:   # an unquoted comma in a YAML flow mapping silently cuts the text into a stray key
        assert set(f) == {"icon", "title", "text"}, f
    for card in cards:
        assert re.search(r'<span class="feature-icon" aria-hidden="true"><svg viewBox="0 0 24 24"><(path|rect) ', card), card


def test_font_licence_names_the_real_copyright_holders():
    notice = (paths.ASSETS / "fonts" / "OFL.txt").read_text(encoding="utf-8")
    serif = notice.split("== Inter ==")[0]
    assert "Adobe" in serif and "Reserved Font Name" in serif and "Google Inc." not in serif
    assert "The Inter Project Authors" in notice.split("== Inter ==")[1]


def _catalog(data, rows):
    data.mkdir(exist_ok=True)
    (data / "videos.yaml").write_text("".join(
        f'- {{id: "{vid}", title: "Title {vid}", topic: "Getting started", published: "{day}"{", short: true" if short else ""}}}\n'
        for vid, day, short in rows))


def test_home_shows_series_teaser_then_two_newest_feed_videos(content, tmp_path):
    data = tmp_path / "data"
    _catalog(data, [("archive0001", "2026-10-31", False), ("third000003", "2026-11-02", False),
                    ("newest00005", "2026-11-20", True), ("second00002", "2026-11-15", False),
                    ("fourth00004", "2026-11-01", False)])
    (data / "tutorials.yaml").write_text("""placeholder: RlLkpKZZwTg
episodes:
  - {slug: tutorial-01-a, number: 1, title: One, docs: search, anchor: null, youtube: abcDEF12345}
groups:
  - {title: First, episodes: [1]}
""")
    out = tmp_path / "out"
    build(content, out, data=data, docs=False)
    html = (out / "index.html").read_text()
    grid = html.split('<div class="video-grid">')[1].split('<p><a href="/videos/">')[0]
    assert 'href="/tutorials/"' in grid and "1 videos" in grid
    assert grid.index('href="/tutorials/"') < grid.index('data-yt-id="newest00005"')
    assert re.findall(r'data-yt-id="([^"]+)"', grid) == ["newest00005", "second00002"]
    assert 'class="yt yt--short yt--card"' in grid and grid.count("yt--card") == 2
    assert 'href="/videos/">All videos</a>' in html
    assert "youtube-nocookie" not in html and "i.ytimg.com" not in html


@pytest.mark.parametrize("episode_id,has_series,has_feed", [
    ("abcDEF12345", True, False),
    (None, False, True),
    (None, True, False),
])
def test_home_video_edge_combinations(content, tmp_path, episode_id, has_series, has_feed):
    data = tmp_path / "data"
    _catalog(data, [("newest00005", "2026-11-20", False)] if has_feed else [])
    if has_series:
        youtube = episode_id or "null"
        (data / "tutorials.yaml").write_text(f"""placeholder: RlLkpKZZwTg
episodes:
  - {{slug: tutorial-01-a, number: 1, title: One, docs: search, anchor: null, youtube: {youtube}}}
groups:
  - {{title: First, episodes: [1]}}
""")
    out = tmp_path / "out"
    build(content, out, data=data, docs=False)
    html = (out / "index.html").read_text()
    assert ('href="/tutorials/"' in html) is bool(episode_id)
    assert ('data-yt-id="newest00005"' in html) is has_feed
    hero = html.split('class="actions"')[1].split("</div>")[0]
    assert ('href="/tutorials/"' in hero) is bool(episode_id)
    assert ('href="/videos/"' in hero) is not bool(episode_id)
    if episode_id:
        assert "<h3>AndBible 6.0 video tutorials</h3>" in html and 'class="teaser teaser--series"' not in html
        assert '1 videos' in html


def test_home_never_shows_archive_videos(content, tmp_path):
    _catalog(tmp_path / "data", [("archive0001", "2026-10-31", False)])
    out = tmp_path / "out"
    build(content, out, data=tmp_path / "data", docs=False)
    html = (out / "index.html").read_text()
    assert "video-grid" not in html and 'href="/videos/"' in html
    assert 'href="/tutorials/"' not in html and 'data-yt-id="archive0001"' not in html


def test_home_teaser_shows_the_date_but_never_the_version(content, tmp_path):
    _catalog(tmp_path / "data", [("newest00005", "2026-11-20", True), ("second00002", "2026-11-02", False)])
    cat = tmp_path / "data" / "videos.yaml"
    cat.write_text(cat.read_text().replace('"2026-11-20"', '"2026-11-20", version: "5.1"'))
    out = tmp_path / "out"
    build(content, out, data=tmp_path / "data", docs=False)
    teaser = (out / "index.html").read_text().split('<div class="video-grid">')[1].split("</section>")[0]
    assert '<time datetime="2026-11-20">20 Nov 2026</time>' in teaser
    assert '<time datetime="2026-11-02">2 Nov 2026</time>' in teaser
    assert "v5.1" not in teaser and "·" not in teaser


def test_support_card_has_decorative_art(content, tmp_path):
    out = tmp_path / "out"
    build(content, out, data=tmp_path / "data", docs=False)
    html = (out / "index.html").read_text()
    assert re.search(r'<img class="support__art" src="/assets/img/support-tree\.webp\?v=\w+" alt=""', html)
    assert (out / "assets/img/support-tree.webp").exists()


def test_home_share_card_metadata(content, tmp_path):
    out = tmp_path / "out"
    build(content, out, data=tmp_path / "data", docs=False)
    html = (out / "index.html").read_text()
    assert '<meta property="og:image" content="https://andbible.org/assets/img/og-default.jpg">' in html
    assert '<meta property="og:image:alt" content="AndBible logo and the headline' in html
    assert '<meta name="twitter:card" content="summary_large_image">' in html
    assert '<link rel="apple-touch-icon" href="/assets/img/apple-touch-icon.png">' in html


def test_share_images_fit_link_preview_limits():
    from PIL import Image

    from sitegen.ogimage import OG, TOUCH_ICON

    with Image.open(OG) as card:
        assert (card.format, card.size) == ("JPEG", (1200, 630))  # matches og:image:type/width/height in base.html
    assert OG.stat().st_size < 300_000  # WhatsApp drops previews above ~300 kB
    with Image.open(TOUCH_ICON) as icon:
        assert icon.size == (180, 180) and icon.mode == "RGB"  # opaque: iOS fills transparency with black


def _post(slug: str, day: str, when: str = "00:00"):
    from datetime import date, time

    from sitegen.content import Post
    return Post(slug=slug, title=slug.title(), date=date.fromisoformat(day), time=time.fromisoformat(when),
                url_date=date.fromisoformat(day), summary="s", categories=(), tags=(), image=None,
                image_alt=None, body_md="", source=Path(f"{day}-{slug}.md"))


def test_headline_is_every_post_of_the_newest_day_up_to_two():
    from datetime import date

    from sitegen.home import headline_posts
    pair = [_post("roadmap", "2026-10-09", "12:00"), _post("report", "2026-10-09", "10:00"),
            _post("older", "2026-10-01")]
    assert [p.slug for p in headline_posts(pair, date(2026, 10, 9))] == ["roadmap", "report"]
    single = [_post("new", "2026-10-09"), _post("older", "2026-10-08")]
    assert [p.slug for p in headline_posts(single, date(2026, 10, 9))] == ["new"]
    three = [_post(s, "2026-10-09") for s in ("a", "b", "c")]
    assert [p.slug for p in headline_posts(three, date(2026, 10, 9))] == ["a", "b"]


def test_headline_hides_once_the_newest_post_is_stale():
    from datetime import date, timedelta

    from sitegen.home import HEADLINE_MAX_AGE_DAYS, headline_posts
    posts = [_post("new", "2026-10-09")]
    last_day = date(2026, 10, 9) + timedelta(days=HEADLINE_MAX_AGE_DAYS)
    assert headline_posts(posts, last_day)
    assert headline_posts(posts, last_day + timedelta(days=1)) == []
    assert headline_posts([], date(2026, 10, 9)) == []


def test_home_shows_latest_news_row_linking_the_newest_post(content, tmp_path):
    from datetime import date
    today = date.today().isoformat()
    (content / "en" / "blog").mkdir()
    (content / "en" / "blog" / f"{today}-big-news.md").write_text(
        f"---\ntitle: Big & news\ndate: '{today}'\nslug: big-news\nsummary: s\n---\nBody\n")
    out = tmp_path / "out"
    build(content, out, data=tmp_path / "data", docs=False)
    html = (out / "index.html").read_text()
    row = re.search(r'<nav class="news"[^>]*>(.*?)</nav>', html, re.S)
    assert row, "latest news row missing"
    assert "Latest" in row.group(1)
    assert f'href="/{today.replace("-", "/")}/big-news/"' in row.group(1)
    assert "Big &amp; news" in row.group(1)
    assert html.index('class="news"') < html.index('class="hero__panel"')  # above the hero panel


def test_home_has_no_news_row_without_posts(content, tmp_path):
    out = tmp_path / "out"
    build(content, out, data=tmp_path / "data", docs=False)
    assert 'class="news"' not in (out / "index.html").read_text()


def test_getapp_offers_every_platform(content, tmp_path):
    stores = {s["name"]: s for s in strings(content, "en")["getapp"]["stores"]}
    assert "Mac" in stores["App Store"]["note"]
    release = "https://github.com/AndBible/and-bible/releases/latest"
    assert stores["Snap Store"]["url"] == "https://snapcraft.io/andbible"
    assert stores["Snap Store"]["note"] == "Linux"  # .deb and AppImage are GitHub's, not the Snap Store's
    assert stores["GitHub"]["url"] == release and stores["GitHub"]["icon"] == "github"
    for asset in ("Android APK", "Windows MSI", ".deb", "AppImage"):
        assert asset in stores["GitHub"]["note"]
    assert "GitHub" not in [o["name"] for o in strings(content, "en")["getapp"]["others"]]
    assert stores["Microsoft Store"]["url"] == "https://apps.microsoft.com/detail/9MZ52K1LQRBZ"
    assert stores["Microsoft Store"]["note"] == "Windows"
    out = tmp_path / "out"
    build(content, out, data=tmp_path / "data", docs=False)
    bar = (out / "index.html").read_text().split('class="getapp__bar"')[1].split('class="phone"')[0]
    assert "Windows" in bar and "Linux" in bar
    buttons = re.findall(r'<a class="store"[^>]*>', bar)
    assert len(buttons) % 2 == 0, "Avoid an empty cell in the two-column download grid"
    hint = re.search(r'<p class="getapp__hint">(.*?)</p>', bar, re.S).group(1)
    flatpak = 'href="https://flatpak.andbible.org"'
    assert f'<a {flatpak}>Flatpak</a>' in hint
    assert bar.count(flatpak) == 1, "Offer Flatpak only in the additional links"
    apt = '<a href="https://deb.andbible.org">apt (Ubuntu/Debian)</a>'
    assert apt in hint and hint.index(flatpak) < hint.index(apt)


def test_meta_and_hero_name_every_platform(content):
    en = strings(content, "en")
    for text in (en["meta"]["description"], en["hero"]["lead"]):
        for word in ("Windows", "Linux", "Mac", "Android"):
            assert word in text, (word, text)
        assert "iPhone" in text or "iPad" in text, text


def test_sync_feature_is_not_android_only(content):
    text = next(f["text"] for f in strings(content, "en")["features"] if f["title"] == "Sync")
    assert "iCloud" in text, text


def test_blog_cards_go_two_per_row_in_medium_windows():
    """A half-screen laptop window (560-899px) shows two cards per row, not one full-width card;
    the landing page then shows only its newest two so no third card sits alone on a row."""
    css = (Path(__file__).resolve().parents[1] / "assets" / "css" / "site.css").read_text()
    assert "@media (max-width: 899px) { .post-list { grid-template-columns: repeat(2, minmax(0, 1fr)); } }" in css
    assert "@media (min-width: 560px) and (max-width: 899px) { .post-list--home > :nth-child(n+3) { display: none; } }" in css
    assert "@media (max-width: 559px) { .post-list { grid-template-columns: minmax(0, 1fr); } }" in css
    home = (Path(__file__).resolve().parents[1] / "templates" / "home.html").read_text()
    assert 'class="post-list post-list--home"' in home


def test_store_crop_drops_the_status_bar_and_stays_inside_the_framed_screen():
    """The crop drops the status bar and stays inside the device screen of the framed shot (frames.yaml lives in the
    store-screenshots submodule, which the Website CI job does not check out)."""
    from sitegen import appshots

    if not appshots.FRAMES.exists():
        pytest.skip("store-screenshots submodule not checked out")
    left, top, right, bottom = appshots.framed_screen_rect()
    c = appshots.STORE_CROP
    assert left <= c[0] and c[2] <= right and top < c[1] and c[3] < bottom


def test_store_appshots_follow_the_manifest_order_and_crop_the_app(tmp_path):
    """File NN of the Play phone set is the NN-th play-phone shot of shots.yaml, cropped and written as webp."""
    from PIL import Image

    from sitegen import appshots

    ids = ["bookmarks-labels", "formatted-note", "crossrefs", "strongs-parallel", "studypad", "book-chooser", "search"]
    manifest = tmp_path / "shots.yaml"
    manifest.write_text("shots:\n" + "".join(
        f"  - id: {i}\n    targets: [play-phone]\n" for i in ids) + "  - id: map\n    targets: []\n")
    source = tmp_path / "phone"
    source.mkdir()
    for n in range(1, len(ids) + 1):
        Image.new("RGB", (1080, 1920), (n * 30, 0, 0)).save(source / f"{n:02d}.jpg")
    files = appshots.store_files(source, manifest)
    assert [f.name for f in files] == ["05.jpg", "03.jpg", "04.jpg", "01.jpg", "02.jpg", "07.jpg"]
    written = appshots.build_store(source, tmp_path / "out", manifest)
    with Image.open(written[0]) as image:
        assert image.width == appshots.WIDTH
    (source / "07.jpg").unlink()
    with pytest.raises(FileNotFoundError):
        appshots.build_store(source, tmp_path / "out", manifest)
    assert len(list((tmp_path / "out").glob("*.webp"))) == len(appshots.STORE_SHOTS)  # nothing deleted on failure


def test_the_github_button_is_the_one_wide_store_button(content, tmp_path):
    """Its note lists every release asset: it takes a full row (CSS `.store--wide`), the other buttons stay half-width."""
    build(content, tmp_path / "out", data=tmp_path / "data", docs=False)
    html = (tmp_path / "out" / "index.html").read_text()
    wide = re.findall(r'<a class="store store--wide"[^>]*>.*?</a>', html, re.S)
    assert len(wide) == 1 and "GitHub" in wide[0]
    css = (Path(__file__).resolve().parents[1] / "assets" / "css" / "site.css").read_text()
    assert re.search(r"\.store--wide \{[^}]*grid-column: 1 / -1", css)
