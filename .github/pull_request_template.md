## What and why

<!-- What does this change do, and why is it needed? -->

Closes #

## How it was verified

<!-- Show evidence, not just "tested". Pick what applies. -->

- Tests run:
- UI change: screenshots or a short recording, light and dark
- Route behavior: which route was replayed and what happened
- Performance (`perf:`): before and after numbers, measured the same way

## Checklist

- [ ] Title follows Conventional Commits, for example `fix(nav): ...`
- [ ] Commits are signed
- [ ] A change larger than a small fix has an issue where the approach was agreed
- [ ] Core: `cargo fmt`, `cargo clippy -- -D warnings` and `cargo test` pass
- [ ] App: `assembleDebug`, `testDebugUnitTest`, `lintDebug`, `ktlintCheck` and `detekt` pass
- [ ] A bug fix comes with a test that fails without it
- [ ] New text is in all four languages, on screen and in the voice
- [ ] No personal data: home or private locations, real route files, keys
- [ ] I built and tested this myself and can explain every line
