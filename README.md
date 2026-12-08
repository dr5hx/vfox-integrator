# vfox Integrator

<https://github.com/dr5hx/vfox-integrator>

An IntelliJ Platform plugin for managing [vfox](https://vfox.dev) SDKs and selecting them in the IDE.
The vfox tool window can install versions, manage their plugins, and change global and project selections.

vfox manages dozens of toolchains (java, nodejs, python, golang, kotlin, maven, gradle, bun, rust, …)
with one command. This plugin reads what vfox has installed and surfaces it where the IDE expects
SDKs:

| Ecosystem | Where it appears |
|---|---|
| Java | Project Structure → SDKs (Java SDK), Gradle **Gradle JVM** combo |
| Kotlin | Project Structure → SDKs (Kotlin SDK) |
| Python | Project Structure → SDKs (Python SDK) |
| Go | Settings → Go → GOROOT list |
| Node.js | Settings → Languages & Frameworks → Node.js interpreter combo |
| Maven / Gradle | Maven home and Gradle distribution (opt-in) |
| Deno / Terraform | Project Deno and Terraform executable paths (opt-in) |
| Dart, Flutter, PHP, Ruby, Rust, .NET, Elixir, Erlang and selected build tools | Manual path candidates in the vfox tool window |
| Everything else | Local PATH candidates and terminal/run environments |

Coverage is driven by one catalogue ([`VfoxSdkCatalog`](src/main/kotlin/com/dr5hx/vfox/inject/VfoxSdkCatalog.kt))
that maps each vfox plugin to how far the IDE can be wired to it:

- **SDK candidate** — registered in the IDE's SDK table through a real `SdkType` (Java, Kotlin,
  Python). Which `SdkType` is chosen is a class name resolved at run time, so the integration
  degrades to nothing in a product that lacks it instead of failing to load.
- **Dedicated** — registered through the IDE's own model where that model is not an `SdkType` (Go's
  `GoSdkList`, Node's interpreter list).
- **Build tool** — writes a build-tool setting rather than joining the SDK table (Maven, Gradle,
  Terraform).
- **Project setting** — writes a tool-specific setting without registering an SDK, such as Deno's
  executable path.
- **Manual candidates** — copy a verified SDK, interpreter, launcher or toolchain path from the
  vfox tool window and choose it yourself. This does not register it or change any setting.
- **Env only** — listed in the tool window and exported into `PATH`/variables without an IDE
  settings adapter, even if some IDE products support that tool natively.

Tools outside the catalogue still get environment integration. A tool that maps onto an existing
`SdkType` can be added as a catalogue entry.

It runs in IntelliJ IDEA, WebStorm, PyCharm, GoLand, DataGrip and other IntelliJ Platform products.
Each integration runs only where its required IDE plugin is enabled: the same build loads in
WebStorm (no Java plugin) and PyCharm (no Java, no Go) without failing.

## SDK discovery and registration

Opening a project discovers installed versions in the background, with at most two read-only
`vfox info` processes at once. Projects opened within one minute share the completed inventory
if the configured executable is unchanged. Failed or empty scans are retried. **Rescan** and
installation changes in the tool window always read the installation again.

- Every installed vfox version is registered as a separate candidate (`vfox-java-21.0.2+14-librca`).
- A project declaring versions in `.vfox.toml` / `.tool-versions` / `.node-version` / `.nvmrc` /
  `.sdkmanrc` (or leaving its selection in `.vfox/sdks`) has the matching version marked in the tool
  window's list, resolved to an installed release where the declaration does not match one exactly.
- A project's `.vfox/sdks` links are listed as their own candidates, with the project-local link path
  as the home and the store it resolves to shown beside it, so both paths stay visible. A link and
  the store it points at are the same executable, so they collapse to one candidate, with project
  links listed above the machine-wide versions — what a project selects outranks the global store.
- Registration is idempotent — repeated scans never duplicate entries.
- Choosing an SDK stays a user action; the Gradle JVM resolver only *resolves* the name it is asked
  about and never writes the project's Gradle JVM setting.
- The scan result reaches the tool window whichever side of it finishes first: the start-up scan runs
  in the background while the window is being built, so a window built second subscribes to
  `VfoxService.SCAN_COMPLETED` and refreshes itself rather than showing "not scanned yet" until the
  user rescans by hand.

Build-tool and path-specific integrations (Gradle JVM, Gradle distribution, Maven home, Deno,
Terraform, Run configurations) are **off by default**. Terminal environment injection and applying a
project's declared SDK defaults are on by default. **Settings → Tools → vfox SDKs** shows these two
common switches and the active vfox path. **Advanced settings** is collapsed by default. Inside,
**Project integrations** groups options by tool, **SDK registration** controls SDK candidates, and
**Paths and diagnostics** groups the custom executable, notifications, and logs. Only enabled IDE
plugins' options appear under Project integrations.

## Install

Download `vfox-integrator-<version>-signed.zip` from the
[latest release](https://github.com/dr5hx/vfox-integrator/releases/latest) and use
**Settings → Plugins → ⚙ → Install Plugin from Disk**. The archive is signed with the author's key,
which is what the JetBrains Marketplace checks before re-signing a plugin with its own certificate.

## Requirements

- An IntelliJ Platform IDE, build 262 or newer.
- A vfox installation. It does not have to be on the IDE's `PATH` — if the IDE was launched from a
  desktop shortcut it usually will not be, so point the plugin at the executable under
  Settings → Tools → vfox SDKs → Advanced settings (or leave it blank and let auto-detection look on `PATH`, then in
  the conventional install locations). The vfox *home* needs no setting: it is found from
  `VFOX_HOME`, `~/.vfox` or `~/.version-fox`.

The plugin can discover SDKs directly from disk. With the vfox CLI it also reads each version’s home
and environment via `vfox info <sdk>@<version> --json`. Installing, uninstalling, and changing active
versions require the executable. These management actions have been tested with vfox 1.1.0.

## Usage

1. **Settings → Tools → vfox SDKs** — check the vfox path and common options. Expand **Advanced
   settings** to set a custom executable, choose SDK registration, or enable more integrations.
2. In the **vfox** tool window, expand an SDK or type a version to find it. A globe beside the version
   means it is active globally. A plain folder means it is active in this project. A globe sharing the
   folder’s outline means the same version is active in both scopes. Where vfox labels a release —
   **LTS**, **stable**, **JavaFX** and the like — the label follows the version number. Hover over a
   version to read its full version label, scope and home path. Narrow tool windows place the list
   above details; wide ones place them side by side. The two layouts remember their divider sizes
   independently.
   **Project declaration** identifies a match from a parent project, a version range, a legacy file or a link.
   **Global declaration** marks the installed match for a global prefix such as `22`.
   A Java version also names its vendor there — `Temurin`, `Zulu`, `Liberica`, `Corretto` and the like,
   taken from the release name — so the builds of one Java version stay apart. A name with no
   distribution suffix is the OpenJDK build.
3. Right-click a version, or select it with the keyboard and press **Shift+F10**. **Use in this project**
   and **Use globally** act on that version. An active scope offers **Clear** in the same place. The menu
   also lets you copy its path or uninstall that version. Version details group the same controls
   next to the current **Project** and **Global** declarations. Clearing a project selection restores
   the applicable fallback, including the global version.
   Select an SDK family to see its project and global selections. Click a version there to jump to it,
   or right-click the family to install another version of that SDK.
4. Open **More actions → Manage vfox plugins…** to add, refresh or remove an SDK manager. The one list holds every
   plugin you can manage: installed ones come first with a check mark, the release installed here and the
   registry's version when it is genuinely newer. The catalog entries below show the versions your
   registry advertises. Type in the field to narrow the list, then select a row and press
   **Add Plugin** to install one, or right-click a row (or press **Shift+F10**) for that row's actions —
   **Update plugin** and **Remove plugin** on an installed manager, **Install plugin** on anything else.
   Removal shows the affected versions for confirmation. Refreshing re-reads the plugin definition and
   keeps the SDK versions it already manages — you can also right-click an SDK family and choose
   **Update vfox plugin**.
   Click **+** to open **Install SDK version…** and download a version for an installed plugin. For Java, choose the
   JDK distribution before selecting a release. The list shows support notes such as LTS and lets you
   filter to LTS releases when available. To install a version missing from the list, select **Enter
   manually** and type it for the chosen distribution. The plugin selectors show the installed plugin
   version, and the add list shows versions from your configured vfox registry.
5. Management actions use the configured vfox executable and refresh open tool windows on completion.
   The refresh icon rescans manually. **More actions** also contains **Register SDKs in IDE**,
   **Scan details** and **Open log**.

Automatic scan notifications can include a per-SDK count (for example `java (5), nodejs (6),
python (1)`). A manual rescan updates the open tool window directly. Both notifications and logging
are configurable in settings.

The tool window and settings page are the only UI; the plugin adds no editor actions.

Every user-visible string comes from `messages/VfoxBundle.properties`, so the plugin follows the
IDE's own language. A language pack translates the *platform's* bundles by shipping files under their
paths; it cannot reach into a third-party plugin, so a string compiled into the plugin's code stays
English whatever language the IDE runs in. A bundle can be translated, because the platform looks for
`VfoxBundle_<locale>.properties` beside the default one — `VfoxBundle_zh_CN.properties` is included,
and `VfoxBundleTest` fails if it ever misses a key or stops decoding as UTF-8.

## Detection feedback

Two things tell you what the plugin saw, and both are on by default:

| Mechanism | What it shows | Where |
|---|---|---|
| Notification | Automatic scan results with a per-SDK count | IDE notification group `vfox` |
| Log file | Scan results, user operation outcomes and related vfox command output | `<IDE log dir>/vfox-integrator.log` |

The log is separate from `idea.log` on purpose — it is small, it is never rotated mid-diagnosis, and
it holds only this plugin's diagnostics and related vfox output. Its
path is shown on the settings page and *Open Log* in the tool window opens it in an editor.

It records enough to reproduce a problem without re-running anything by hand:

```
scan: 5 SDK(s), 14 version(s), home=C:/Users/me/.version-fox, sdkRoot=...
  java       21.0.2+13-tem  active  .../java-21.0.2+13-tem  vendor=Temurin  note=LTS  vars=JAVA_HOME
[action=18c84082fd2a-4] op: manage plugins  started
[action=18c84082fd2a-5 parent=18c84082fd2a-4] op: update-plugin java  started
[action=18c84082fd2a-5] cmd: vfox update java  in C:/Users/me/.version-fox
[action=18c84082fd2a-5] cmd: vfox update java -> exit 0 in 412ms  Update java plugin successfully! version: 0.6.6
[action=18c84082fd2a-5 parent=18c84082fd2a-4] op: update-plugin java  succeeded in 480ms
[action=18c84082fd2a-4] op: manage plugins  succeeded in 2650ms  update-plugin java
```

The action executor records the elapsed time and outcome of an operation. The action ID follows its
CLI calls and diagnostics across background threads. A nested operation also records its parent ID.
Look for `startup inventory`, `startup SDK registration`, or `refresh inventory` to distinguish
startup work from explicit scans. A cache hit is logged as `skipped` and runs no info commands. Each CLI call is
recorded at launch and again with its exit status, duration and a short output summary, or with an
error if it could not complete.

Both are best-effort: a missing notification group or a read-only log directory is logged at debug
level and otherwise ignored, so neither can break a scan.

## How it finds things

- **vfox home** follows `VFOX_HOME` for shared plugins and installations. The per-user configuration
  lives in `~/.version-fox` when it exists, otherwise `~/.vfox`. It is also the default shared home.
- **vfox executable:** a path set in settings, else `PATH`, else the conventional install locations
  (`~/.vfox/bin`, scoop's shims).
- **SDK storage** defaults to `<home>/cache`. A per-user `config.yaml` can override `storage.sdkPath`
  from the shared configuration. The `sdks` directory in the per-user home holds links to globally active versions.
- **Versions** come from the `v-<version>` directories under `<storage>/<sdk>/` and are listed
  newest first. The scanner also checks `<storage>/cache/<sdk>/` for older layouts.
- **Version details** come from `vfox info <sdk>@<version> --json`. Scope labels use the persisted
  selection in the appropriate user or project directory. An existing `.vfox.toml` takes precedence
  over `vfox.toml` and `.tool-versions`, including when its tools table is empty.

## What a project asks for

A project's own version files are the authority, read upwards from the project directory:
`.vfox.toml` or `vfox.toml` (`[tools]`), `.tool-versions`, and the legacy `.node-version`, `.nvmrc` and `.sdkmanrc` files.
Runtime integrations query the CLI when the project files declare nothing, then fall back to the
project's `.vfox/sdks` links if the CLI has no answer. The tool window marks versions selected by
the project files, or by its links when the files have no declarations. This lets the browser
distinguish project selections from global versions inherited through the CLI.

A declared version is not always installed exactly (`java = "11"` on a machine holding
`11.0.16+8-librca`). Each requirement is resolved against what is installed, most exact first: the
exact version, then a segment prefix (`11` → `11.0.16+8-librca`), then the nearest release on the
same `major.minor` line (`3.9.15` → `3.9.16`). Project declarations take precedence over older
links when the selected version changes.

### The project's own `.vfox/sdks` links

When a project selects a version with `vfox use`, vfox records it as a directory link at
`<project>/.vfox/sdks/<sdk>`, pointing into the machine-wide store. The plugin lists that link as a
candidate **in its own right**, with the link path as the SDK home and the store it resolves to
shown alongside it in the version details. This matters because the link is the path
the project — and the IDE's own configuration for it, such as the Node.js interpreter — actually
uses: WebStorm records `$PROJECT_DIR$/.vfox/sdks/nodejs/node`, not the store path.

A link and the store directory it points at are the **same executable** under two names, and the
IDE's SDK tables compare paths literally — so the plugin reduces candidates to one entry per real
executable. The link survives (the path the project actually uses) and the store path stays visible
in the version details. Without this the IDE would list the same Node twice. Project links then
rank **first**: what a project selected sits above the machine-wide store, and the ordering is
stable, so the newest-first version order is kept inside each group.

### What a project declares

By default, the plugin sets the project's IDE SDKs to the versions it declares in vfox when you
open it, rescan, or select a version for the project in the tool window. Turn off **Use the SDK
versions declared by each project** under **Settings → Tools → vfox SDKs** to keep SDKs selectable
without changing the project's settings.

| What the project declares | What is set |
|---|---|
| `java`, `python` or `kotlin` | **Project Structure → Project → SDK**, where supported by the IDE |
| `nodejs` | the project's **Node.js interpreter** |
| `golang` | the project's **Go SDK** |

Only versions selected for the project are considered, not inherited vfox global versions.
The Project SDK has one slot, so the plugin picks the first declared version it can find in the
IDE's SDK table, in the order Java, Python, Kotlin. Node.js and Go are set independently in their
own project settings. Go prefers the project’s `.vfox/sdks/golang` link when it points to the selected version.
If nothing matches or the correct SDK is already selected, nothing is changed.

Project SDKs and build-tool settings share one refresh step. Integrations requiring an IDE plugin
load only through that plugin's optional descriptor. A missing adapter, disabled setting or
unresolved installation leaves the IDE setting unchanged and does not affect terminal injection.
Use **Open log** to see each attempted IDE update separately from the vfox selection.

### Manual path candidates

Select an installed version and choose **Show manual candidates…** in its details or right-click
menu. The chooser explains where a path can be used, lists the candidate types, and shows the full
path only for the current choice. It copies only the one you select. It does
not add an entry to the IDE's native SDK list, install an IDE plugin, change a vfox declaration,
or choose a project version. Discovery runs only on demand and does not run any executable.

- Dart, Flutter, PHP, Ruby, Rust, .NET, Elixir and Erlang show paths appropriate to their native
  settings when the installation layout can be recognized.
- Clang, GCC ARM, MinGW-w64, CMake, Make, Ninja, Scala, Groovy, Grails, TinyGo and Tomcat show
  paths for manual use. They do not replace imported builds, profiles, toolchains or server setups.
- Other tools without a settings adapter show local PATH directories; no IDE SDK is implied.

A candidate must exist inside the selected vfox installation. The copy action checks it again if
files have moved or the version has been removed. The log records the operation, not the path.

### Maven and Gradle distributions

Under **Settings → Tools → vfox SDKs → Advanced settings → Project integrations**, enable
**Maven → Installation** or **Gradle → Distribution**. Activate the desired installed version
**for the project** in the vfox tool window. If already declared, use **Rescan** or reopen the
project. These settings are independent of the common project SDK switch and **Gradle → JDK**.

| Project declaration | IDE setting updated |
|---|---|
| `maven` | **Build Tools → Maven → Maven home path** |
| `gradle` | **Build Tools → Gradle → Distribution** for the Gradle build linked at the IDE project root |

The integration requires the corresponding IDE plugin and a matching local vfox installation.
Maven and Gradle use their `.vfox/sdks` link when it points to the selected version.
Without a matching link, the IDE uses the selected version’s installation directory.
It keeps Maven and Gradle Wrapper settings and does not modify Wrapper files or the Gradle JVM.
It skips an unlinked Gradle build; link the build and rescan. Turning off an integration or
clearing a project selection stops future writes without reverting the previous IDE setting.

### Deno and Terraform executable paths

Under **Settings → Tools → vfox SDKs → Advanced settings → Project integrations**, enable
**Deno → Executable** or **Terraform → Executable**. Activate an installed version **for the project**,
or rescan or reopen a project that already declares it. Both options are off by default.
The IDE uses the executable under the project’s `.vfox/sdks` link when it points to the selected version.

- **Deno** requires the JetBrains [Deno plugin](https://plugins.jetbrains.com/plugin/14382-deno).
  Only its project executable path changes. A project that disabled Deno stays disabled, and the
  selected JavaScript runtime stays unchanged. Restart a running Deno language service if it still
  uses the previous executable.
- **Terraform** requires JetBrains [Terraform and HCL](https://plugins.jetbrains.com/plugin/7808-terraform-and-hcl).
  Only **Tools → Terraform Tools → Terraform executable path** changes. Remote paths, OpenTofu,
  Terragrunt, Terraform files, and `required_version` are left alone. Choose a compatible version;
  Terraform still enforces its own version constraint.

No tool is started when its path is written. An absent IDE plugin leaves the project setting in
place and does not disable vfox's terminal environment integration.

### Set the project's Maven Wrapper version

[Apache Maven Wrapper](https://maven.apache.org/wrapper/) pins Maven independently of the IDE's
Maven home. In a project with `.mvn/wrapper/maven-wrapper.properties` at its root, right-click an
installed Maven release and choose **Set project Maven Wrapper to …**. Review the old and new
versions before confirming. If the action is missing after adding a wrapper, use **Rescan**.

This changes only the existing `distributionUrl` for a recognized HTTPS Apache Maven layout.
It keeps the mirror and archive type. An existing distribution SHA-256, custom URL, unsaved edit
or changed file is left untouched. No wrapper files are created, and Maven is not downloaded or run.
The next `mvnw` use, including in CI, follows the new pin. Normal opening, rescan, and vfox version
activation still leave both wrappers unchanged.

The tool window shows both the declared version and the matching installation
(`java@11 -> 11.0.16+8-librca`). If nothing matches, no project setting is changed.

## Building

```shell
./gradlew build          # compile, test, package
./gradlew test           # unit tests
./gradlew runIde         # launch a sandbox IDE with the plugin installed
./gradlew verifyPlugin   # check compatibility against the configured IDEs
```

Running `runIde` leaves a sandbox IDE that keeps its plugin jars memory-mapped, so a later
`prepareSandbox*` copy fails on Windows with *"The requested operation cannot be performed on a file
with a user-mapped section open"* — which reads like a corrupt Gradle cache but is only the leftover
process. Each `prepareSandbox*` task therefore depends on a `killLeftoverSandbox*` task that stops any
IDE still running out of this project's sandbox first, found through the `.pid` file the IDE writes
under `system*/` (matching `idea.plugins.path` out of the command line does not work on Windows,
where the JDK returns an empty command line for nearly every process). Nothing outside this project's
sandbox is touched, so an unrelated IDE the user has open is never affected.

The project compiles against IntelliJ IDEA Ultimate for the bundled Java and JavaScript APIs.
Go, Deno, and Terraform and HCL are pinned Marketplace dependencies for compilation and tests;
the vfox plugin does not bundle them. Python SDK support is detected at runtime.

## Publishing to JetBrains Marketplace

Two things are needed beyond the source: a **signing key pair**, which identifies the plugin author,
and a **Marketplace token**, which authorizes the upload. Neither belongs in this repository.

### Prepare once: the signing key pair

```powershell
pwsh -File scripts/generate-signing-key.ps1
```

It writes `chain.crt`, `private.pem` and `password.txt` to `~/.vfox-integrator-signing` (outside the
working tree; `.gitignore` also blocks `*.pem`/`*.crt` as a backstop). **Keep the key**: it is the
author's identity — a future release signed with a different key does not chain to this one, so
losing it means starting the trust chain over. `-OpenSslPath` overrides openssl detection when
nothing puts it on `PATH` (Git for Windows ships one, and the script finds it via `git --exec-path`).

### Prepare once: the Marketplace account and first upload

The **first version of a plugin must be uploaded by hand** — JetBrains does not accept it through
the Gradle task. In the browser:

1. Sign in at <https://plugins.jetbrains.com> with a JetBrains Account (create one if needed).
2. **Add new plugin**, and give it the id `com.dr5hx.vfox.integrator` — it must match `plugin.xml`
   exactly, because the id is what later uploads are matched against.
3. Add a **license** (already in the repository as [LICENSE](LICENSE), MIT) and the vendor details.
4. Upload `build/distributions/vfox-integrator-<version>-signed.zip` (see below for building it
   signed). Verify that the *uploaded* archive is the signed one.

After that first upload, later versions go through Gradle. The plugin's own first upload used
`vfox-integrator-1.0.0-alpha01-signed.zip`; every later one has gone through `publish.ps1`.

### Each release

```powershell
# 1. Bump `version` in gradle.properties and add a CHANGELOG.md entry — the Marketplace rejects a
#    version it has already seen, and the changelog entry becomes the release's change notes.
# 2. Publish. PUBLISH_TOKEN is prompted for if it is not already in the environment.
pwsh -File scripts/publish.ps1                    # channel: default (Stable), what users see
pwsh -File scripts/publish.ps1 -Channel alpha     # a pre-release on its own channel
pwsh -File scripts/publish.ps1 -DryRun            # build and sign, upload nothing
```

The channel must match the one chosen on the plugin's Marketplace page. It defaults to `default` —
the Stable channel every user sees — so the plugin stays installable by anyone; an `alpha` version
number does not by itself require a custom channel. A non-default channel is a *separate
repository*: an `alpha` upload reaches only users who added
`https://plugins.jetbrains.com/plugins/alpha/list`, and because a custom repository takes precedence
over the default one, those users stop receiving stable updates while subscribed. The channel comes
from `-Channel` / the `vfoxPublishChannel` Gradle property.

The underlying Gradle tasks, if you prefer to drive them yourself:

| Task | What it does |
|---|---|
| `buildPlugin` | packages the distribution (unsigned) |
| `signPlugin` | signs it, producing `*-signed.zip`; runs automatically before `publishPlugin` |
| `verifyPluginSignature` | checks a signature against the certificate chain |
| `publishPlugin` | uploads to the Marketplace (`patchChangelog` first) |

Secrets reach the tasks through the environment — `CERTIFICATE_CHAIN`, `PRIVATE_KEY`,
`PRIVATE_KEY_PASSWORD`, `PUBLISH_TOKEN` — which is also what a CI job supplies from its own secret
store. No key material is ever written into a file inside the repository.

## Project layout

```
src/main/kotlin/com/dr5hx/vfox/
├── model/          Plain data: SDK, version, scan result
├── core/           vfox discovery: home locator, CLI runner, scanner, project resolver, JSON
├── inject/         SDK registration: the catalogue, the generic SdkType injector, the candidate
│                   reduction, the project-initializer extension point, Go/Node adapters
├── buildtools/     Terminal / Maven home / Gradle JVM and distribution / Run configurations
├── settings/       Persistent settings and their settings page
├── ui/             The vfox tool window
├── VfoxBundle.kt   The localized message accessor for every user-visible string
└── VfoxStartupActivity.kt
src/main/resources/META-INF/
├── plugin.xml          Core plugin descriptor
├── pluginIcon.svg      Plugin logo, light themes
├── pluginIcon_dark.svg ... dark themes
├── vfox-java.xml       Merged only where the Java plugin is present (Run/Debug env hook)
├── vfox-node.xml       ... JavaScript plugin (Node interpreter injector, project Node default)
├── vfox-go.xml         ... Go plugin (Go SDK injector, project Go SDK)
├── vfox-terminal.xml   ... Terminal plugin
├── vfox-gradle.xml     ... Gradle plugin
└── vfox-maven.xml      ... Maven plugin
src/main/resources/messages/
├── VfoxBundle.properties        English (the default)
└── VfoxBundle_zh_CN.properties  Chinese; chosen by the IDE's own language setting
scripts/
├── generate-signing-key.ps1   Creates the Marketplace signing key pair (outside the repo)
└── publish.ps1                Signs and uploads to the Marketplace
```

The per-product config files are what make the plugin cross-product: a file that is never merged
means its classes are never loaded, so a reference to a bundled plugin that a product lacks (the
Java plugin in WebStorm, for instance) can never cause a `NoClassDefFoundError`.

Java, Kotlin and Python do **not** need such a file: their integration is the generic
`SdkTypeInjector`, which finds its `SdkType` by class name at run time and quietly registers nothing
where the class is absent. Only integrations that reference a bundled plugin's API directly — Go's
`GoSdkList`, Node's `NodeJsLocalInterpreterManager` / `NodeJsInterpreterManager`, the Run/Debug
extension — live in a per-product file.

An integration that has to act on the **project** once SDKs are registered (not just offer them) is
contributed through the `com.dr5hx.vfox.projectInitializer` extension point, which
`VfoxStartupActivity` runs after registration. That ordering is the point: pointing a project's
Node.js interpreter at the version it declares depends on the interpreter having been registered
first, so it cannot be a start-up activity of its own without racing the scan.

## Notes on internal APIs

Several integrations use APIs that carry no compatibility guarantee — `GradleJvmResolver` is
`@ApiStatus.Experimental`, and `MavenProjectsManager` / `NodeJsLocalInterpreterManager` / `GoSdkList`
/ `PythonSdkType` are bundled-plugin internals. Each is isolated behind an interface, guarded by a
settings toggle, and wrapped so a failure is logged and skipped rather than allowed to break the scan
or the IDE. `./gradlew verifyPlugin` reports any that drift.
