# Release notes

One file per tag: `docs/releases/<tag>.md`, for example `docs/releases/v0.2.21.md`.

`release.yml` uses the file when it exists — the first `#` heading becomes the release title and the
body is posted as written — and falls back to GitHub's generated notes when it does not. The generated
notes only list merged pull requests, and this repository has released by fast-forward push with no PR
(`v0.2.20`, `v0.2.21`), which is why both of those releases currently carry a bare "Full Changelog"
line even though a Korean body was written for each.

Write the file before pushing the tag. For a release that is already published with generated notes,
the same file can replace the body afterwards:

```bash
gh release edit v0.2.21 --title "$(head -n 1 docs/releases/v0.2.21.md | sed 's/^# *//')" \
  --notes-file docs/releases/v0.2.21.md
```

That needs repository write permission (`contents: write`); it failed with HTTP 403 from a token without
it, so it is a step for the slot that has the token or for the Mac mini's SSH/`gh` session.
