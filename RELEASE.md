# Releasing Mamu

Status and open work are in the GitHub issues; release history is in the release notes. Product behaviour that a merge must keep is described in the specs under `docs/`.

## Versions

- An upstream merge is `<upstream>.1`; Mamu's own releases count up from there (`.2`, `.3`).
- `version` and `extendedVersionCode` are in `app/gradle.properties`. The code goes up by one each release.
- Never replace a published numeric release. Keep the application id and signing key, so installs update in place.
- `maintenance.json` records the upstream tag and commit. Update it before the first build of a merge.

## Upstream merges

- Merge the stable upstream tag with `--no-ff`; the fork shares history with upstream.
- Mamu keeps its own `ui/screen` and `ui/viewmodel` structure. Decide each user-facing upstream change separately: adopt, adapt, or skip with a reason. Implement the adopted ones in the same release.
- Domain, network, installer and patcher code takes upstream's version with Mamu's behaviour re-applied. Files Mamu deleted stay deleted.
- Strings take upstream's text, with "Morphe" changed to "Mamu" in the values.
- Then run `python scripts/compare_strings.py --locales`. It ignores the Mamu name and lists lost upstream keys, other format arguments, changed values and Mamu's own keys. Only wording changed on purpose may stay in the changed list.
- `CHANGELOG.md` is upstream's file: take it unchanged. Mamu's changes go into the release notes.
- Compare every Mamu UI file with the previous Mamu tag, also where there was no conflict: clean merges have changed Mamu's behaviour silently.
- Check that `app/licenses/licenses.json` still has `GPL-3.0-or-later`; an automatic merge once dropped it.

## Build and test

1. Commit before building. The APK records the packaged revision, and a build made from an uncommitted merge cannot be verified against its source.
2. Regenerate the build's source declaration after every commit, including corrections. Don't edit tracked files while a build is queued or running.
3. Build the signed `:app:assembleRelease`. For an upstream merge or a broad refactor, also run `:app:testDebugUnitTest` and `:patcher-core:test` in full; otherwise run only the tests of the changed code.
4. Treat raw build output as secret: it can contain tokens and keystore passwords. Redact both before reading or sharing it.

## Publish

1. Inspect the results of the passing attempt, not an earlier one. An up-to-date test task reuses older results, so keep those with the evidence.
2. Record the build inputs with `scripts/extended_maintenance.py snapshot`.
3. Check that the remote has not advanced, then push `main`.
4. Verify that the APK's packaged revision equals the pushed commit, and check the signer against `signerSha256` in `maintenance.json`.
5. Publish `Mamu-<version>.apk` with `release-verification.json` and the release notes, then download the assets again and verify them.
6. Delete build outputs and the previous release's evidence.

When release scripts are copied from the last release, change the version, the expected previous tag and the passing attempt by hand. A blanket version replacement breaks the last two.

## Test traps

- A `null` compatible-package list means a universal patch; an empty list does not.
- Installed patch bundles need a non-empty dex entry. Compare bundle manifests, not bytes: jar entries carry their write time.
- The downloader splits files into range requests, so don't expect one request per file.
- `Build.SUPPORTED_64_BIT_ABIS` is null in host tests.
- Task progress is throttled; advance virtual time in tests that watch it.
- The Android plugin leaves out test resources named `*package.html`.
- The JDK's `HttpServer` drops the connection silently when a handler throws; print the exception in the fixture.
- Add new fields of UI data classes last: some tests build them by position.
