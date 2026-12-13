#!/usr/bin/env bash
# RootForge OS — release tag vs app version check
# Victorious Framework | Origin Source Labs
#
# Run by .github/workflows/release.yml on a v* tag push, before anything is built.
# A tag must name the version the APK carries: v0.3.1 shipped an APK that still said
# versionName 0.3.0 / versionCode 2, the same versionCode as v0.3.0, so a phone that
# had v0.3.0 could not tell the two apart. publish-release.yml already refuses such a
# tag; release.yml did not.
#
# Usage: tests/check-release-tag.sh <tag> [path/to/build.gradle.kts]
#   <tag>  the tag being released, e.g. v0.3.2
#   path   defaults to android-app/app/build.gradle.kts beside this script's repo
#
# Exit 0 when <tag> == "v" + versionName, 1 when it differs or versionName cannot be
# read, 2 on a usage error.

set -uo pipefail

[[ $# -ge 1 && $# -le 2 ]] || { echo "usage: $0 <tag> [build.gradle.kts]" >&2; exit 2; }
TAG="$1"
GRADLE="${2:-$(cd "$(dirname "$0")/.." && pwd)/android-app/app/build.gradle.kts}"
[[ -n "$TAG" ]] || { echo "the tag is empty" >&2; exit 2; }
[[ -f "$GRADLE" ]] || { echo "not found: $GRADLE" >&2; exit 1; }

# Exactly one versionName line, as publish-release.yml reads it.
mapfile -t names < <(sed -n 's/^ *versionName = "\(.*\)"$/\1/p' "$GRADLE")
if [[ ${#names[@]} -ne 1 || -z "${names[0]}" ]]; then
  echo "could not read exactly one versionName from $GRADLE (found ${#names[@]})" >&2
  exit 1
fi
version="${names[0]}"

if [[ "v$version" != "$TAG" ]]; then
  echo "tag $TAG does not match versionName '$version' in $GRADLE: bump versionName and versionCode in a PR first" >&2
  exit 1
fi
echo "tag $TAG matches versionName $version"
