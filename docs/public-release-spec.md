# Public release preparation

Authority: user, 2026-11-21. Publish the fork as a public project. Scope: Google Play anonymous acquisition and the app aggregation always on. Without a Byparr server, the other download sites fall back to upstream's browser download instructions ("traditional shortcut"). With the user's Byparr server they stay native. Upstream contact is optional and must not become an argument.

## Requirements

- P1 Google Play is tried natively first. Native download sites run only with a configured Byparr server. Without one, a Play miss or an explicit "Try other download sites" hands off to upstream's DownloadInstructionsDialog. Background queue items report that the app's browser instructions are needed.
- P2 Rebrand before any public build. GPLv3 7c/7e in upstream NOTICE: no "Morphe" name or logo rights, and the fork is clearly marked as modified. Needs a new name, icon, applicationId and About/README text. The upstream maintainers avoid in-app acquisition for DMCA reasons, so the fork is not presented as theirs or endorsed by them.
- P3 New public repository from the current tree as one fresh commit. Excludes docs/verification, the device migration documents (serials, fingerprints, local paths) and internal stage specs. The private repository stays as the record.
- P4 Updater targets the public repository anonymously; the PAT setting stays optional.
- P5 Remove or repoint upstream-only CI (issue triage, FCM release script, Crowdin).
- P6 Publish a Byparr deployment guide, including the browser-scripting support Uptodown requires.

## Decisions

- Name: Mamu, the Mesopotamian goddess of dreams, a parallel to Morpheus. App mentions read Mamu in every locale.
- The M logo and loading animation stay, recoloured. The app theme is sand, bronze and gold; lapis is used only in the logo.
- The applicationId and signing key stay, so existing installs update in place.
- The repository is a public fork that shares upstream's history, which replaces the fresh-commit plan in P3.
- Releases follow `RELEASE.md`; open work is in the GitHub issues.
