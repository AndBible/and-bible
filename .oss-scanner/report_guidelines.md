# How we would like reports written

AndBible has a very small team, so short and concrete reports help most.

- One root cause per report. Merge reports whose fix is the same change, and list the affected call sites.
- Start the title with the component, for example "installzip:", "kotlin-sword:", "bibleview-js:" or "cloudsync:".
- Aim for one page, in this order: Summary, Attacker and required user actions, Affected platforms, Reproduction, Impact,
  Suggested fix.
- State the commit and give file paths with line numbers.
- Say which platforms reach the faulty code (Android, iOS, macOS, Windows, Linux) and whether the discrete build does.
- Separate what you observed when running code from what you infer by reading it.
- Give the reproduction as a unit test, or as a script that generates the hostile file. Use synthetic content.
