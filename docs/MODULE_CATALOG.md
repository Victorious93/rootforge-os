# Offline module catalog and dependency planning

Part of [#123](https://github.com/Victorious93/rootforge-os/issues/123).
RootForge already manages local installed-module inventory in Android's **Modules → This phone** tab;
the existing **Repositories** tab is browser links only. This first catalog slice adds an offline
CLI reader and dependency planner. It does not replace Android's module inventory or change
its current installation and confirmation gates.

## Usage

From a RootForge checkout:

```sh
export PYTHONPATH="$PWD/config/includes.chroot/usr/local/lib"
python3 -m rootforge.core.cli module catalog /path/to/modules.json
python3 -m rootforge.core.cli module catalog /path/to/modules.json --search utility
python3 -m rootforge.core.cli module plan /path/to/modules.json example_id \
  --manager magisk --api 34 --abi arm64-v8a --device 'exact model id' --manager-version 27000
```

Supply a local, previously obtained `modules.json`; RootForge does not fetch URLs or refresh
a snapshot in this slice. Use the actual target's manager version code/API/model/ABI instead of the
example values. Both commands emit JSON. Exit status 0 means the read completed or the metadata
closure resolved, 1 means the file/schema/arguments failed validation (argparse itself uses 2),
and 3 means a plan was blocked by absent, ambiguous, cyclic or incompatible dependencies.
Existing CLI module audit logging remains in place.

## Inspecting a module ZIP

```sh
python3 -m rootforge.core.cli module inspect /path/to/module.zip
python3 -m rootforge.core.cli module inspect /path/to/module.zip \
  --sha256 <expected 64-hex digest> --catalog /path/to/modules.json
```

`module inspect` reads one local ZIP and prints a JSON report. It never extracts the archive to
disk and never runs anything in it. Exit status 0 means no blockers, 3 means at least one
blocker, 1 means the file is not a bounded, intact ZIP (or the arguments or catalog are bad).

Checked (any of these is a **blocker**):

- Entry names: absolute paths, drive letters, backslashes, `..`, `.` or empty path parts,
  control characters, names over 1,024 characters, and two entries with the same name.
- Entry types: symlinks and other special files (Unix mode bits), encrypted entries, and any
  compression other than stored or deflate.
- `module.prop`: must be at the archive root (a nested copy is reported, the common
  "zipped the folder" mistake), UTF-8, at most 64 KiB, `key=value` lines, no key set twice,
  no control characters in values, an `id` that passes RootForge's module-ID rule and a
  whole-number `versionCode`.
- `--sha256`: the archive's SHA-256 must equal it.
- `--catalog`: the snapshot must hold a valid entry for `module.prop`'s `id`, and its current
  `versionCode` must match (a different `version` text is a warning).

Warnings: names that differ only by letter case, set-user-ID / set-group-ID bits, CR line
endings in `module.prop` or any `.sh`, missing `name` / `version` / `author` / `description`,
and an `updateJson` that is not `https://`.

Hard limits (exit 1): 512 MiB archive, 10,000 entries, 1 GiB uncompressed in total. Every
entry is decompressed once in memory with a running byte budget, so a CRC or size that does
not match the data fails the whole read. The report lists the scripts a root manager would run
as root (`update-binary`, `customize.sh`, `post-fs-data.sh`, `post-mount.sh`, `service.sh`,
`boot-completed.sh`, `action.sh`, `uninstall.sh`) and what else changes the system
(`system.prop`, `sepolicy.rule`, `system/` and other partition overlays, `zygisk/`, `webroot/`).

`install_authorized` is always false. A clean report is not a security review of the scripts:
it says the archive is well-formed, matches what you expected and what it would run, not that
what it runs is safe.

`module lint` on a ZIP runs `module inspect` first and unzips only when it reports no
blockers; otherwise lint fails with the blockers and does not lint the contents.

## The same check in the apps

The Android app and the desktop app run the same zip rules (`:core`
`ai.rootforge.os.module.ModuleArchiveCheck`, a Kotlin port of `core/module_archive.py`) before every
module install: USB target from the phone, this phone through `su`, and USB target from the desktop.
A zip with any blocker is refused before the `INSTALL MODULE` dialog and before anything is copied or
pushed. The dialog and the dry run show the SHA-256, the scripts that will run as root, what else the
module changes and any warnings. The This phone tab also shows a **Zip check** line as soon as a zip
is picked. Differences from the CLI: ZIP64 and multi-disk archives are refused, and entry names
without the UTF-8 flag are read as ISO-8859-1 rather than CP437.

## Refreshing a repository listing

```sh
python3 -m rootforge.core.cli module refresh https://example.org/json/modules.json
```

`module refresh` downloads a repository's `modules.json` and keeps it only when it is a valid
listing. A listing changes over time, so it cannot carry a fixed checksum like a module ZIP. The
checks are: a plain `https://` address (no credentials or fragment) with redirects allowed only to
https, the 4 MiB catalog size limit, and the full `module catalog` parser. A valid listing replaces
`$ROOTFORGE_HOME/module-repos/<repository id>.json` (or `--dir DIR`) atomically, and
`<repository id>.source.json` records the address, the snapshot's SHA-256, its size and when it
was fetched. A failed refresh leaves the kept copy untouched. A repository id stays bound to the
first address it was refreshed from: another address claiming the same id is refused, so a mirror
cannot quietly replace a listing. Pass the kept file to `module catalog`, `plan` or `fetch`.

Exit status 0 means the listing was kept (the report says whether it `changed`), 1 means it was not.
Checked live on 2026-12-24 against the Magisk-Modules-Alt-Repo listing on
`raw.githubusercontent.com`: 111 modules parsed, 6 rejected (the same counts as the earlier fixture);
a second refresh reported `changed: false`; a non-JSON file was refused and the kept copy stayed.

## Downloading a module into the offline cache

```sh
python3 -m rootforge.core.cli module fetch /path/to/modules.json example_id --sha256 <64-hex digest>
```

`module fetch` downloads the catalog's current release of one module and keeps it only when
it matches. Repositories publish no artifact checksum, so `--sha256` is **required** (owner's
decision, 2026-12-24): get the digest from the module's author or a copy you already trust.
RootForge never trusts a digest it worked out by itself.

Steps: the `zipUrl` from the snapshot (https only, as the catalog reader already requires) is
streamed into a private `0600` temp file in the cache, with redirects allowed only to https and a
512 MiB cap; its SHA-256 must equal `--sha256`; then the file goes through `module inspect` with
the same digest and the snapshot. Only a matching file with no blockers is renamed to
`$ROOTFORGE_HOME/module-cache/<id>/<versionCode>-<sha256>.zip` (or `--cache DIR`). Any
failure deletes the temp file, so the cache only ever holds checked files. A cached copy that
still passes inspect is reused without the network.

Exit status 0 means the file is in the cache, 3 means inspect found blockers (not kept), 1 means
the digest was missing or wrong, the download failed or the file is not an intact ZIP. The JSON
report is `module inspect`'s plus `path`, `url`, `cached` and `downloaded_bytes`.
`install_authorized` is always false: nothing is extracted, run or installed.

Not yet: conflict planning and installed-state
reconciliation. Not run against a real module host from the authoring session (the host is denied
by its network); the real HTTPS path was exercised once against `raw.githubusercontent.com`.

## Supported metadata

An MRepo-style v1 snapshot with repository `id`, `name`, `metadata.version = 1`, and `modules[]`;
each usable module has `id`, `name`, `version`, `versionCode` and a matching artifact in
`versions[]` with an HTTPS `zipUrl`. Older versions are not substituted for the advertised
current version. A module whose ID does not match RootForge's existing module-ID rule
(additionally capped at 128 characters here) is rejected; rejected entries are visible by index
and reason. Duplicate valid module IDs or duplicate JSON keys reject the whole snapshot.
Missing or inconsistent release metadata does not become an installable package.

The plan uses declared `require` dependencies, `minApi` / `maxApi`, manager-specific
`min` / `max` version constraints, `arch` and `devices`. Top-level `require`,
`arch` and `devices` take precedence over manager-specific fields, including an
explicit empty list. The declared dependency closure is ordered dependencies-first
and deliberately includes dependencies regardless of whether they are already installed.
A missing target value blocks when the metadata declares a corresponding constraint.
Only Magisk, KernelSU and APatch can be selected; this is an input selection, not device detection.

Safety and scope:

- Local regular files, bounded to 4 MiB, 4,096 entries, 128 releases per entry and
  bounded dependency lists; no network, subprocesses, device writes or archive extraction.
- The snapshot's SHA-256 identifies its contents. It is **not** an artifact checksum,
  signature, source authenticity, freshness proof or an endorsement of a module.
- Untrusted repository `verified` flags are not interpreted as trust.
- `install_authorized` is always false, even for a successful plan. A plan checks only
  supported declared constraints; missing/unsupported metadata does not establish compatibility.
  No implicit download, execution, reboot, conflict analysis or installed-state reconciliation.
- Other repository formats and manager namespaces (including KernelSU Next) are not supported yet.

## Provenance and validation

Original RootForge Python implementation; no MMRL source, dependencies or module binaries were copied.
Format reference: [MMRL-Util documentation](https://mmrl.dev/guide/mmrl-util/),
[declared dependency/manager metadata](https://mmrl.dev/guide/mmrl-util/repo-json), and
[Magisk-Modules-Alt-Repo v1 index](https://github.com/Magisk-Modules-Alt-Repo/json-v2/blob/main/json/modules.json).
The observed index was fetched as a source fixture (not committed); its Git blob SHA was
`9923c0be194b717bc2ac4ff3fe9c25b56c267b1e` and its full
UTF-8 snapshot SHA-256 was
`6d35cb9466faf4ee63ef15b4b17a397016a449be509ee4e930230c2d6207e654`.
111/117 module entries were parsed. Six were rejected (one existing ID rule, five absent
matching current releases); one real dependency closure was blocked due to a rejected
dependency. No actual module was downloaded or run.

Focused tests:

```sh
PYTHONPATH=config/includes.chroot/usr/local/lib python3 -m unittest discover -s tests -p 'test_module_catalog.py' -v
```

The entire shell/Python suite and lint must still be run in a complete checkout/CI.
No physical Android test or Android app build is claimed for this CLI-only slice.

## Listings and downloads in the apps

The Modules screen's Repositories tab (Android app and desktop app) has a **Module listing** card
backed by `:core` `ai.rootforge.os.module.ModuleListingStore`, a Kotlin port of `module refresh` and
`module fetch`. Refresh is https only, 4 MiB at most, parsed with the same entry rules as
`parse_snapshot` (a real Alt-Repo listing gave the same 111 usable and 6 rejected entries as the CLI on
2026-12-25), and kept as `<id>.json` plus `<id>.source.json` in `module-repos/` in the app's private
files (`~/.rootforge/module-repos/` on the desktop). The same repository id from another address is
refused; a failed refresh keeps the old copy. A download needs the user's SHA-256, is capped at
512 MiB, must pass `ModuleArchiveCheck`, and its `module.prop` id and `versionCode` must match the
listing; then it is moved into the library as `<id>-<versionCode>.zip`. Differences from the CLI:
a download goes to the library rather than the offline cache, redirects are followed by the platform
HTTP client and refused if they end on a non-https address, and a JSON object with a repeated key keeps
the last value instead of being refused.

## Installed modules against the listings

On the Android app's This phone tab, **List installed modules** is compared with every kept listing by
`:core` `ModuleUpdates.compare`: same module id, then the installed `module.prop` `versionCode` against
the listing's current release. States: update listed, same as listing, newer than listing, listings
differ (two kept listings advertise different versionCodes), versionCode unreadable, not in a kept
listing. Read-only and a hint only: an id match does not prove it is the same module, and nothing is
downloaded or installed from this view. The desktop app has no installed-module list, so it has no
comparison.

## File clashes before an install

Before the `INSTALL MODULE` confirmation on the Android app's This phone tab, and before a USB-target
install from the phone app or the desktop app (through `adb shell su -c`), `:core`
`ModuleClash.FILES_SCRIPT` lists every non-directory under each installed module's `system/` in
`/data/adb/modules` and `/data/adb/modules_update` (through `su`, read-only; modules marked for
removal are skipped) and `ModuleClash.find` compares it
with the zip's entries. A clash is the same path in both, a file inside a folder the other module
claims with `.replace`, or two `.replace` folders that overlap. The installed module with the zip's own
id is the one being updated and is skipped. Clashes are warnings in the dialog and the log; they do not
block the install. A listing that does not exit 0 is reported as not checked. A module installed since the last boot
is read from `/data/adb/modules_update` and replaces its old copy in `/data/adb/modules` for the
comparison, because that is what the next boot mounts. Not covered: the This
phone dry run (it does not call `su`), files outside `system/`, and what a module's scripts change at
boot.

## Remaining #123 work

1. Finish pinned upstream source/license review before importing any code.
2. ~~Repository refresh and atomic offline cache~~: done (`module refresh`, `module fetch`, 2026-12-24). A listing is https plus a full parse, not signed; no repository config file yet.
3. ~~Archive inspection~~ and digest check of a local file: done (`module inspect`, 2026-12-24). ~~Verified downloads~~ into an offline cache: done (`module fetch`, checksum required, 2026-12-24). ~~Installed-state comparison with kept listings~~: done on the Android This phone tab (2026-12-25). ~~File-clash warning before an install on this phone~~: done (2026-12-25). ~~Clash check for USB-target installs~~: done (2026-12-25).
4. ~~Zip check in the shared Kotlin core and the install paths~~: done (2026-12-24). ~~Listing refresh, search and checksum-required download in the apps~~: done (2026-12-25).
5. Add typed capability/plan operations to RootForge's existing paired bridge, DCA,
   VictorSuite and VictorLinux; keep all actual device changes bound to explicit local approval.
6. Verify on physical devices and only then enable additional lifecycle operations. The owner's
   checklist for #161 to #165 is `docs/PHONE_TEST_MODULES.md`.
