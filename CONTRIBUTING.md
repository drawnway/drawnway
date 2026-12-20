# Contributing to Drawnway

Thanks for helping. Drawnway is a small project, so a short issue before a large change saves
everyone time. Small fixes can go straight to a pull request.

## Where to start

- Issues labeled `good first issue` or `help wanted`.
- For anything beyond a small fix, open an issue first and agree on the approach.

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

## Rules for changes

- **The core does no I/O.** No network, files, clock or threads inside `core/crates`. Time and
  data come in as arguments.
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

## Commits and pull requests

- Commits must be signed (SSH or GPG) and written in English.
- Pull request titles follow [Conventional Commits](https://www.conventionalcommits.org):
  `fix(nav): keep the position on a parallel street`. Pull requests are squash-merged, so the
  title is the commit on `main`. Use `feat`, `fix`, `perf`, `refactor`, `docs`, `test`, `build`,
  `ci`, `chore` or `revert`; a check enforces it.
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

## License

By contributing, you agree that your contribution is licensed under the Apache License 2.0, the
license of this project, and you certify the
[Developer Certificate of Origin](https://developercertificate.org).
