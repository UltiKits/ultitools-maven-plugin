# ultitools-maven-plugin

Maven plugin for UltiTools developers. `docs`, `check-migration` and `check-api-version` work in any Maven project that depends on `com.ultikits:UltiTools-API`: an UltiTools module, or your own Bukkit/Paper plugin that declares `depend: [UltiTools]` and calls `UltiToolsAPI.connect(this)`. `deploy`, `withdraw` and `delete-module` publish UltiTools modules to UltiCloud and apply to modules only; `install` just copies a built JAR into a plugin folder.

`docs` and `check-migration` need the documentation bundle and migration table that ship inside UltiTools-API 7.1.0 and later. With UltiTools-API 7.0.0 or earlier, `docs` writes only `VERSION` (plus the downloaded guide) and `check-migration` logs that there is no migration table and checks nothing; neither fails the build.

Since version 2.0.0, the plugin talks only to the new UltiCloud backend (`/v1` API at `https://api.ultikits.com`). It does not work with the retired panel backend that 1.0.0 used, and 1.0.0 does not work with UltiCloud; see [Upgrading from 1.x](#upgrading-from-1x).

- `ultitools:deploy` publishes the built module JAR to **UltiCloud** with a developer key.
- `ultitools:withdraw` and `ultitools:delete-module` withdraw a version or delete a module; explicit goals only, never part of a build lifecycle.
- `ultitools:install` copies the built JAR into a local test server's plugin folder (unchanged). It does nothing unless `pluginFolder` is set (`-DpluginFolder=...` or plugin configuration); `outputDirectory` and `fileName` default to the build output. Modules go to the framework's module folder, ordinary plugins to the server's `plugins/` folder.
- `ultitools:docs` copies version-matched developer documentation into the build directory (optional, since 2.1.0).
- `ultitools:check-migration` checks Java sources for removed and deprecated UltiTools APIs (optional, since 2.1.0).
- `ultitools:check-api-version` checks that the declared `api-version` is high enough for the UltiTools-API members the project uses (optional; not in 2.1.0, available from the next release).

## Extracting developer documentation with `ultitools:docs`

Add `com.ultikits:ultitools-maven-plugin` (2.1.0 or later) to your project's build plugins and run:

```bash
mvn ultitools:docs
```

The goal reads the documentation bundle in the resolved `com.ultikits:UltiTools-API` JAR and writes the framework's Maven version to `target/ultitools-docs/VERSION`. If the project also depends on `com.ultikits:ultitools-testkit` (including in test scope), its bundle is extracted under `target/ultitools-docs/testkit/`. Older JARs with no bundle (UltiTools-API before 7.1.0) are reported without failing the build.

For `formatVersion: 1`, the goal extracts only the files listed in the index. If the format is a newer integer version, the goal warns and recommends upgrading the Maven plugin, but copies all files under `META-INF/ultitools-docs/` as-is without interpreting the file list or copying directory entries. It still rejects unsafe paths and writes `VERSION` as usual. A missing, non-integer, or less-than-one `formatVersion` causes a warning and skips that bundle. The same rules apply to the framework and testkit bundles.

The goal also skips a bundle with a path that collides with the output's `VERSION`, `guide/` or `testkit/` names, uses a Windows reserved name, or conflicts with another path when compared case-insensitively. A mismatch between a bundle's declared `frameworkVersion` and its dependency's Maven base version warns without stopping extraction.

The goal owns the entire `target/ultitools-docs/` directory. It prepares the next output in a temporary directory under the build directory before replacing the old output. No `clean` is needed when switching versions: old pages, testkit files, and guides not produced by the current run are removed. If no framework JAR is resolved, the goal removes the previous output without generating a new directory. If generation or replacement fails, the goal warns instead of failing the build or publishing a partial directory.

The full English guide is downloaded from `/v<framework-version>/llms-full.txt` and copied to `target/ultitools-docs/guide/llms-full.txt`. The Maven local repository caches it at `.cache/ultitools-docs/<framework-version>/llms-full.txt`. Released versions reuse the cached guide; `-SNAPSHOT` versions refresh after 24 hours or with `-U`, falling back to the cached copy if refresh fails.

A failed download warns without failing the build. For the next 24 hours, builds skip retrying that version, log the failure only at debug level, and still use any cached guide. Use `mvn -U ultitools:docs` to retry immediately, for both releases and snapshots. A successful download clears the recorded failure. Maven offline mode (`-o`) still only uses an existing guide, without reading or updating the recorded failure.

Only `text/*` responses are accepted. Redirects and incomplete responses are not cached. A download stops after 15 seconds without receiving guide bytes or after 5 minutes total; the per-read timeout can stop a stalled download sooner. A refresh removes abandoned `guide-*.tmp` files in that version's cache directory after they are more than one hour old. In offline mode, the goal warns once per missing framework version in each Maven build.

The goal is opt-in. To run it as part of the build, add an execution with `<goal>docs</goal>` to the plugin; its default phase is `generate-resources`.

| Parameter | Property | Default | Meaning |
|---|---|---|---|
| `downloadGuide` | `ultitools.docs.downloadGuide` | `true` | Set `false` to extract only the embedded bundles, with no guide download or cache read. Maven still resolves project dependencies as usual. |
| `docsSiteUrl` | `ultitools.docs.siteUrl` | `https://dev.ultikits.com` | Base URL of the developer documentation site. |
| `skip` | `ultitools.docs.skip` | `false` | Skip extraction and guide download; leave the existing output directory untouched. |

## Checking an upgrade with `ultitools:check-migration`

This goal requires plugin version 2.1.0 or later.

After changing the framework dependency in your POM, run the check. If your POM's build plugins declare `com.ultikits:ultitools-maven-plugin` (2.1.0 or later), use the short command:

```bash
mvn ultitools:check-migration
```

Without that declaration, Maven cannot resolve the `ultitools` prefix by default. Either add `<pluginGroup>com.ultikits</pluginGroup>` to `~/.m2/settings.xml`, or use the full plugin coordinates:

```bash
mvn com.ultikits:ultitools-maven-plugin:2.1.0:check-migration
```

To include the check in your build, add an execution with `<goal>check-migration</goal>` to the plugin. Its default phase is `process-sources`. The check reads `migration/migrations.json` from the documentation bundle in the resolved `com.ultikits:UltiTools-API` JAR. It does not require `ultitools:docs` or fetch anything itself; Maven still resolves dependencies as usual. Older JARs with no migration table (UltiTools-API before 7.1.0) are reported without failing the build, and nothing is checked. An unsupported table format warns and skips the check.

The goal supports parallel builds (`mvn -T 2`). An invalid class or annotation row, including one whose `oldSimpleName` disagrees with the last segment of `oldQualifiedName`, makes the goal warn and skip the scan.

The goal scans `.java` files in the Maven project's compile and test source roots (`src/main/java` and `src/test/java` by default). Missing directories are ignored. It reads sources using `project.build.sourceEncoding`, or the platform default if unset. Malformed or unmappable bytes are replaced rather than aborting the scan. The log summarizes how many files and class or annotation rows were checked, including when there are no matching row kinds to check.

Explicit imports of old types and fully qualified references match directly. A simple class name (`OldType`) or annotation (`@OldMark`) matches when a single-type import names the old type. Without a single-type import for that name, the old package must be imported with `*` or be the file's own package. A single-type import from another package takes precedence, so changing an annotation's import to its new package works even if the simple name stays the same.

The check ignores comments, character and string literals, and text blocks. It uses source spellings and package/import declarations, not Java symbol resolution: it does not resolve local shadowing or wildcard ambiguity, translate Unicode escapes, or rewrite sources. It skips `method` and `config-key` rows.

Removed APIs fail the build; deprecated APIs only warn. Each diagnostic gives `file:line`, the replacement and a link target such as `target/ultitools-docs/migration/7.0.md#old-type`. To extract the referenced pages, run `mvn ultitools:docs -Dultitools.docs.downloadGuide=false` separately, or replace `ultitools:docs` with `com.ultikits:ultitools-maven-plugin:2.1.0:docs` if your POM does not declare the plugin.

| Parameter | Property | Default | Meaning |
|---|---|---|---|
| `skip` | `ultitools.migration.skip` | `false` | Set `true` to skip reading the table and scanning Java sources. |

## Checking `api-version` with `ultitools:check-api-version`

This goal is not in 2.1.0. It is available from the next release and needs Maven 3.1 or later.

You can compile against a newer UltiTools-API than the `api-version` you declare. An older server then loads your JAR and fails with `NoSuchMethodError` at the first call to a member it lacks. A hook that the older framework does not have is never called, without any error. This goal finds both before you publish.

```bash
mvn compile ultitools:check-api-version
```

To include the check in your build, add an execution with `<goal>check-api-version</goal>` to the plugin. Its default phase is `process-classes`.

- **UltiTools modules:** the goal reads the integer `api-version` from `plugin.yml` in the build output, after resource filtering.
- **Other plugins that depend on UltiTools:** `api-version` in your `plugin.yml` is Paper's, so set `apiVersion` to the level of the oldest UltiTools version you support, for example `-Dultitools.apiVersion=760`. UltiTools does not enforce this number for you.

A level before 7.10.0 is the version without its dots (7.9.0 is `790`). From 7.10.0 on it is `major * 10000 + minor * 100 + patch` (7.10.0 is `71000`). A number that is no version's level, such as `7100`, fails the build.

The goal resolves the UltiTools-API version that the level stands for from the project's repositories, and compares it with the version you compile against. The build fails when the older version lacks any of these:

- a method, constructor, field, enum constant or type your classes use, including members you inherit and changed parameter or return types;
- an annotation type or annotation attribute you set;
- a framework method you override;
- the implementation of a method that you leave to the framework. For example, `UltiToolsPlugin` implements `registerSelf()` since 7.3.0; a module without its own `registerSelf()` fails with `AbstractMethodError` on 7.0.0 through 7.2.0.

Each error names the member and the first place that uses it. The summary names the lowest version that has them all:

```text
[ERROR] Not in UltiTools-API 7.0.0: com.example.Api#added(): void | used by example.App.run(App.java:6)
api-version: 700 is too low: UltiTools-API 7.0.0 lacks 1 framework member(s) this project uses; see the errors above. The lowest version that has them all is 7.6.0: declare api-version: 760
```

A pass means that every member exists in that version, and that every method you leave to the framework is implemented there. It cannot tell whether the older version behaves the same, and it does not see reflection or classes from other modules that you shade into the JAR.

Code inside a `try` block that catches `NoSuchMethodError`, `NoSuchFieldError`, `NoClassDefFoundError`, `IncompatibleClassChangeError` or `LinkageError` is not reported. If you check the framework version yourself, or an overridden hook may stay unused on older servers, list the member in `ignoredMembers`:

```xml
<configuration>
  <ignoredMembers>
    <ignoredMember>com.example.Api#added</ignoredMember>
  </ignoredMembers>
</configuration>
```

When the declared level is not lower than the compiled version, nothing is downloaded. Otherwise the first run downloads the older JAR, and a failing run also downloads the versions in between until one has every member. Offline runs use the versions already in the local repository and fail if the declared one is not there.

| Parameter | Property | Default | Meaning |
|---|---|---|---|
| `apiVersion` | `ultitools.apiVersion` | from `plugin.yml` | Level to check. For plugins that are not UltiTools modules. |
| `ignoredMembers` | `ultitools.apiVersion.ignoredMembers` | none | Members to accept: `package.Type` or `package.Type#member` (all overloads). Comma-separated on the command line. |
| `skip` | `ultitools.apiVersion.skip` | `false` | Skip the check. |

## Publishing with `ultitools:deploy`

```xml
<build>
  <plugins>
    <plugin>
      <groupId>com.ultikits</groupId>
      <artifactId>ultitools-maven-plugin</artifactId>
      <version>2.1.0</version>
      <configuration>
        <!-- Required: the module identifier on UltiCloud -->
        <identifyString>my-module</identifyString>
        <!-- Optional: create a missing module / keep its name and short description in sync -->
        <name>My Module</name>
        <shortDescription>What the module does.</shortDescription>
        <!-- Optional: only for CI-less local use; ULTIKITS_TOKEN takes precedence -->
        <accessKeyFile>ultikits.key</accessKeyFile>
      </configuration>
    </plugin>
  </plugins>
</build>
```

```bash
mvn package ultitools:deploy -Dultitools.changelog="Fixes kit cooldowns."
```

| Parameter | Property | Default | Meaning |
|---|---|---|---|
| `identifyString` | | (required) | Module identifier on UltiCloud |
| `apiUrl` | `ultitools.apiUrl` | `https://api.ultikits.com` | API origin. Must be `https://`; only `http://127.0.0.1` and `http://localhost` are allowed over plain http (test stubs). Staging: `https://api-staging.ultikits.com` |
| `changelog` | `ultitools.changelog` | none (sent as `null`) | Release notes, at most 5000 characters |
| `allowSnapshot` | `ultitools.allowSnapshot` | `false` | `-SNAPSHOT` versions are refused unless this is `true`. Published versions cannot be deleted, only withdrawn |
| `accessKeyFile` | | none | File whose first line is the developer key, relative to the project directory |
| `name` | | none | Module name; used to create a missing module and synchronised to an existing one |
| `shortDescription` | | none | Short description; synchronised like `name` |
| `version` | | `${project.version}` | Version to publish (`X.Y.Z`, optional pre-release suffix) |
| `outputDirectory`, `fileName` | | `${project.build.directory}`, `${project.build.finalName}.jar` | The JAR to publish |

### Developer key

Create a developer key in the UltiCloud developer center (`https://panel.ultikits.com`). The plugin reads it from:

1. the `ULTIKITS_TOKEN` environment variable, else
2. the first line of `accessKeyFile`.

Developer keys look like `ucd_` followed by 43 characters; a CLI credential (`ucc_…`) is accepted as well. The build log only ever shows a masked form such as `ucd_AbCd••••WxYz`. Never commit the key file: add it to `.gitignore`.

Keys have a scope. An **upload** key (the default) can publish versions of modules that already exist. A **manage** key can also create modules and change their name and short description. Use an upload key in CI.

### What `deploy` does

1. Checks the configuration before any network request: identifier, key format, `https` API address, snapshot guard, changelog length, JAR present and at most 50 MiB.
2. `POST /v1/developer/modules/<identifyString>/versions` declaring the version, changelog, SHA-256 and size of the JAR.
   - Module missing and `name` configured: creates it (`POST /v1/developer/modules`, needs a manage key), then declares the version. Without `name` the build fails and says so.
   - Version already declared but not uploaded (an interrupted earlier run): fetches a new upload ticket and continues.
   - Module exists and `name`/`shortDescription` are configured: if they differ from UltiCloud, they are updated (`PATCH`, needs a manage key; with an upload key this is skipped with a warning and the upload continues).
3. `PUT` of the same JAR bytes to the upload ticket URL, without the developer key. The plugin refuses a ticket URL on a different origin from `apiUrl`. A successful upload publishes the version.

Every failure ends the build with a specific message (invalid or revoked key, not a developer, version not greater than the latest, version already published, storage quota, validation errors, upload checksum mismatch, missing integer `api-version` in `plugin.yml`, rate limit with its wait time) and the server's request id.

### Retrying an upload

A new upload ticket keeps the original declaration's SHA-256 and size. After an interrupted transfer, run `mvn ultitools:deploy` again with the exact same JAR. Even rebuilding unchanged sources can change the bytes.

If you need to change the JAR (for example, to add an integer `api-version` to the root `plugin.yml`), delete the **pending version** in the UltiCloud developer center before redeclaring it with `deploy`, or publish a higher version. For an already published version, use a higher version.

### GitHub Actions

```yaml
- name: Publish to UltiCloud
  env:
    ULTIKITS_TOKEN: ${{ secrets.ULTIKITS_TOKEN }}
    # Passed through the environment, never interpolated into the shell script.
    CHANGELOG: ${{ github.event.release.body }}
  run: mvn -B package ultitools:deploy -Dultitools.changelog="$CHANGELOG"
```

Store an **upload**-scoped developer key as the repository secret `ULTIKITS_TOKEN`, and create the module in the developer center first.

## Withdraw a version / delete a module

Two destructive goals exist for module developers. Neither is bound to a lifecycle phase, so `mvn package`, `mvn deploy` or any other phase never runs them: they run only when named on the command line, and only with an exact confirmation string.

```bash
# Withdraw one published version. Cannot be undone.
mvn ultitools:withdraw -Dultitools.withdrawVersion=1.2.3 -Dultitools.confirm=my-module@1.2.3

# Delete the module. Recoverable for 30 days.
mvn ultitools:delete-module -Dultitools.confirm=my-module
```

- **Manage-scoped key required.** Both goals need a developer key with the **manage** scope (from `ULTIKITS_TOKEN` or `accessKeyFile`, as for `deploy`). Use an **upload** key in CI: with it the server refuses both operations (`key_scope_insufficient`), so a CI job cannot withdraw or delete anything.
- **Command line only.** Both goals read `ultitools.confirm` and `ultitools.withdrawVersion` only from `-D` user properties of the run. A `<confirm>` or `<withdrawVersion>` element in the plugin's `<configuration>`, or an `ultitools.confirm` / `ultitools.withdrawVersion` entry in the POM's `<properties>`, is ignored, so no build file can confirm a withdrawal or deletion in advance. `-D` options placed in `.mvn/maven.config` or `MAVEN_OPTS` are still user properties: do not put these two values there either.
- **Confirmation.** `-Dultitools.confirm` must equal `<identifyString>@<version>` for `withdraw` and `<identifyString>` for `delete-module`, character for character (case-sensitive, no surrounding spaces). A missing or different string fails the build before any request is sent. A confirmation written for one target never matches another: a module confirmation does not confirm a version withdrawal, and the reverse.
- **Version.** `withdraw` takes the version only from `-Dultitools.withdrawVersion` (never from `${project.version}`), and only a single `X.Y.Z` version with an optional pre-release suffix; ranges and keywords are refused. The parameter has its own name on purpose: deploy's `<version>` in the plugin's shared `<configuration>` and an `ultitools.version` property in the POM (often the framework version) are both ignored by `withdraw`, so neither can stand in for the version you typed.
- **Withdrawing is permanent.** A withdrawn version is marked withdrawn, can no longer be downloaded and cannot be restored. Only published versions can be withdrawn (`version_not_published` otherwise).
- **Deleting is recoverable for 30 days.** The build log prints the restore deadline (`restorableUntil`). Restore with `ultikits modules restore <identifyString>` or in the developer center; this plugin has no restore goal. Until the deadline the identifier and name stay reserved.
- Rate limits answer with the wait time (`Retry-After`); the plugin does not retry. The module owner is emailed about every withdrawal and deletion.
- Do not add these goals to an `<executions>` block of your `pom.xml`: that would bind them to a phase again.

| Parameter | Property | Default | Meaning |
|---|---|---|---|
| `identifyString` | | (required) | Module identifier on UltiCloud |
| none (`withdraw` only) | `ultitools.withdrawVersion` | none (required) | The version to withdraw; `-D` only, see above |
| none | `ultitools.confirm` | none (required) | Exact confirmation string; `-D` only, see above |
| `apiUrl` | `ultitools.apiUrl` | `https://api.ultikits.com` | As for `deploy` |
| `accessKeyFile` | | none | As for `deploy` |

## Upgrading from 1.x

- Set the plugin `<version>` to the latest 2.x release (2.1.0 at the time of writing). The breaking change was introduced in 2.0.0: the plugin only talks to UltiCloud.
- The old access tokens no longer work. Create a developer key in the developer center and put it in `ULTIKITS_TOKEN` (or the first line of `accessKeyFile`).
- `name` and `shortDescription` are now optional. Creating a module and synchronising its name and short description need a **manage**-scoped developer key.
- When `name` or `shortDescription` is configured, every deploy sets the values on UltiCloud to the ones in `pom.xml`, overwriting edits made in the web developer center (as 1.x did). Leave both out if you do not want this.
- `-SNAPSHOT` versions are no longer published unless `-Dultitools.allowSnapshot=true` is given.
- Withdrawing a version and deleting a module are separate, explicit goals and are never part of `deploy`.

## Upgrading from 2.0.0

2.1.0 adds `docs` and `check-migration`; `deploy` is unchanged. `withdraw` and `delete-module` now read `ultitools.confirm` and `ultitools.withdrawVersion` only from `-D` on the command line. Values in the plugin `<configuration>` or in POM `<properties>` are ignored (2.0.0 accepted them), so a build that relied on them now stops before any request is sent. Pass both values with `-D` instead.

## Building this plugin

```bash
mvn -B -ntp -Dgpg.skip=true verify
```

Between releases the `master` branch carries the next version as `-SNAPSHOT`; a release commit sets the final version (`2.1.0` now). Releases are published to Maven Central through the Sonatype Central Portal (`central-publishing-maven-plugin`, server id `ultikits-sonatype`). GPG signing runs only in the `release` profile, so `mvn -P release clean deploy` needs the signing key and Central Portal credentials; ordinary builds need neither. That deploy stops at a validated, unpublished Portal deployment (`autoPublish` is `false`): the plugin JAR from that same build is smoke-tested, then the deployment is published in the Portal, so the bytes on Central are the bytes that were tested.

UltiCloud HTTP goes through Apache HttpClient 5 (`HttpURLConnection` cannot send PATCH). The tests replay the UltiCloud developer-client contract fixtures copied into `src/test/resources/ulticloud/developer-client/1.1.0/` against a local stub server; no network access is needed. Refresh the copy with `scripts/sync-contract.sh <ulticloud>/packages/contracts/generated/rest-v1/developer-client/1.1.0`. Before replacing the copy, the script verifies `MANIFEST.json` against the sibling `RELEASES.json` in the upstream export, then verifies every listed file against the manifest.
