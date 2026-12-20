# Security policy

## Reporting a vulnerability

Report vulnerabilities privately through GitHub:
[Report a vulnerability](https://github.com/drawnway/drawnway/security/advisories/new).

Do not open a public issue, discussion or pull request for a security problem.

Please include:

- What the problem is and what an attacker could do with it.
- Steps to reproduce, or a proof of concept.
- The Drawnway version or commit, and the platform.
- Any fix or mitigation you have in mind.

We acknowledge reports within 7 days and agree on a disclosure date with you once a fix is ready.
We credit reporters in the advisory unless you prefer to stay anonymous.

## Supported versions

Only the latest release receives security fixes. Before the first release, only `main`.

## Scope

In scope:

- Exposure of location history, imported route files or other personal data.
- Parsing of untrusted input: route files, voice packs, map and server data.
- Permissions the app requests or uses beyond what a feature needs.
- Intents, content providers or deep links that other apps can abuse.
- The build and release pipeline of this repository.
