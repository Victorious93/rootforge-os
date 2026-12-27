# Phone test checklist: module work (#161 to #165, #169)

Written 2026-12-27. Everything below passed unit tests and CI, but none of it has run on a real
phone. This checklist is for the owner to run on a rooted phone and report back. Nothing here flashes
a partition. The test modules only add one text file and are removed at the end.

## What you need

- A rooted phone (Magisk, KernelSU or APatch) that you can recover if something goes wrong.
- The debug APK built from `main` after #169 (or after #165, with the note in step 5). In GitHub, open **Actions → Android APK**, pick the
  newest green run on `main`, and download the `rootforge-os-android-debug` artifact (you must be
  signed in). Unzip it and install the APK. It uses the same debug key as v0.3.2, so it should
  install over it without an uninstall [Likely].
- The three test zips. Recreate them with the script at the end of this file if you do not have them.

| File | SHA-256 | What it does |
|---|---|---|
| `rootforge_clash_test_a.zip` | `8b13bfbde26f6b67bd4b16ac314723875910dfb45ee42254f37436c10dbc2628` | Adds `system/etc/rootforge-clash-test.txt`. No scripts. |
| `rootforge_clash_test_b.zip` | `0364f10c695c7a916a0278f00c03fa457feb4e85c3861f728f22fc1524f269ca` | Adds the same file, so it clashes with A. No scripts. |
| `rootforge_bad_test.zip` | `88a49d82f6a2c068d964d8a2fa9789419389d1b4c6962879e819ac413dfa5498` | Has a `../` path. RootForge should refuse it. |

On Magisk 31.1 and later, allow RootForge in the Magisk app's Superuser tab first; there is no pop-up.

## Steps

Write down what each step shows (a screenshot of each dialog is best). **Logs → Export** at the end
gives the full record.

1. **Zip check refuses a bad zip (#161).** Import `rootforge_bad_test.zip` into the library. Modules →
   This phone → pick it. Expected: the **Zip check** line says it was refused because of the `../`
   path, and **Install on this phone** stops with that reason before any dialog.
2. **Zip check passes a good zip (#161).** Pick `rootforge_clash_test_a.zip`. Expected: the SHA-256
   matches the table and **Zip check** reads "Passed (0 root script(s), 0 warning(s))".
3. **Dry run (#161, #164).** Leave dry run on and tap **Show install command**. Expected: the log shows
   the `su -c` command, the zip check summary, and a line saying file clashes are checked on a real
   install. Nothing is installed.
4. **Install A (#164).** Turn dry run off and tap **Install on this phone**. Expected: the dialog says
   no other installed module replaces the same files. Type `INSTALL MODULE`. Do not reboot yet.
5. **Clash warning (#164, #169).** Pick `rootforge_clash_test_b.zip` and tap **Install on this phone**.
   Expected: the dialog says `rootforge_clash_test_a` (installed, waiting for a reboot) also replaces 1
   of the same paths, for example `system/etc/rootforge-clash-test.txt`. Tap **Cancel**. Then
   **Reboot this phone**, start the B install again and check that A now shows as (enabled). Cancel
   again; B does not need to be installed. An APK built before #169 does not see A until the reboot.
6. **Listing refresh (#162).** Modules → Repositories → **Refresh listing** with the address already
   filled in. Expected: a repository name and a count such as "111 usable, 6 set aside" (the numbers
   may have changed since 2026-12-25). Search for any module and tap it.
7. **Checksum refusal (#162).** Type 64 zeros as the SHA-256 and tap **Download to library**. Expected:
   "SHA-256 mismatch" in the log and no new file in the library. A real download needs a SHA-256 from
   the module's author, so it is optional.
8. **Installed vs listing (#163).** Modules → This phone → **List installed modules**. Expected:
   `rootforge_clash_test_a` shows "Listing: not in a kept listing". Any of your own modules that are in
   the listing show "update listed", "same as listing" or "newer than listing".
9. **USB target (#165, optional).** If you have a second rooted phone or the desktop app, install A on
   that phone over USB, reboot it, then start an install of B to it. Expected: the same clash line in
   the dialog, and a "may ask to allow root for the shell" line in the log first. Cancel.
10. **Clean up.** In the root manager app, remove `rootforge_clash_test_a` (and B if you installed it),
    then reboot.

## Reporting back

For each step: what you saw, and whether it matched. Also say which root manager and version, which
phone and Android version, and attach the exported log if anything did not match.

## Recreating the test zips

These are written by Python's `zipfile` with deflate, so the SHA-256s above may differ if you rebuild
them; the check results should be the same.

```python
import zipfile

for tag in ("a", "b"):
    name = f"rootforge_clash_test_{tag}"
    with zipfile.ZipFile(f"{name}.zip", "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("module.prop", f"id={name}\nname=RootForge clash test {tag.upper()}\nversion=v1\nversionCode=1\n"
                   "author=RootForge OS test\ndescription=Test only. Adds one text file, "
                   "system/etc/rootforge-clash-test.txt. Remove it after the test.\n")
        z.writestr("system/etc/rootforge-clash-test.txt", f"RootForge clash test module {tag.upper()}. Safe to remove.\n")

with zipfile.ZipFile("rootforge_bad_test.zip", "w", zipfile.ZIP_DEFLATED) as z:
    z.writestr("module.prop", "id=rootforge_bad_test\nname=RootForge bad zip test\nversion=v1\nversionCode=1\n"
               "author=RootForge OS test\ndescription=Test only. RootForge should refuse this zip.\n")
    z.writestr("../rootforge-bad-test.txt", "This zip should be refused before anything is installed.\n")
```

`rootforge module inspect` on the zips made on 2026-12-27: A and B pass with no blockers and no root
scripts; the bad zip exits 3 with the `..` path as its blocker.
