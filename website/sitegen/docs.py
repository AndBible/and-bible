"""User documentation: stage the nav pages per language, then run Zensical.

Zensical cannot exclude files, so `nav` in zensical.toml is the publication
whitelist: only the pages it names are staged. Each language gets its own
staged tree (English fallback per file) and its own generated config with
absolute paths, built into <out>/<prefix>/docs/.
"""

from __future__ import annotations

import hashlib
import json
import shutil
import subprocess
import sys
import tomllib
from pathlib import Path
from typing import Any

import zensical

from sitegen import channel, github, home, paths
from sitegen.home import asset_hashes
from sitegen.render import thumbnail_path
from sitegen.i18n import languages, prefix, resolve, strings
from sitegen.tutorials import Series, docs_block, insert_after_title
from sitegen.youtube import embed_html, expand_lines

# Pages on disk that are held back from the nav, and so from the site. Every migrated page is published, so legacy URLs keep working.
UNPUBLISHED: set[str] = {
    "knowledge_graph.md",  # until the knowledge graph module is published
}


def published_pages(config: Path) -> list[str]:
    pages: list[str] = []

    def walk(node: Any) -> None:
        if isinstance(node, str):
            if node.endswith(".md"):  # a nav link such as "/videos/" is not a staged page
                pages.append(node)
        elif isinstance(node, list):
            for item in node:
                walk(item)
        elif isinstance(node, dict):
            for value in node.values():
                walk(value)

    walk(tomllib.loads(config.read_text())["project"]["nav"])
    return pages


def stage(content: Path, lang: str, stage_dir: Path, pages: list[str],
          related: dict[str, list[tuple[str, str]]], media_dir: Path = paths.MEDIA,
          release: channel.Release = channel.Release(), tutorials: Series = Series(None, ()),
          site: dict[str, Any] | None = None) -> None:
    """Stage `pages` for Zensical; a video id (embedded or related) without a local thumbnail raises ValueError.

    Each page's release-channel blocks and link placeholders are resolved for `release` first.

    Zensical's strict mode does not check raw `<img>` tags, so the check lives here (spec section 8).
    """
    if stage_dir.exists():
        shutil.rmtree(stage_dir)
    stage_dir.mkdir(parents=True)
    for page in pages:
        source = resolve(content, lang, f"docs/{page}")
        text, embedded = expand_lines(channel.apply(source.read_text(encoding="utf-8"), release, str(source)))
        if not tutorials.episodes:
            text = text.replace("](/tutorials/)", "](/videos/)")
        stem = Path(page).with_suffix("").as_posix()
        episodes = tutorials.by_docs().get(stem, [])
        shown = {*embedded, *(e.youtube for e in episodes if e.youtube)}
        videos = [(vid, title) for vid, title in related.get(stem, [])
                  if vid not in shown]  # never repeat a video the page already embeds
        for vid in [*embedded, *(e.youtube for e in episodes if e.youtube), *(vid for vid, _ in videos)]:
            if not (media_dir / thumbnail_path(vid)).is_file():
                raise ValueError(f"docs page {page}: missing thumbnail for {vid}; run `make site-thumbs`")
        if episodes:
            text = insert_after_title(text, docs_block(episodes, tutorials, site))
        if videos:
            text = text.rstrip() + "\n\n## Related videos\n\n" + "\n\n".join(
                embed_html(vid, "video", title) for vid, title in videos) + "\n"
        target = stage_dir / page
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(text, encoding="utf-8")
    for source_lang in dict.fromkeys([paths.DEFAULT_LANG, lang]):
        images = content / source_lang / "docs" / "images"
        if images.is_dir():
            shutil.copytree(images, stage_dir / "images", dirs_exist_ok=True)


def theme_language(lang: str) -> str:
    """The language Zensical's theme should use: `lang` if the theme ships its UI strings, else English.

    The theme includes `partials/languages/<lang>.html` and fails on a language it lacks, while the
    site accepts any content/<lang>/ directory, so an untranslated theme language falls back to English.
    """
    shipped = Path(zensical.__file__).parent / "templates" / "partials" / "languages" / f"{lang}.html"
    return lang if shipped.is_file() or (paths.THEME / "partials" / "languages" / f"{lang}.html").is_file() \
        else paths.DEFAULT_LANG


def _toml(value: Any) -> str:
    """Inline TOML for the strings, lists and string-keyed dicts of `site_extra`."""
    if isinstance(value, dict):
        return "{ " + ", ".join(f"{json.dumps(k)} = {_toml(v)}" for k, v in value.items()) + " }"
    if isinstance(value, list):
        return "[" + ", ".join(_toml(v) for v in value) + "]"
    return json.dumps(value, ensure_ascii=False)  # a JSON string is a valid TOML basic string


def site_extra(site: dict[str, Any], lang: str) -> dict[str, Any]:
    """The landing topbar's brand and links, as theme data for the docs header (theme/partials/header.html)."""
    nav = site["nav"]
    icon = home.environment().get_template("_macros.html").module.nav_icon
    facts = github.load()
    github_link = {"label": nav["github"], "url": site["footer"]["source_url"], "icon": str(icon("github")),
                   "facts": [{"icon": str(icon(name)), "text": facts[key], "title": nav[title]}
                             for name, key, title in (("star", "stars", "github_stars"),
                                                      ("license", "license", "github_license"))] if facts else []}
    return {
        "brand": site["site_name"],
        "home": f"{prefix(lang)}/",
        "theme_toggle": nav["theme_toggle"],
        "consent": site["consent"],
        "links": [
            {"label": nav["blog"], "url": "/blog/", "icon": str(icon("blog"))},
            {"label": nav["docs"], "url": f"{prefix(lang)}/docs/", "icon": str(icon("docs"))},
            {"label": nav["videos"], "url": "/videos/", "icon": str(icon("videos"))},
            {"label": nav["support"], "url": site["sections"]["support_url"], "icon": str(icon("support"))},
            github_link,
        ],
    }


def _language_config(base: str, lang: str, stage_dir: Path, site_dir: Path, site: dict[str, Any],
                     tutorials: Series = Series(None, ())) -> str:
    # Zensical 0.0.67 panics on absolute docs_dir/site_dir and rejects a site_dir outside
    # the config's directory, so both are written relative to <config dir>.
    config_dir = paths.BUILD / lang
    overrides = {
        "docs_dir": stage_dir.relative_to(config_dir).as_posix(),
        "site_dir": site_dir.relative_to(config_dir).as_posix(),
        "site_url": f"{paths.BASE_URL}{prefix(lang)}/docs/",
    }
    hashes = asset_hashes()
    docs_css = hashlib.sha256((paths.THEME / "assets" / "andbible-docs.css").read_bytes()).hexdigest()[:8]
    asset_extra = {"embeds_css": hashes["css/embeds.css"], "lite_yt_js": hashes["js/lite-yt.js"],
                   "analytics_js": hashes["js/analytics.js"], "docs_css": docs_css}
    if not tutorials.episodes:
        nav = tomllib.loads(base)["project"]["nav"]

        def without_tutorial_link(node: Any) -> Any:
            if isinstance(node, list):
                return [without_tutorial_link(item) for item in node
                        if not (isinstance(item, dict) and list(item.values()) == ["/tutorials/"])]
            if isinstance(node, dict):
                return {key: without_tutorial_link(value) for key, value in node.items()}
            return node

        # The source nav is a multiline TOML array; replace only its generated copy.
        start = base.index("nav = [")
        end = base.index("\n]", start) + 2
        base = base[:start] + "nav = " + _toml(without_tutorial_link(nav)) + base[end:]
    lines = []
    seen_theme = seen_extra = False
    for line in base.splitlines():
        key = line.split("=", 1)[0].strip()
        if key in overrides:
            line = f"{key} = {json.dumps(overrides.pop(key))}"
        elif key == "custom_dir":
            line = f"custom_dir = {json.dumps(str(paths.THEME))}"
        lines.append(line)
        if line.strip() == "[project.theme]":
            lines.append(f"language = {json.dumps(theme_language(lang))}")
            seen_theme = True
        if line.strip() == "[project.extra]":
            lines.append(f"site = {_toml(site_extra(site, lang))}")
            lines.append(f"assets = {_toml(asset_extra)}")  # content hashes for the theme's ?v= cache busting
            seen_extra = True
    missing = [*overrides, *(name for name, seen in (("[project.theme]", seen_theme), ("[project.extra]", seen_extra))
                             if not seen), *([] if "custom_dir" in base else ["custom_dir"])]
    if missing:
        raise ValueError(f"zensical.toml: could not apply the generated overrides, missing {', '.join(missing)}")
    return "\n".join(lines) + "\n"


def build_docs(content: Path, out: Path, related: dict[str, list[tuple[str, str]]],
               release: dict[str, Any] | None = None, tutorials: Series = Series(None, ())) -> list[str]:
    """Build every language's docs; `release` (tests) replaces site.yaml's `release:` section."""
    base = paths.WEBSITE / "zensical.toml"
    pages = published_pages(base)
    sitemap: list[str] = []
    for lang in languages(content):
        stage_dir = paths.BUILD / lang / "docs"
        site = strings(content, lang)
        if release is not None:
            site = site | {"release": release}
        stage(content, lang, stage_dir, pages, related,
              release=channel.settings(site, f"content/{lang}/site.yaml"), tutorials=tutorials, site=site)
        # Build inside the config's directory, then copy to the real destination.
        built = paths.BUILD / lang / "site"
        config = paths.BUILD / lang / "zensical.toml"
        config.write_text(_language_config(base.read_text(), lang, stage_dir, built, site, tutorials))
        # Run through this interpreter so the venv's zensical is used, not PATH's.
        subprocess.run([sys.executable, "-m", "zensical", "build", "--clean", "--strict",
                        "-f", str(config)], check=True, cwd=paths.WEBSITE)
        target = out / prefix(lang).lstrip("/") / "docs"
        shutil.copytree(built, target, dirs_exist_ok=True)
        sitemap += [f"{prefix(lang)}/docs/" + ("" if p == "index.md" else p.removesuffix(".md") + "/")
                    for p in pages]
    return sitemap
