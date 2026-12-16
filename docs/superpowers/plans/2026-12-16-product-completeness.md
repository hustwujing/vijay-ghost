# Product completeness implementation plan

**Goal:** Deliver all approved usability, resilience and migration improvements.
**Architecture:** Existing Android service plus focused native UI modules, encrypted backup codec and shell wrappers.
**Spec:** `docs/superpowers/specs/2026-12-16-product-completeness-design.md`.

- [x] Diagnostics + persistent pause/resume, explicit retry, retry countdown; redact exported reports.
- [x] Adaptive background guidance by manufacturer/API with safe settings fallbacks and observable permission state.
- [x] Remote tmux continuity and terminal preferences/commands/session navigation.
- [x] Phone access live state, current login command, authorized keys and bounded recent access metadata.
- [x] SAF encrypted backup/import with optional credentials, schema validation and merge safeguards.
- [x] Integrate all entry points/assets; full tests/lint/release; code review and Huawei checks when available; Desktop package.

Additional approved scope: cross-platform myphone installer with port-update prompts, detect-or-create public-key helper, visible clipboard feedback, UI hierarchy/left-return review, colored diagnostic cards. Verification and platform limits: `docs/testing/2026-12-16-product-completeness.md`.

Global constraints: preserve accounts/keys/data and signer; no secrets in reports/logs, no remote package installation, no concurrent Gradle/device work by implementers. Module ownership is explicit in agent briefs; root owns shared screens, manifest, service and runtime manifest.
