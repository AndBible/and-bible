import re
from html import unescape

import pytest

from sitegen import paths
from sitegen.docs import build_docs


@pytest.fixture(scope="module")
def built_docs(tmp_path_factory):
    out = tmp_path_factory.mktemp("docs-out")
    build_docs(paths.CONTENT, out, {}, release={"channel": "stable"})  # today's #4022 pages; beta: test_channel.py
    return out


def test_platform_differences_page_is_built(built_docs):
    page = built_docs / "docs" / "platform_differences" / "index.html"
    assert page.is_file()
    html = page.read_text()
    for anchor in ("sync", "reading-and-display", "files-and-sharing",
                   "notifications-and-background-work", "install-and-updates"):
        assert f'id="{anchor}"' in html, anchor
    for word in ("iCloud Drive", "Google Drive", "Nextcloud", "WebDAV"):
        assert word in html, word


def _page(built_docs, name):
    path = built_docs / "docs" / (name if name != "index" else "") / "index.html"
    return path.read_text()


def test_getting_started_has_an_install_section_per_platform(built_docs):
    html = _page(built_docs, "getting_started")
    for anchor in ("android", "iphone-and-ipad", "mac", "windows", "linux",
                   "installation", "linux-setup", "windows-11-setup",
                   "mirroring-and-using-app-on-any-computer"):
        assert f'id="{anchor}"' in html, anchor


def test_getting_started_states_the_install_facts(built_docs):
    html = _page(built_docs, "getting_started")
    for word in ("iOS 16", "Apple Silicon", "releases/latest", ".deb",
                 "AppImage", "chmod +x", "Microsoft Store"):
        assert word in html, word
    # the MSI is not offered while SignPath signing is pending (maintainer, 2026-12-18): the Store only
    for stale in ("SmartScreen", "Run anyway", ".msi"):
        assert stale not in html, stale
    assert "Waydroid" not in html


def test_docs_home_is_not_android_only(built_docs):
    html = _page(built_docs, "index")
    assert "Android app" not in html
    assert "Windows" in html and "iPhone" in html


def test_desktop_page_is_not_beta(built_docs):
    html = _page(built_docs, "desktop")
    h1 = re.search(r"<h1[^>]*>(.*?)</h1>", html, re.S).group(1)
    title = re.search(r"<title>(.*?)</title>", html, re.S).group(1)
    assert "beta" not in (h1 + title).lower()
    assert "beta" not in html.lower()
    for word in ("Mac", "App Store", "releases/latest", 'id="known-limitations"', 'id="reporting-a-bug"'):
        assert word in html, word
    assert "Flathub" not in html and "winget" not in html


def test_docs_never_mention_flathub(built_docs):
    # Flathub is parked; the user docs offer AndBible's own Flatpak repository instead.
    offenders = [
        str(f.relative_to(built_docs))
        for f in (built_docs / "docs").rglob("*.html")
        if re.search(r"flathub", f.read_text(encoding="utf-8", errors="ignore"), re.I)
    ]
    assert offenders == []


def test_desktop_beta_page_is_gone_and_url_redirects(built_docs):
    assert not (built_docs / "docs" / "desktop-beta" / "index.html").exists()
    from sitegen import redirects
    mapping = redirects.load(paths.DATA / "redirects.yaml")
    assert mapping["/docs/desktop-beta/"] == "/docs/desktop/"


@pytest.mark.parametrize("stem", ["cloud_sync", "speak", "backup_restore", "bible_links", "share",
                                  "look_and_feel", "navigation", "discrete_build", "documents",
                                  "my_documents"])
def test_platform_notes_link_the_differences_page(built_docs, stem):
    html = _page(built_docs, stem)
    assert 'href="../platform_differences/' in html, stem


def test_cloud_sync_names_every_backend(built_docs):
    html = _page(built_docs, "cloud_sync")
    for word in ("iCloud Drive", "Google Drive", "Nextcloud", "WebDAV"):
        assert word in html, word


def test_release_6_0_page(built_docs):
    page = built_docs / "docs" / "releases" / "release_6_0" / "index.html"
    assert page.is_file()
    html = page.read_text()
    assert 'href="../../platform_differences/' in html
    for anchor in ("android", "iphone-and-ipad", "mac", "windows", "linux"):
        assert f"getting_started/#{anchor}" in html, anchor
    index = (paths.CONTENT / "en" / "docs" / "releases" / "index.md").read_text()
    links = re.findall(r"\]\((release_[\d_]+\.md)\)", index)
    assert links[0] == "release_6_0.md"
    nav = (paths.WEBSITE / "zensical.toml").read_text()
    assert nav.index("release_6_0.md") < nav.index("release_5_0.md")


def _text(html):
    """The visible text, without markup: code blocks are split into highlighting spans."""
    return unescape(re.sub(r"<[^>]+>", "", html))


def test_linux_install_offers_our_apt_repository(built_docs):
    commands = (
        "sudo curl -fsSL -o /etc/apt/keyrings/andbible.asc https://deb.andbible.org/andbible.asc",
        "sudo curl -fsSL -o /etc/apt/sources.list.d/andbible.sources https://deb.andbible.org/andbible.sources",
        "sudo apt update && sudo apt install andbible",
    )
    for name in ("getting_started", "desktop"):
        text = _text(_page(built_docs, name))
        for command in commands:
            assert command in text, (name, command)
        assert "Ubuntu 24.04" in text and "Debian 13" in text, name
    assert "https://deb.andbible.org" in _page(built_docs, "faq")
    getting_started = _page(built_docs, "getting_started")
    linux_row = next(row for row in re.findall(r'<tr>.*?</tr>', getting_started, re.S) if 'ab-os--linux' in row)
    linux_section = re.search(r'<h3 id="linux">.*?(?=<h[23]\b)', getting_started, re.S).group(0)
    for section in (linux_row, linux_section):
        assert section.index("https://snapcraft.io/andbible") < section.index("https://deb.andbible.org")


def test_linux_install_offers_the_snap_first(built_docs):
    for name in ("getting_started", "desktop", "faq"):
        html = _page(built_docs, name)
        assert "https://snapcraft.io/andbible" in html, name
    getting_started = _page(built_docs, "getting_started")
    linux_row = next(row for row in re.findall(r'<tr>.*?</tr>', getting_started, re.S) if 'ab-os--linux' in row)
    linux_section = re.search(r'<h3 id="linux">.*?(?=<h[23]\b)', getting_started, re.S).group(0)
    snap = 'href="https://snapcraft.io/andbible"'
    flatpak = 'href="https://flatpak.andbible.org"'
    for name, section in (("install table", linux_row), ("Linux section", linux_section)):
        assert snap in section and flatpak in section, name
        assert section.index(snap) < section.index(flatpak), f"List the Snap Store before Flatpak in the {name}"
    assert "sudo snap install andbible" in linux_section
    desktop = _page(built_docs, "desktop")
    assert "~/snap/andbible/common" in desktop and "snap connect andbible:removable-media" in desktop


def test_linux_install_offers_our_flatpak_repository(built_docs):
    command = "flatpak install --user https://flatpak.andbible.org/andbible.flatpakref"
    assert command in _page(built_docs, "getting_started")
    desktop = _page(built_docs, "desktop")
    assert command in desktop and "~/.var/app/org.andbible.AndBible/" in desktop
    assert "https://flatpak.andbible.org" in _page(built_docs, "faq")


def test_stable_desktop_intro_links_to_flatpak_after_the_snap(built_docs):
    desktop = _page(built_docs, "desktop")
    intro = desktop.split("</h1>", 1)[1].split("<h2", 1)[0]
    snap = 'href="https://snapcraft.io/andbible"'
    flatpak = 'href="#flatpak"'
    assert flatpak in intro, "Link to the Flatpak instructions in the stable desktop introduction"
    assert snap in intro and intro.index(snap) < intro.index(flatpak)
