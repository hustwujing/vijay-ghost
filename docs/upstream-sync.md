# Upstream synchronization

The repository keeps the official Termux app as the `upstream` remote.

```bash
git remote add upstream https://github.com/termux/termux-app.git
git fetch upstream
git rebase upstream/master
```

After resolving conflicts:

1. Rebuild the pinned custom bootstrap with `scripts/build-mobile-relay-bootstrap.sh`.
2. Review upstream security notes and package-name/bootstrap changes.
3. Run the focused Mobile Relay unit tests, upstream tests, lint and `assembleDebug`.
4. Verify the APK contains only arm64 native libraries and the expected bootstrap checksum.
5. Sign in the controlled internal release environment; never commit the keystore.

The bootstrap pipeline pins `TERMUX_PACKAGES_COMMIT`. Update that pin deliberately and review package diffs before shipping.
