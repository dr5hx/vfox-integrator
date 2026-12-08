<!-- Keep a Changelog guide -> https://keepachangelog.com -->

# vfox Integrator Changelog

## [Unreleased]

## [1.1.6] - 2026-12-09

### Fixed

- Keep matching `.vfox/sdks` links in project settings for Maven, Gradle, Deno, Terraform, and Go.
  Use the selected version’s installation directory when there is no matching link.
- Report an invalid Go installation without changing the project SDK.

## [1.1.5] - 2026-12-05

- Apply the project's vfox Maven home and local Gradle distribution after project activation, a
  rescan or reopening, when opted in. Preserve Maven and Gradle Wrappers and leave the Gradle JVM
  unchanged. Log the result of the IDE update separately from the vfox selection.
- Route existing project SDK and build-tool writes through a shared eligibility check and action log.
  A missing adapter or a failed update does not block the remaining integrations or terminal use.
- Add a confirmed project action to set an existing Maven Wrapper's pinned distribution from an
  installed Maven release. Leave checksums, custom URLs and normal project activation unchanged.
- Add separate opt-ins for project Deno and Terraform executable paths via their optional IDE plugins.
  Preserve the JavaScript runtime and remote paths; do not run either executable or modify Terraform files.
- Offer read-only manual SDK, interpreter and toolchain paths for installed secondary tools, plus
  PATH directories for environment-only tools. Copying a candidate does not change IDE or vfox settings.
- Show SDK synchronization and terminal injection up front. In Advanced settings, group integrations
  by tool with compact labels, and keep paths and diagnostics together. Saved values and defaults
  are unchanged.
- Adapt the installed-version tool window to the dock width. Group project and global actions by
  scope, expose Install directly, and keep full manual-candidate paths in the preview, not every row.
- Clarify that the optional custom vfox path overrides detection. Leave it empty to auto-detect.

## [1.1.4] - 2026-12-03

- Project opens within one minute reuse a successful SDK scan. New scans run at most two `vfox info`
  calls in parallel. Registration avoids probing existing JDKs and merges Node interpreters in a batch.
- Sync IDE project SDKs with the project's vfox selections by default, including after a rescan.
  The single Project SDK slot prefers Java, then Python, then Kotlin. Node.js and Go use separate settings.
- The vfox log links user operation outcomes to related commands and diagnostics by operation ID.
  Commands record their start, exit status and duration, with short stdout and stderr summaries.
  Raw output from configuration and environment commands is omitted. **Open log** in the tool
  window shows the result.
- Right-click an SDK version to use or clear it for the project or globally, copy its path, or uninstall
  it. The tree shows a globe for global use and a folder for project use. When both scopes use the
  same version, the globe and folder share one outline. Select an SDK family to see both versions or install another.
- Add, refresh and remove vfox plugins, download SDK versions, and uninstall individual releases.
  The plugin page is one list: the field narrows it, and right-clicking a row (or **Shift+F10**)
  offers what that row can do. Installed plugins are listed first and carry a check mark; each names
  the release installed here, next to the one your registry offers when that is genuinely newer. The
  catalog rows below them name the release installing one would fetch.
  Right-clicking an installed one offers **Update plugin** and **Remove plugin**; anything else the
  catalog carries offers **Install plugin**. Refreshing re-reads the plugin definition and keeps the
  versions it already manages; you can also do it from an SDK family's context menu. Removing a plugin shows the affected
  versions for confirmation.
- Each installed version in the tree shows the label vfox gives it — **LTS**, **stable**, **JavaFX** and
  the like — read from the plugin's own cached version list, so it costs no extra vfox call. The label
  also appears in the version's detail pane.
- A Java version in the tree names the vendor that built it — `Temurin`, `Zulu`, `Liberica`,
  `Corretto` and the rest. The java plugin offers one Java version from twenty-odd distributions, so
  the number alone does not say which build is installed; vfox writes the short name into the release
  name (`21.0.2+13-tem`), and that is where the label is read from. A release with no such suffix is
  the OpenJDK build, a JavaFX one is read past its `-fx`, and a JDK linked under a name vfox does not
  recognise falls back to the vendor recorded in the JDK's own `release` file. No other SDK needs
  this: vfox offers each of their releases from a single source.
- The install dialog offers a JDK distribution selector and shows release notes, bundled tools and LTS
  status where provided. Plugin choices display the version installed locally or offered by the registry.

## [1.0.1] - 2026-11-28

### Fixed

- The plugin now ships its own logo. It had been carrying the icon that comes with the JetBrains
  plugin template — the same artwork the default plugin SDK icon uses — which is why the Marketplace
  review asked for a custom one. The new mark is three plates offset along the diagonal with the
  front one solid: the versions vfox keeps installed, stacked, with the one a project is using
  brought to the front, drawn in vfox's own orange over its dark green.

  The two quiet plates carry deliberately different shades. Drawn in one colour they merge and the
  mark stops reading as three stacked versions, so the palette was tuned by measurement rather than
  by eye: the front plate is a slightly deeper orange than vfox's brand value, which measures only
  2.24:1 on white and would sit under the 3:1 a graphic needs, and the dark-theme variant lifts both
  quiet plates, which would otherwise fall to 1.02:1 against a dark IDE and disappear. No code
  changed.

## [1.0.0] - 2026-11-26

First public release. The plugin detects SDKs managed by [vfox](https://vfox.dev) and offers every
installed version as a selectable SDK candidate in JetBrains IDEs.

- Registered through a real `SdkType` where the IDE models one (Java, Kotlin, Python), through the
  IDE's own model where it does not (Go, Node.js), into the build tools (Maven home, Gradle JVM),
  and onto `PATH` for the toolchains that have no IDE SDK model (Rust, Ruby, Deno, Zig, …).
- A `vfox` tool window lists every discovered version and how each SDK kind is supported, with
  *Rescan*, *Register as SDKs* and *Open Log* actions.
- The version a project declares in `.vfox.toml` / `.tool-versions` / the legacy version files is
  pre-selected, and a declaration that does not match an install exactly is resolved to one that
  does (exact, then segment prefix, then the nearest release on the same `major.minor`).
- vfox's `PATH` and variables reach the built-in terminal, and optionally Gradle's JVM, Maven's
  home and Run/Debug configuration environments; a project's own IDE SDKs can be pointed at the
  versions it declares (off by default).
- Every scan is summarised in a balloon and recorded in full in a dedicated
  `vfox-integrator.log`.
- Runs in IntelliJ IDEA, WebStorm, PyCharm, GoLand, DataGrip and other IntelliJ Platform products;
  each integration loads only where the bundled plugin it needs is present.

## [1.0.0-alpha01] - 2026-11-26

### Changed

- The plugin is now named **vfox Integrator** (id `com.dr5hx.vfox.integrator`, detection log
  `vfox-integrator.log`). It was `vfox recognize`.

### Added

- A dark-theme plugin logo (`pluginIcon_dark.svg`) beside the light one, and an MIT
  [LICENSE](LICENSE) — both required by the JetBrains Marketplace listing.
- Signing and publishing wiring for the JetBrains Marketplace: `signPlugin` /
  `publishPlugin` take their secrets from the environment, `scripts/generate-signing-key.ps1`
  creates the signing key pair outside the repository, and `scripts/publish.ps1` signs the
  distribution and uploads it. See the README's *Publishing* section.
- Discovery of every SDK version installed by [vfox](https://vfox.dev): the vfox home is resolved
  from `VFOX_HOME`, `~/.vfox` or `~/.version-fox`, and SDK storage honours
  `storage.sdkPath` in `config.yaml`. Both directory shapes vfox uses are searched — most SDKs live
  under `<storage>/cache/<sdk>/` and some (golang) directly under `<storage>/<sdk>/` — so no SDK is
  missed for living in the "other" place.
- A catalogue of every plugin `vfox available` offers (44 of them), mapping each to how far the IDE
  can be wired to it: registered as an IDE SDK through a real `SdkType` (Java, Kotlin, Python),
  through a dedicated IDE model (Go, Node.js), into a build tool (Maven, Gradle), or offered through
  the environment alone (Rust, Ruby, Deno, Zig, and the rest). A plugin newer than the catalogue is
  env-only by default rather than ignored.
- Registration of discovered versions as IDE SDK candidates, each as its own entry (for example
  `vfox-java-21.0.2+14-librca`), idempotently. The `SdkType` is resolved by class name at run time,
  so the same build registers Java in IntelliJ IDEA, Python in PyCharm, and nothing where the SDK
  kind is absent — no per-product config file and no `NoClassDefFoundError`. Candidates are reduced
  to one entry per **real executable**: a project's `.vfox/sdks` link and the store directory it
  points at are the same binary, so both are not registered as two.
- A `vfox` tool window listing every discovered version, marking the active one, the version the
  current project requests, and how each SDK kind is supported, with *Rescan*, *Register as SDKs* and
  *Open Log* actions.
- Project version resolution from `.vfox.toml`, `.tool-versions`, `.node-version`, `.nvmrc` and
  `.sdkmanrc`. The project's own files are authoritative; the `vfox` CLI is consulted only when they
  declare nothing, so the global versions vfox would inherit are not mistaken for what the project
  asks for. The project's `.vfox/sdks` junctions are read too, covering a project set up with
  `vfox use` but holding no version file.
- A project's `.vfox/sdks` links are offered as candidates in their own right, with the
  project-local link path (`<project>/.vfox/sdks/<sdk>`) as the SDK home — the path the project and
  the IDE's own configuration for it use — and the machine-wide store it resolves to shown beside it
  in the tool window's *Original* column, so both paths stay visible. A link and the store version
  it points at are one executable, so they collapse to a single candidate (the link), and project
  links are ranked above the machine-wide versions: what a project selects takes precedence.
- An optional integration (off by default) that sets each **project's** own IDE SDKs to the versions
  it declares in vfox: the project SDK (its JDK), the project's Node.js runtime, and the project's Go
  SDK, each when the project declares that SDK. It is the only integration that writes a project's
  own configuration, which is why it is a setting; nothing is written for an SDK the project does not
  declare, or when the project already uses it.
- The settings page shows the **detected** vfox executable in the field rather than leaving it blank,
  so the path actually in use is visible; clearing the field keeps auto-detection, and typing a path
  overrides it.
- Every user-visible string now comes from a message bundle with a Chinese translation
  (`VfoxBundle_zh_CN.properties`), and the settings page's executable field is sized to the window
  instead of stretching across it. A language pack only translates the platform's own bundles, so
  text written into the plugin's code stayed English under a localized IDE; a bundle is what the
  language pack mechanism can actually reach.
- A declared version is resolved to one that is installed — exact, then segment prefix
  (`java = "11"` → `11.0.16+8-librca`), then the nearest release on the same `major.minor`
  (`maven = "3.9.15"` → `3.9.16`) — so a declaration that does not match an install exactly still
  binds, and Maven's home, Gradle's JVM and the terminal environment take effect.
- Build-tool integration: vfox `PATH` and variables in the built-in terminal; a vfox JDK offered to
  Gradle as a Gradle JVM; Maven's home pointed at a vfox Maven for projects that declare one; vfox
  variables added to Run/Debug configuration environments.
- A settings page under Settings → Tools → vfox SDKs for the vfox executable, the SDK kinds to
  register (offered per product, so only kinds that would do something here appear), the build-tool
  integrations to enable, and the detection feedback. Disabled kinds are stored as exceptions, so a
  newly catalogued SDK is registered by default without a settings migration.
- Detection feedback: a balloon summarising each scan that found SDKs, and a dedicated
  `vfox-integrator.log` beside the IDE's other logs recording every scan in full (one line per
  version, with its resolved home and environment variables). Both are on by default and can be
  turned off; the log is also reachable from the tool window's *Open Log* action.
- The tool window fills itself in as soon as a scan finishes, rather than staying on "not scanned
  yet" until the user rescans: a completed scan is published on `VfoxService.SCAN_COMPLETED`, which
  the window subscribes to, so it does not matter whether the start-up scan lands before or after the
  window is built. The start-up scan also now runs even when every SDK-registration toggle is off —
  those toggles decide what is registered, not whether vfox is read, and skipping the scan had left
  the window empty and starved the build-tool integrations. Tool-window columns are sized to their
  content (the table scrolls sideways) instead of being squeezed equally into the window's width,
  which had clipped every header to two characters; a long path is cut short in the cell with the
  whole value shown as a tooltip.
- Cross-product support: each integration loads only where its bundled plugin is present, so one
  build runs in IntelliJ IDEA, WebStorm, PyCharm, GoLand and DataGrip. On start-up the plugin scans
  vfox in the background.

[Unreleased]: https://github.com/dr5hx/vfox-integrator/compare/v1.1.6...HEAD
[1.1.6]: https://github.com/dr5hx/vfox-integrator/compare/v1.1.5...v1.1.6
[1.1.5]: https://github.com/dr5hx/vfox-integrator/compare/v1.1.4...v1.1.5
[1.1.4]: https://github.com/dr5hx/vfox-integrator/compare/v1.0.1...v1.1.4
[1.0.1]: https://github.com/dr5hx/vfox-integrator/compare/v1.0.0...v1.0.1
[1.0.0]: https://github.com/dr5hx/vfox-integrator/compare/v1.0.0-alpha01...v1.0.0
[1.0.0-alpha01]: https://github.com/dr5hx/vfox-integrator/commits/v1.0.0-alpha01
