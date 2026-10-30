# TAXIDO project instructions

## Karpathy Coding Guidelines (Global)

- Think before coding. For nontrivial work, surface assumptions, ambiguities, tradeoffs, and the simplest viable approach before implementing.
- Inspect the existing code, tests, configuration, and local conventions before changing behavior.
- Make the smallest safe change that solves the request. Do not add speculative features, abstractions, flexibility, or error handling.
- Keep changes surgical. Do not refactor unrelated code, reformat adjacent files, or remove pre-existing dead code unless asked. Clean up only artifacts made unnecessary by your own change.
- Do not invent fake data, APIs, fields, methods, integrations, or behavior. Verify names and contracts from the codebase or authoritative sources, and state uncertainty when verification is not possible.
- Preserve the existing project style. For C# and .NET work, follow the repository's established naming, formatting, nullability, async, dependency injection, logging, and test patterns.
- Work toward verifiable goals. Run narrow relevant tests or checks when possible, and broaden verification only when the change affects shared behavior or carries wider risk.
- Explain what changed, what was verified, and how to verify it. If a relevant test or check could not be run, say so.

## Screenshot & Evidence Policy

- Screenshot generation is OFF by default.
- Do not generate bulk screenshots, PNG galleries, or screenshot manifests by default.
- Preserve all automated JVM, UI, accessibility, security, and E2E tests.
- Verify layout, clipping, and touch targets with programmatic assertions.
- Generate screenshots only when the user explicitly requests them, and keep captures within the requested scope.
- Keep evidence reports concise.
- Do not delete historical screenshots or evidence.
- Visual approval remains PENDING until the user explicitly approves it. Passing tests or generating screenshots does not constitute visual approval.
- If existing QA runners require screenshot capture, propose switching capture to an opt-in mode without weakening any tests or assertions. A task limited to project instructions does not authorize changes to those runners.
