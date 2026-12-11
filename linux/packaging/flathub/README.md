# Flathub Submission

This directory contains the offline build-from-source Flatpak manifest for submitting **Confluo** (`it.farnararo.confluo`) to [Flathub](https://docs.flathub.org/docs/for-app-authors/submission).

## Before opening the PR on `flathub/flathub`

1. Tag a release (e.g. `v1.0.5`) that includes `linux/Cargo.lock` and `linux/packaging/it.farnararo.confluo.metainfo.xml`.
2. Add at least one PNG screenshot of the Linux app to `linux/packaging/it.farnararo.confluo.metainfo.xml` under `<screenshots>` (required by Flathub review).
3. Update `url` and `sha256` in `it.farnararo.confluo.yml` to match the GitHub release source tarball, and regenerate `cargo-sources.json` if `linux/Cargo.lock` changed.
4. Fork `https://github.com/flathub/flathub`, branch from `new-pr`, copy `it.farnararo.confluo.yml` and `cargo-sources.json` into the root of that branch, and open a PR targeting `flathub/flathub:new-pr`.
