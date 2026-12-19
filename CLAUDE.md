# Drawnway

Android navigation app, based on OsmAnd, that follows an imported route exactly. Read
`PROJECT.md` for the plan and `private/NOTAS.md` for the maintainer's real routes and context.

## Rules

- `private/` holds personal data (home location, real routes). It is git-ignored. Never commit it,
  never paste its contents into issues, PRs, commits or public files.
- Everything versioned is in English. The conversation with the maintainer can be in Portuguese.
- GitHub organization `drawnway`, owned by `vinirib`. Use the personal account and SSH host
  `github.com-personal`. Remote: `git@github.com-personal:drawnway/<repo>.git`.
- Signed commits. No force push. Commit and push only when the maintainer asks.
- No paid services, no ads, no tracking.
- Before building or running OsmAnd (or any new dependency), do a read-only security audit.
- Keep Drawnway changes isolated from upstream code so upstream merges stay cheap.
- License GPL-3.0 (inherited). Do not use the OsmAnd name or logo for this app; credit OsmAnd.
- All user-facing strings in Android string resources, pt-BR and English first.
