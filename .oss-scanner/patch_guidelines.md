# How we would like patches made

- Keep the fix narrow. If the same mistake exists at several call sites, fix it in one shared helper.
- Prefer shared code (`commonMain`) over separate platform fixes, and leave public module formats compatible: existing
  modules, backups and synced data must still open.
- Add a regression test that fails without the fix, next to the nearest existing tests. Prefer a `commonTest` or `jvmTest`
  that does not need modules in `~/.sword`.
- Follow the surrounding style. Comment only what the code does not show. No reformatting of untouched lines.
- User-visible text goes through the string resources, in English only (see `CLAUDE.md`, "Translations / Localization").
- Changes to `kotlin-sword/` and `kdom/` are separate patches against those repositories.
- Commit subject: component and what changed, for example "installzip: reject entries that resolve outside the module
  directory". Add the report's ID in the body.
