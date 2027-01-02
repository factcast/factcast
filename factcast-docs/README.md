# FactCast documentation and blog

Preview documentation from the current checkout, including the blog and shared search,
from this directory:

```sh
mvn-lite install
python3 -m http.server 8080 --directory target/site
```

Open <http://localhost:8080/> for the documentation and
<http://localhost:8080/blog/index.html> for the blog.
Multi-release builds share one current blog at `/blog/`, and every documentation
version links to it.

`mvn-lite antora` builds the site without packaging or installing the module.
For local absolute URLs, append `-Dantora.additionalOptions=url=http://localhost:8080/`.

From the repository root, build the published site containing all stable releases
and the current blog:

```sh
mvn-lite -B -pl factcast-docs -Dantora.playbook=antora-playbook-release.yml package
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

## Source excerpts from example applications

The [optimistic locking guide](src/main/asciidoc/modules/ROOT/pages/Usage/factus/optimistic-locking.adoc),
[DynamoDB guide](src/main/asciidoc/modules/ROOT/pages/Usage/factus/projections/example/example-dynamodb.adoc)
and [MongoDB guide](src/main/asciidoc/modules/ROOT/pages/Usage/factus/projections/example/example-mongodb.adoc)
include tagged source through relative symbolic links in
[`ROOT/examples`](src/main/asciidoc/modules/ROOT/examples).
Use a checkout that preserves symbolic links. Antora resolves the source in the same branch
or release tag as the guide. Edit the original source and keep the `tag::name[]` and
`end::name[]` comments around the lines readers should see.
When moving an example, update its symlinks and the source path attributes at the top of the guide.

## Blog and search

See the [blog contributor guide](src/main/asciidoc/modules/blog/README.md) for authoring, drafts, pagination,
RSS, a blog-only preview and validation with `mvn-lite -Ptest-blog verify`.

Search covers the selected documentation version and the current blog. From the
blog it uses the newest stable documentation. Select **All versions** to search
older and newer releases too. Each page appears once under its linked breadcrumb,
such as “Setup / Properties”. The title and section links open the selected release
when it matches, otherwise the newest matching release. Use **Available in** to
open a different matching version. Documentation and blog results appear side by
side on desktop and stack on smaller screens.

With Chromium installed, run these checks from `factcast-docs` for the
single-version preview and multi-release site respectively. They exercise
desktop and mobile search and image lightboxes, including local HTML files.

```sh
mvn-lite -Ptest-search-ui verify
mvn-lite -Ptest-search-ui -Dantora.playbook=antora-playbook-release.yml verify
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
