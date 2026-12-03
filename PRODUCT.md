# Product

<!-- impeccable:product-schema 1 -->

## Platform

web

<!--
  Recorded as `web` because the schema's enum is web / ios / android / adaptive and this project is a
  desktop IntelliJ Platform plugin, which it has no value for. The design artifact this record exists
  to govern is the plugin's SVG identity mark, rendered by a vector engine rather than by any
  platform's UI toolkit, so none of the native references apply.

  This design brief is based on repository evidence. Inferred details are marked in the relevant sections.
-->

## Users

<!-- INFERRED from README.md, VfoxBundle.properties -->

Developers working in JetBrains IDEs (IntelliJ IDEA, WebStorm, PyCharm, GoLand, DataGrip) who manage
their toolchains with [vfox](https://vfox.dev). They sit between two systems that do not know about
each other: vfox installs and selects SDK versions, and the IDE keeps its own SDK table, build-tool
settings and terminal environment. The job is to make those two agree without hand-registering paths.

Their situation at the moment of contact is a project that declares versions in `.vfox.toml` /
`.tool-versions` (or a machine carrying several installed versions of the same SDK), and an IDE that
is quietly using something else.

## Product Purpose

<!-- INFERRED from README.md and plugin.xml's <description> -->

The plugin detects the SDKs vfox has installed and offers every one of them as a selectable SDK
candidate in the IDE, so vfox paths no longer have to be registered by hand. It covers every plugin
`vfox available` offers (44), registers each where the IDE models one (Java, Kotlin, Python), through
the IDE's own model where it does not (Go, Node.js), wires the build tools (Maven home, Gradle JVM),
and puts the rest on `PATH`.

Success: an SDK installed by vfox is selectable in the IDE, and the version a project declares is the
one the IDE actually uses.

## Positioning

<!-- INFERRED from README.md -->

One catalogue maps every vfox plugin to how far the IDE can be wired to it, and a declared version is
*resolved* to one that is installed — exact, then segment prefix, then nearest release on the same
`major.minor` — so a declaration that does not match an install byte-for-byte still takes effect
instead of silently doing nothing.

The plugin offers installed SDKs as candidates and uses each project's explicit vfox selections to
set supported IDE SDKs by default. Users can turn off that synchronization while keeping the
candidates available.

## Operating Context

<!-- INFERRED from README.md, plugin.xml -->

- A `vfox` tool window in the right dock: every discovered version, which is active, which the
  project requests, whether a row is machine-wide or one of the project's own `.vfox/sdks` links, and
  how each SDK kind is supported (*SDK*, *build tool*, *env only*).
- A settings page under Settings → Tools → vfox SDKs.
- The IDE's own surfaces it feeds: Project Structure → SDKs, the Gradle JVM combo, Maven home, the Go
  GOROOT list, the Node.js interpreter combo, the built-in terminal, Run/Debug environments.
- Distribution through the JetBrains Marketplace, where the plugin appears as a 40px tile in the
  plugin list and at 80px on its detail page.

## Capabilities and Constraints

<!-- INFERRED from build.gradle.kts, plugin.xml, README.md -->

- Build 262+ of an IntelliJ Platform product; each integration loads only where its bundled plugin is
  present, so one build runs across five products.
- The identity mark must meet the Marketplace's Plugin Logo requirements: SVG, one 40×40 file
  (`pluginIcon.svg`) plus an optional dark-theme file (`pluginIcon_dark.svg`), ideally under 2–3 kB,
  with transparent margin around the perimeter.
- It is drawn by the IDE at 40px in the plugin list and 16–24px in dense lists, so legibility at small
  sizes is a hard constraint, not a preference.
- Both files must read on a light and a dark IDE chrome; the dark variant exists for that.

## Brand Commitments

<!-- INFERRED from vfox.dev and the version-fox/vfox repository's logo asset -->

- **vfox is the subject, and its identity is known.** vfox's mark is an orange fox (`#FF9223` sampled
  from its published logo) with dark green linework on a dark ground, and its own logo already carries
  a plugin/connection motif. A mark for this plugin that shares vfox's colours reads as part of that
  ecosystem rather than a generic tool.
- The plugin's own name is **vfox Integrator**; the plugin id `com.dr5hx.vfox.integrator` and the
  vendor `dr5hx` are fixed by the published listing.
- INFERRED: the author asked for the mark to be designed from the product's *functional* attributes,
  which makes "what the plugin does" the brief, not vfox's own mascot.

## Evidence on Hand

- `src/main/resources/META-INF/pluginIcon.svg` and `pluginIcon_dark.svg` — the incumbent mark (three
  stacked rhombi), authored 2026-11-28 and being replaced at the author's request.
- The superseded icon was byte-for-byte the JetBrains plugin template's default `pluginIcon.svg`,
  which is what the Marketplace review rejected; this is recorded in `CHANGELOG.md` under `[1.0.1]`.
- `README.md` — the full capability table and the SDK-kind coverage model.
- **Absences future work must not fabricate:** there are no published user counts, testimonials,
  benchmarks, or press. The plugin is at 1.0.x on the Marketplace with a single author.

## Product Principles

1. **Follow the project.** The project's explicit vfox selections drive synchronization. Users can
   turn synchronization off and keep the candidates available.
2. **Many versions, one chosen.** The product's whole reason to exist is that several versions of the
   same SDK coexist and one of them is right for this project.
3. **Bridge two systems.** vfox's store and the IDE's SDK model are the two sides; the plugin's job is
   the join between them.
4. **Read at 16px first.** The mark's first duty is to be identifiable in a dense plugin list.
5. **Degrade to nothing where unsupported.** Absent a bundled plugin, an integration is simply absent,
   never broken.

## Accessibility & Inclusion

<!-- INFERRED from the Plugin Logo requirements -->

The mark must not rely on colour alone to be distinguishable in a list of other plugin icons, and must
hold contrast against both light and dark IDE chrome. Its silhouette is the load-bearing part; the
palette reinforces it.
