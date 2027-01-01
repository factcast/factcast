# FactCast documentation and blog

## Live preview

Run the watcher from `factcast-docs` with Node.js. It uses only built-in Node.js modules
and the existing documentation build.

```sh
node watch.js
```

Open <http://127.0.0.1:8765/>. Refresh any tabs that were open before starting
the watcher once to enable live reload. Press Ctrl+C to stop the server.

Changes to documentation, blog posts, navigation, images, UI files, extensions or
build configuration trigger a full Antora build. After a successful build, open
preview tabs reload at their previous scroll position. If the build fails, the
last successful preview stays available. Check the terminal for diagnostics.
The watcher checks navigation consistency and leaves file moves to
[`sync-nav.js`](#finding-and-moving-pages).

Use `--port=8766` to change the port or `--petclinic-ref=issue5265` to select
a specific PetClinic revision.

## Manual preview and release builds

Preview documentation from the current checkout, including the blog and shared search,
from this directory:

```sh
mvn install
python3 -m http.server 8080 --directory target/site
```

Open <http://localhost:8080/> for the documentation and
<http://localhost:8080/blog/index.html> for the blog.
Multi-release builds share one current blog at `/blog/`, and every documentation
version links to it.

`mvn antora` builds the site without packaging or installing the module.
For local absolute URLs, append `-Dantora.additionalOptions=url=http://localhost:8080/`.

From the repository root, build the published site containing all stable releases
and the current blog:

```sh
mvn -B -pl factcast-docs -Dantora.playbook=antora-playbook-release.yml package
```

The release build requires a full checkout with release tags available. It reads
documentation from stable numeric tags starting at `0.12.5`, excluding prereleases
and development branches. The version mapping in `antora.yml` derives stable
versions from numeric tags and keeps local branch previews at `latest`. The two
original Antora releases, `0.12.5` and `0.12.6`, receive their numeric version during
aggregation because their descriptors declare `latest`. The original tags and
document contents remain unchanged. Only the blog module
from the current default-branch checkout is added to the newest stable version;
development documentation and historical blog snapshots are excluded.

Each release has permanent URLs under `/docs/<version>/`. Both the sidebar and
toolbar version selectors keep you on the same page. If a release lacks that
page, its link opens the release overview. The site root and stable document links use the
highest stable version. Compatibility pages under `/docs/latest/` redirect to the
same page in that version and preserve query strings and anchors; image and
attachment URLs under that prefix remain available too.

The documentation workflow uses the builder from the default branch and publishes
the complete site on each stable GitHub release and on blog page changes to `main`.
It can also be run manually. Its Kotlin source is `.github/kts/docs.main.kts`;
regenerate `.github/workflows/docs.yaml` after changing it:

```sh
kotlin .github/kts/docs.main.kts
```

## Finding and moving pages

Edit the landing page in [`ROOT/index.adoc`](src/main/asciidoc/modules/ROOT/index.adoc).
A relative symlink at `ROOT/pages/index.adoc` lets Antora publish it at `/docs/<version>/index.html`.

For the other pages, follow the [sidebar](src/main/asciidoc/modules/ROOT/nav.adoc) from
[`ROOT/pages`](src/main/asciidoc/modules/ROOT/pages). Each label becomes a lowercase
path segment with words separated by hyphens. Top-level pages and sections use
`index.adoc`. For example, **Development → Factus → Projections → Projection types → Aggregate**
maps to [`development/factus/projections/projection-types/aggregate.adoc`](src/main/asciidoc/modules/ROOT/pages/development/factus/projections/projection-types/aggregate.adoc).
The published path under `/docs/<version>/` uses the same structure with `.html`.

To reorganize pages, edit [`ROOT/nav.adoc`](src/main/asciidoc/modules/ROOT/nav.adoc) first.
Move entire lines, change the number of leading stars to adjust nesting, or edit the
labels in brackets. **Keep the existing xref targets** so the script can find the
original files. To add a page, create its source and add a sidebar entry pointing to it.

Run these commands from `factcast-docs` with Node.js. The first command only reports
problems and pending moves. The second applies the moves.

```sh
node sync-nav.js --check
node sync-nav.js --apply
```

The check also runs automatically on documentation builds and in `mvn test`.
It fails if any moves are pending, a target is missing, two entries conflict, or a
page has no sidebar entry. The landing page, `About/imprint.adoc` and `About/thanks.adoc`
are required separately because the site title and footer link to them. Blog posts
have their own navigation.

Resolve missing targets and orphans before applying moves. If you see both for the
same page, point its sidebar entry back to the existing file. The script saves the
originals under `/tmp/agents` and prints the backup path. It updates the navigation,
AsciiDoc cross-references, relative HTML image paths and source links in this README.
Review the changes and run `mvn antora` to preview them. Published URLs change with
page paths.

## Source excerpts from example applications

The [optimistic locking guide](src/main/asciidoc/modules/ROOT/pages/development/factus/optimistic-locking.adoc),
[DynamoDB guide](src/main/asciidoc/modules/ROOT/pages/development/factus/projections/examples/dynamodb.adoc)
and [MongoDB guide](src/main/asciidoc/modules/ROOT/pages/development/factus/projections/examples/mongodb.adoc)
include tagged source through relative symbolic links in
[`ROOT/examples`](src/main/asciidoc/modules/ROOT/examples).
Use a checkout that preserves symbolic links. Antora resolves the source in the same branch
or release tag as the guide. Edit the original source and keep the `tag::name[]` and
`end::name[]` comments around the lines readers should see.
When moving an example, update its symlinks and the source path attributes at the top of the guide.

PetClinic links on GitHub use the branch or release tag being built. When previewing
an unpublished branch, point those links at a published ref containing the same example
with `mvn antora -Dantora.additionalOptions=attribute=petclinic-ref=REF`.
Replace `REF` with the branch, tag or commit. The Java excerpts still come from your checkout.

## Refresh the snapshot benchmark

The [snapshot benchmark page](src/main/asciidoc/modules/ROOT/pages/development/factus/snapshots/serializers/snapshot-benchmark.adoc)
uses the measurements from the separate [factcast-benchmarks](https://github.com/factcast/factcast-benchmarks)
repository. Follow the run instructions in `factcast-snapshot-benchmark/README.md`.
Copy `results.csv` and `jmh.json` from the same run to `src/main/asciidoc/modules/ROOT/attachments/`
as `snapshot-serializers.csv` and `snapshot-serializers.json`. Remove machine-specific
paths from the JMH metadata. Update the findings, FactCast revision and environment on the page.

Antora renders the chart tables from each release's CSV during the documentation build.
Run `mvn test` in `factcast-docs` to check the workload matrix and reported medians
against the JMH samples. Building the site never runs the benchmark.

## Blog and search

See the [blog contributor guide](src/main/asciidoc/modules/blog/README.md) for authoring, drafts, pagination,
RSS, a blog-only preview and validation with `mvn -Ptest-blog verify`.

Search covers the selected documentation version and the current blog. From the
blog it uses the newest stable documentation. Select **All versions** to search
older and newer releases too. Each page appears once under its linked breadcrumb,
such as “Reference / Server properties”. Breadcrumbs follow the current sidebar
and fall back to the URL path for pages outside it. The title and section links open the selected release
when it matches, otherwise the newest matching release. Use **Available in** to
open a different matching version. Documentation and blog results appear side by
side on desktop and stack on smaller screens.

With Chromium installed, run these checks from `factcast-docs` for the
single-version preview and multi-release site respectively. They exercise
desktop and mobile search and image lightboxes, including local HTML files.

```sh
mvn -Ptest-search-ui verify
mvn -Ptest-search-ui -Dantora.playbook=antora-playbook-release.yml verify
```

Set `CHROMIUM_BIN` if the executable
is not available as `chromium` on your PATH.

Article images open in a lightbox when clicked. Close it with the X button or
Escape to return to the same reading position. Existing image links keep their
destination; add `[.no-lightbox]` before an image macro to disable enlargement.

GLightbox 3.3.1 is bundled locally under `supplemental-ui/js/vendor/` and
`supplemental-ui/css/vendor/`, with its MIT license beside the JavaScript file.
The assets are the unmodified `dist` files from the
[GLightbox npm release](https://www.npmjs.com/package/glightbox/v/3.3.1), verified
against npm's SHA-512 integrity value. No CDN is used for the lightbox.
