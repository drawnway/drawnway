# Contributing to Drawnway

Thanks for helping. Drawnway is a small project, so a short issue before a large change saves
everyone time. Small fixes can go straight to a pull request.

## Where to start

- Issues labeled `good first issue` or `help wanted`.
- For anything beyond a small fix, open an issue first and agree on the approach.
- Questions and ideas go to [discussions](https://github.com/drawnway/drawnway/discussions).
- Translations: the spoken prompts are [Fluent](https://projectfluent.org) files in
  `core/crates/dw-voice/locales`. A fix to a sentence needs no Rust.

## Set up

The Rust core lives in `core/`. You need [rustup](https://rustup.rs); the toolchain version is
pinned in `core/rust-toolchain.toml` and installs itself on the first build.

```
cd core
cargo test
```

## Before you push

Run what CI runs, from `core/`:

```
cargo fmt --all --check
cargo clippy --workspace --all-targets --locked -- -D warnings
cargo test --workspace --locked
python3 -I tools/check_crate_graph.py
cargo deny check        # needs cargo-deny
```

For a change that touches the Android app or the interface it calls (`dw-ffi`), also run, from
`apps/android/`:

```
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:ktlintCheck :app:detekt :app:checkNoPhoneHome
```

CI also runs `:app:lintDebug`, Android lint. It is the slowest check, so running it here is up to you.

A change to a trip can also be driven on an emulator with Android 13 or later: a simulated trip, and
one on a drawn route that leaves the line, comes back and arrives. Install the app and go through
its first steps once before. It needs [Maestro](https://docs.maestro.dev), and CI does not run it:

```
tools/run_trip.sh
```

For the iPhone app, on a Mac with Apple silicon and Xcode 26 or later, from `apps/ios/`:

```sh
(cd ../../core && rustup target add aarch64-apple-ios-sim)
tools/build_core.sh aarch64-apple-darwin aarch64-apple-ios-sim
swift test --package-path Core
open Drawnway.xcodeproj
```

The script builds the Rust core, and brings in the texts and map styles of the Android app: a text is
written once, in `apps/android`. Run it again after changing any of them. Almost all of the app is in the
`DrawnwayKit` package, which runs on the Mac too. `App/` has the map and the start of the app.

To try the app on an iPhone with no Xcode, take `Drawnway.ipa` from the `ios-phone` artifact of a CI run. It is not
signed: install it with a tool that signs it with your own Apple account, such as AltStore. With a free account it
works for 7 days and is then signed again.

## CI

One workflow, `CI`, runs on every pull request and on pushes to `main`. Its jobs run in parallel:
format and lint, test, MSRV check (the `rust-version` in `core/Cargo.toml`), Android build (app and
unit tests, for one ABI), Android lint (with ktlint and detekt), iOS (the Swift tests and a build for a
phone, and in parallel a trip on the screens of the iPhone simulator, with its pictures kept for a week), licenses and advisories, dependency
review (pull requests only) and workflow lint (actionlint and zizmor).
The `CI gate` job passes only when all of them pass, so it is the one check to require.

CodeQL and OpenSSF Scorecard run weekly and on `main`, never on pull requests. Every action is
pinned to a full commit SHA; Dependabot bumps them. Check workflow changes locally with
`actionlint` and `zizmor .github`.

## Rules for changes

- **The core does no I/O.** No network, files, clock, threads or global state inside `core/crates`.
  Time and data come in as arguments. `core/clippy.toml` lists what breaks the build.
- **Each part of the app has its place.** `BoundariesTest` names which part may use the map, the
  voice, the routing engine and the screens. Move the code before adding a file to its lists.
- **A limit has one owner.** The core owns it. A copy in the app is listed in `CopiedLimitsTest`.
- **Names come from the [glossary](docs/glossary.md).** Use its word for a thing, or add one.
- **No panics in library code.** `unwrap`, `expect`, `panic!` and unchecked indexing are denied
  by the lints. Return a typed error.
- **Untrusted input.** Route files and anything from the network are parsed with limits and
  never trusted.
- **Dependencies.** Add one only when it earns its place, on a maintained release line, with a
  license the `deny.toml` allow list accepts.
- **Tests.** A bug fix comes with a test that fails before the fix. Tests must be fast: no
  sleeps, no network.
- **Strings.** User-facing text is never hardcoded. English, Brazilian Portuguese, Spanish and
  Simplified Chinese ship together.
- **Privacy.** Do not share routes that show your home or other private places. Trim them or use
  a public route.

## Changing an Android library

Every library is checked against `apps/android/gradle/verification-metadata.xml`, so one that was
swapped at its source stops the build. After a version change, record the new files from
`apps/android/`:

```sh
./gradlew --write-verification-metadata sha256 :app:assembleDebug :app:assembleBenchmark \
  :app:testDebugUnitTest :app:lintDebug :app:ktlintCheck :app:detekt
```

`aapt2` has a file for each system, and the command records only the one of the system it runs on.
Update the `linux`, `osx` and `windows` entries by hand, with the hash Google Maven publishes
beside each file.

## Commits and pull requests

- Commits must be signed (SSH or GPG) and written in English.
- Pull request titles follow [Conventional Commits](https://www.conventionalcommits.org):
  `fix(nav): keep the position on a parallel street`. Pull requests are squash-merged, so the
  title is the commit on `main` and the line in the changelog. Use `feat`, `fix`, `perf`, `refactor`, `docs`, `test`, `build`,
  `ci`, `chore` or `revert`; a check enforces it.
- `CHANGELOG.md` and the release notes are generated from those titles by release-please. Don't
  edit the changelog by hand.
- A `perf:` pull request shows its numbers: before and after, measured the same way.
- One topic per pull request. Fill in the template, including how you verified the change.
- Keep your branch up to date by merging `main`. Do not force push a branch under review.

## AI-assisted contributions are welcome

Use whatever tools help you. You don't need to disclose it. The same bar applies to every
contribution:

- You understand every line you submit and can explain why it is correct.
- You built it and tested it yourself.
- You read and edited the pull request description before posting it. It describes what you did,
  not what a tool guessed.
- Answers to review comments come from you. "The AI wrote it" is not an answer to "why is this
  right?".
- No co-author trailers for tools in commits.

Pull requests that clearly were not built or read by their author are closed without review.

## Where your work may come from

Drawnway is built from its own code, open data and libraries whose license we checked. Keep it so:

- Do not submit code, images, icons, sounds, voices, texts or data taken from a proprietary app or
  service, nor anything learned by decompiling or otherwise reverse engineering one.
- Do not submit code from another open source project unless its license is compatible with
  Apache-2.0, and say in the pull request where it comes from.
- Map facts come from open sources, never from another navigation app or a commercial map.
- Describe a feature by what the driver needs, not by how another product looks.

If something here infringes your rights, [open an issue](https://github.com/drawnway/drawnway/issues)
that says what it is and where. We look into it and remove what should not be there.

## License

By contributing, you agree that your contribution is licensed under the Apache License 2.0, the
license of this project, and you certify the
[Developer Certificate of Origin](https://developercertificate.org).
