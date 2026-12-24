# Maintaining Galaxy Cinema Studio

## Triage

Reproduce with a minimal fixture. Record the affected revision and whether the issue risks data loss, breaks an existing workflow or requests a new capability. Route sensitive disclosures through [SECURITY.md](SECURITY.md).

## Review focus

Reproduce a focus issue against a stationary target. Record the Android version, lens class, mode and lighting. Describe what happened between tapping and capture.

## Release checklist

- Run `gradlew.bat :core:model:test`. Check any hardware change on a physical phone.
- Check the first-run guide from a fresh clone with no local secrets.
- Review new dependencies, licenses and user-facing changes.
- Inspect the full diff and run a secret scan over the release history.
- Document compatibility, any migration, known gaps and rollback steps in the release notes.
- Link the issues and pull requests that actually shipped.
