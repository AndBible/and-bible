# Authoring guide for andbible.org

Build and preview with `make site site-serve` (http://localhost:8000/). Validate with
`make site site-check`. Both need `uv`.

## Directory map

```
website/content/
  en/                 English, the source of truth (served at the site root)
    site.yaml         UI strings, nav labels, hero text
    blog/             posts: YYYY-MM-DD-slug.md
    pages/            standalone pages: privacy.md, terms.md, ...
    docs/             user documentation (built by Zensical, served at /docs/)
  <lang>/             translation, mirrors en/ (served at /<lang>/)
```

`website/content-root/` (optional) is copied verbatim to the site root, dot-directories included: put
files that must be served at a fixed path there, e.g. `.well-known/org.flathub.VerifiedApps.txt`. The build also
writes an empty `.nojekyll` so GitHub Pages keeps `.well-known`, and refuses a file that would replace a generated one.

Images and video thumbnails live in the media repo (`website/media`, a submodule), not here.

## Blog posts

File name `YYYY-MM-DD-slug.md`, with YAML front matter:

| Key | Required | Notes |
|---|---|---|
| `title` | yes | |
| `date` | yes | `YYYY-MM-DD`, must equal the file name prefix. Optionally `'YYYY-MM-DD HH:MM'` (quoted): the time only orders posts of the same day (later first; no time counts as 00:00, then slug order). It does not change the URL |
| `slug` | yes | lowercase-kebab-case, not `page` |
| `summary` | yes | used in lists, feeds and meta tags |
| `url_date` | no | `YYYY-MM-DD`; only for migrated posts whose old WordPress URL date differs from `date`. Leave it out for new posts: the URL is `/<url_date as YYYY/MM/DD>/<slug>/` and defaults to `date` |
| `categories`, `tags` | no | lists of names |
| `image` | no | path inside the media repo, must exist; the feature graphic |
| `image_alt` | with `image` | required whenever `image` is set, forbidden without it |

## Images

Put them in the media repo under `blog/YYYY/MM/`, as WebP. Feature graphics are 1200x630; inline
images at most 1600 px wide. Reference them as `/media/blog/YYYY/MM/name.webp`. Commit in the
media repo first, then bump the gitlink here.

## YouTube

Put the video URL alone on its own line. The build turns it into a thumbnail button (no embed, no
third-party request until the visitor clicks). After adding one, run `make site-thumbs` to fetch the
thumbnail into the media repo.

Changed a thumbnail on YouTube? Refresh the local copy (ids or URLs; `--all` for every video,
`--dry-run` to preview):

```
make site-thumbs THUMBS_ARGS="--refresh <id-or-url> [<id-or-url> ...]"
```

It prefers `maxresdefault`, falls back to `hqdefault` (black letterbox bars cropped away) and then
`mqdefault`, and reports each video as changed or unchanged; a failed id keeps its old file and the
exit code is non-zero. Then commit in the media repo and bump the gitlink here, pushing media first:

```
git -C website/media add videos && git -C website/media commit -m "thumbnails: refresh <id>"
git add website/media && git commit -m "website: bump media (thumbnail refresh)"
```

## Tutorial series (AndBible 6.0)

`data/tutorials.yaml` is the public data of the 6.0 video series: the order, English title, docs page
(+ optional heading `anchor`) and YouTube id of "What's new" and the 32 tutorials, plus the `placeholder`
("videos coming soon") video. It is hand-maintainable, and the site build reads only this file, never
`website/video/` (a private submodule is planned for that).

- `/tutorials/` shows the tutorial series grouped by topic. `/videos/` is the current catalog feed for videos published on or after 2026-11-01; `/videos/archive/` contains older videos grouped by topic.
- Each docs page that has an episode shows its video(s) under the page title, in episode order. An episode whose
  `youtube` id is `null` shows a compact "Coming soon" note linking the placeholder video (the AI page has four
  episodes; four identical placeholder thumbnails would look broken). Once the id is set, the embed (click-to-load,
  `youtube-nocookie`) replaces the note. A video that is also in `videos.yaml` with the same `docs:` is not repeated
  under "Related videos".
- **Ids stay in sync by tooling:** `youtube_upload.py upload --execute` prints the `TutorialVideos.kt` line and also
  writes the id into `tutorials.yaml` (a one-line edit; commit both). Run `make site-thumbs` afterwards to fetch the
  thumbnail (commit it in `website/media` first, then the gitlink). `tests/test_tutorials.py` fails when the
  episodes or ids of `tutorials.yaml` and `TutorialVideos.kt` differ.
- New episode: add a line to `tutorials.yaml`, add its number to exactly one `groups` entry, and add a `TutorialVideos.Episode` entry and the episode folder.
- UI strings are `videos.tutorials.*` and `videos.archive.*` in `content/en/site.yaml`.

## New video -> blog post

```bash
cd website && uv run python -m sitegen.newvideo <url-or-id> --topic "Getting started" \
  --summary "One or two sentences." [--title T] [--slug S] [--date YYYY-MM-DD] [--docs PAGE] \
  [--published YYYY-MM-DD] [--version X.Y] [--kind video|whats-new|interview] [--short] [--category C] [--tag T] [--no-post]
```

It reads the title from YouTube (unless `--title`) and the publication date from the watch page
(unless `--published`; if the scrape fails the tool says so and asks for the flag), looks up the AndBible
version current on that date in the GitHub releases (`version:`, shown in /videos/archive/; `--version` overrides, a failed lookup
only prints a note and leaves it out), appends a line to `data/videos.yaml`, fetches
the thumbnail into the media repo and writes `content/en/blog/<date>-<slug>.md` (no feature image:
the thumbnail would duplicate it). The catalog `kind` defaults to `video`; use `whats-new` or `interview` for those kinds. The `post` field is automatically set to the new post slug, and omitted with `--no-post`. It refuses a known id, an unknown topic, a `--docs` page that is
not published, `--docs` on a short, and an existing post. `published` is a required catalog field
(`YYYY-MM-DD`, not in the future); the landing page shows the tutorial series teaser when available and up to two newest current-feed videos by date. Then extend the post body, commit in the
media repo first, bump the gitlink, and run `make site site-check`. The `video-blog-post` skill
(`.claude/skills/`) drives this end to end.

## Landing page reviews

The "What users say" carousel on the home page comes from `data/reviews.yaml`, a hand-curated list
of `{year, text}` entries (validated by `sitegen/reviews.py`; the English strings are in `site.yaml`).

- Rules: only 5-star Google Play reviews, wording unchanged (fix only obvious typos, capitalisation and punctuation; never rephrase), **no reviewer names**
  anywhere in the data or the built site, and any cut marked with `…`. Never reword.
- To refresh: `cd website && uv run python -m sitegen.play_reviews [--min-len 60 --max-len 420 --limit 30]`
  lists the most helpful 5-star reviews on the console (names shown there are for your reference
  only). Copy the year and text of the ones you pick into `data/reviews.yaml`; the tool never writes
  the catalog and the build never calls it (it uses an undocumented Google Play endpoint and fails
  with a clear message if that changes).
- It is a one-at-a-time carousel (`assets/js/reviews-carousel.js`): auto-advance every 10 s, pausing on
  hover, keyboard focus and a hidden tab, and stopping for good after prev/next; none under reduced
  motion. Without JS the cards are a plain list. **Display order = file order**, so interleave years
  and topics and put a short, strong one first. Aim for about 15-25 entries (20 today).
- After touching it run `node tests/reviews-carousel.mjs` (see its header; needs the site served).

## Galleries

```html
<div class="gallery" markdown>
![First screenshot](/media/blog/2025/01/one.webp)
![Second screenshot](/media/blog/2025/01/two.webp)
</div>
```

## User documentation

- Pages are in `en/docs/`. Edit the Markdown there directly: it is the source of truth. The
  scripts in `website/sitegen/migrate/` were a one-shot RST-to-Markdown migration kept for
  reference; do not re-run them. The old RST repository (`AndBible/docs`) is deprecated.
- Add each new page to the `nav` in `website/zensical.toml`; pages not in the nav are not built.
- Keep headings stable: the app links to their anchors as
  `https://andbible.org/docs/<page>/#<id>`. Renaming a heading the app links to fails the tests.
- A user-visible app change updates the matching docs page in the same PR.

### Docs formatting

(Formerly the published `style_guide` page, now only here.)

- Inline: `*italics*`, `**bold**`, `` `code` ``. A definition list is `Term` then `:   Definition`.
- Lists need a blank line before them. Numbered lists renumber automatically.
- Images: `[![Alt](images/name.png){ .align-center style="width: 200px" }](images/name.png)`.
- Notes: an admonition, `!!! note` followed by an indented paragraph after a blank line.
- Links: `[text](https://example.org)` externally, `[text](bookmarks.md)` to another page,
  `[text](bookmarks.md#creating-a-bookmark)` to a section, `[text](#inline-formatting)` within a page.
- Tables use pipes, `| Column | Column |` with a `| --- | --- |` row under the header.
- The nav (`zensical.toml`) mirrors the learning path of the tutorial series. A nav entry that is not a
  page, such as `{ "All videos" = "/videos/" }`, is a link: it is skipped by the page checks and by the
  in-app user guide. The "Browse by topic" part of `docs/index.md` lists the nav sections only.

## Translations

`content/<lang>/` mirrors `content/en/`. Any file may be missing; the English file is used
instead. The keys in `<lang>/site.yaml` merge over the English ones, so translate only what you
need. A language exists once `content/<lang>/site.yaml` does.
