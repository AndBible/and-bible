# Security policy

## Supported versions

Security fixes are made for the latest stable release of AndBible on each platform (Android, iOS, macOS, Windows and
Linux). Older releases do not get separate fixes: please update to the latest version.

## Reporting a vulnerability

Please do not open a public issue for a security problem. Email the maintainer, Tuomas Airaksinen, at
**tuomas.airaksinen@gmail.com** with "AndBible security" in the subject.

Helpful details are:

- the platform and the AndBible version (or commit);
- what the attacker controls (for example a module file, a synced database or a link) and what the user has to do;
- steps or a small file that reproduces the problem;
- the impact you see.

AndBible is maintained by a very small team. We confirm the problem, fix it in the next release and credit you in the
release notes if you wish. Please give us reasonable time to release a fix before you publish details.

## Scope

This repository and the [jsword](https://github.com/AndBible/jsword) and
[kdom](https://github.com/Sykero-Software/kdom) repositories it is built from. The security goals, the trust boundaries
and how we rate severity are described in [.oss-scanner/threat_model.md](.oss-scanner/threat_model.md).

Some users read the Bible where that is dangerous. Anything that reveals the app's nature in the discrete
("calculator") mode, or that exposes a user's notes or reading history, matters to us even when it would be minor in
another app.
