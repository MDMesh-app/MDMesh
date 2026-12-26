# README images (`scripts/readme/`)

Generates every image in [`docs/readme/`](../../docs/readme) from the real console build, in light and dark. The
console crops come from the built SPA answered by the screenshot harness's sample data
([`scripts/shots/`](../shots)), so they show the product as it is.

## Regenerate

```bash
scripts/readme/generate.sh --build     # builds web/ first; without --build it uses the existing web/dist
```

`--build` leaves a console in `web/dist` whose enrollment QR is for the release agent. Build `web/` again before you
preview it with a debug agent.

One-time setup:

```bash
(cd web && npm ci)                                   # the build, and the IBM Plex fonts the images use
(cd scripts/readme && npm install && npx playwright install chromium)
python3 -m venv scripts/readme/.venv && scripts/readme/.venv/bin/pip install -r scripts/readme/requirements.txt
```

Python with [fontTools](https://github.com/fonttools/fonttools) is a dev dependency of the SVG step only: it turns
the text into outlines, because GitHub shows README SVGs through `<img>`, where web fonts can't load. `generate.sh`
uses `scripts/readme/.venv` when it exists, otherwise `$PYTHON` or `python3`.

The output is byte-for-byte reproducible: `generate.sh` starts the console's clock at the commit's time
(`SHOTS_EPOCH`), the browser runs in en-US and UTC, and capture serves the console on a fixed port, so the same
commit gives the same files. The one exception is `page-location-*.webp`: its map comes from OpenStreetMap, so it needs
the network and changes when the map does. It empties `docs/readme/` first, so the folder holds exactly what it makes.

## Automatic updates

After each release, the release workflow regenerates the images from `main` (`readme-images`, read-only) and, if they
changed, opens a PR "README images for vX.Y.Z" from `readme/vX.Y.Z` (`readme-pr`); it never pushes to `main`. It
needs the repository setting "Allow GitHub Actions to create and approve pull requests". The PR is opened with the
workflow token, so CI doesn't run on it until a maintainer closes and reopens it.

## <a id="what-it-makes"></a>What the generator makes

| File | What it is | Made by |
|---|---|---|
| `banner-{light,dark}.svg` | ■ MDMesh and three console status cards that arrive like notifications; plays once (5.95 s) | `svg/banner.py` |
| `hero-{light,dark}.webp` | The Overview screen as a flat cutout, with two floating status cards | `compose.mjs` |
| `features-{light,dark}.webp` | The bento grid: six tiles, each a crop of one real card (the website's enroll page) | `compose.mjs` |
| `feature-<name>-{light,dark}.webp` | One tile per README feature, in the bento's style: `devices`, `enroll`, `configurations`, `remote`, `apps` and `rollout` | `compose.mjs` |
| `page-<name>-{light,dark}.webp` | One whole console page per picture in the docs, as `PAGES` in the script lists them | `pages.mjs` |
| `how-it-works-{light,dark}.svg` | A configuration change travelling from "Save and apply" to a device; loops (6.15 s) | `compose.mjs` (raster parts) + `svg/howitworks.py` |
| `architecture-{light,dark}.svg` | The system diagram | `svg/architecture.py` |

The steps, in `generate.sh`:

1. **`capture.mjs`** shoots the console at 2x: the Overview screen and seven cards, each clipped to its DOM box
   (`.cache/shots/`), and the two whole screens the feature tiles use (`SCREENS`). The configuration-editor crops come
   from real clicks on Default's Security settings. README images show the newest release everywhere (`versions.mjs`, from
   the git tags): the console runs it and is up to date. The shared fixtures keep their own versions for the parity
   tests, and a shot page that still shows one of them fails the capture.
2. **`compose.mjs`** lays out the hero, the bento and the feature tiles in HTML and encodes them as WebP. It also
   renders the two "How it works" parts, the console panel and the phone, tilted toward each other with CSS 3D, and
   measures where the line attaches (`.cache/parts/`).
3. **`pages.mjs`** shoots the whole pages the docs show, from the same build and sample data. It also runs alone, to
   redo or add one: `node pages.mjs enroll`.
4. **`svg/build.py`** writes the three SVGs. `svg/kit.py` has the shared pieces: outlined text, the console's colour
   tokens, its status components (StatusDot, StatusPill, Card) drawn as vectors, the engraved background grid and a
   keyframe helper.

The phone shows the agent's own status screen, redrawn from its layout code
(`agent-android/app/src/main/kotlin/com/mdmesh/agent/StatusActivity.kt`, `buildUi`) with sample values for
`WH-SCAN-07`. If that screen changes, update `agentScreen()` in `compose.mjs`. Once there are real device
screenshots, they can replace it.

## The animations

Both SVGs animate with CSS keyframes inside the file. There's no script, and they're self-contained (the raster
parts are embedded as data URIs). Times are absolute milliseconds on one cycle (`kf()` in `svg/kit.py`). Each segment
has its own easing, and the base styles are the finished state, so `prefers-reduced-motion` (`animation: none`) shows
the settled banner and the applied transport. Each part is a group with a plain class name (`stack-p1`, `sig-pill`,
`hiw-packet`, `hiw-node-0`, …), so the motion can be ported into the console as is. The timelines and the reasoning
behind the curves are in the docstrings of `svg/banner.py` and `svg/howitworks.py`.

To check an animation, open the SVG in a browser. Chromium plays it through `<img>` the way GitHub shows it.
