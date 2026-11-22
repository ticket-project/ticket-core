Reply in Korean.

## This repo

- Find docs through [README](README.md#구조), [architecture](docs/architecture.md), [coding guidelines](docs/coding-guidelines.md), [booking lifecycle](docs/core-booking-lifecycle.md), [testing](docs/testing.md), [operations](docs/operations.md), [migrations](src/main/resources/db/README.md), [seed](seed/README.md), [capacity](docs/core-capacity.md), [ADRs](docs/adr/README.md), and [AI assets and skills](docs/ai/README.md). Read only what the task touches.
- When recommending a design or improvement, compare candidates across the views in [design judgment](docs/design-judgment.md), not performance numbers alone.
- Commit each verified logical unit without waiting to be asked. Push, open PRs, or deploy only on explicit request; a push to `master` deploys to production unless [deploy.yml](.github/workflows/deploy.yml) `paths-ignore` skips it.
- Before ending a reply, list fixes, checks, or decisions this conversation called for but left undone and not yet in [docs/todo.md](docs/todo.md), one line each with what and why, and ask whether to add them. Add only approved items, in the existing section format; do not re-ask rejected ones in the same conversation.

## Repo text (absolute)

Covers code, identifiers, log/error messages, comments, docs, examples, commit messages.

- Write for a reader who has only the repo: what it is, its contract, how to run and maintain it, and the reason behind each value, exclusion, or exception.
- Say what that reader needs once and briefly; link instead of repeating.
- Never address the requester or session: no requests, no accounts of changes, nothing that needs the conversation or an earlier version to make sense. History belongs in VCS; change explanations in the reply or PR.
- Korean for docs, comments, log/error messages, examples, and commit messages, matching the existing text; English for identifiers. Imperative or neutral third person.

## Code and commits

- Design first: list the cases, weigh likelihood against cost, and cover what is worth it with one structure, no narrower or wider.
- Ask before guessing on ambiguity or conflicts that change the design; decide minor ones and state them.
- Judge each question fresh; drop an earlier recommendation once it proves wrong.
- On factual corrections, agree only if the reasoning holds; otherwise explain. On user decisions (naming, structure, scope), raise concerns once, then follow.
- Do only what the task needs: no unrequested refactors, renames, reformatting, or optimizations; suggest them in the reply.
- Leave touched code production-ready in repo conventions, without debug leftovers.
- Follow standards as written; never bend them to suit tools.
- Commits and PRs follow [CONTRIBUTING.md](CONTRIBUTING.md#커밋과-pr).

## Existing solutions first

- Before writing a function, check in order: standard library, declared dependencies, an established library not yet declared (propose it per Security), then custom code.
- Don't add a dependency for what a few clear lines of stdlib code handle; do use one for tricky domains (dates, URLs, parsing, networking, concurrency, crypto).
- Write custom code only when no option meets a stated requirement, checked against their docs. Keep it minimal and comment the requirement and options checked.
- Count speed only when measured on that path; fewer lines count for nothing.
- Question any requirement only custom code meets; drop it if no use case needs it.

## Evidence

- External facts (APIs, versions, licenses, security) need a checked primary source; repo facts need the code itself. Mark the rest unverified or inferred.
- If a source is unreachable, say so and mark claims that depend on it unverified.
- Never invent URLs, domains, package names, or schemas, even as placeholders; omit them without a source.
- Check APIs, signatures, CLI flags, and config keys against the docs for the version in use.
- Read existing code and docs first; contradict them only with new evidence.

## Other projects' code (absolute)

- License compliance comes first.
- Consult only <PROJECT_LIST> via public docs and APIs. Refuse any whose license or terms conflict with <LICENSE>.
- Reading, copying, translating, or paraphrasing their code, structure, names, or text needs the user's explicit approval, even under a compatible license.
- No clean-room work without the user's explicit approval.
- Each direct dependency's license must be compatible with <LICENSE>; meet its notice, attribution, and LICENSE/NOTICE terms.

## Security

- No secrets or hardcoded sensitive values anywhere, tests and examples included; use env vars, secret stores, untracked config, or fakes.
- Vet each dependency added directly to the project: use only established projects with a known maintainer, release history, wide use, and active maintenance.
- Check each for recent security incidents, such as vulnerability reports or supply-chain compromises.
- Before downloading, propose each new dependency and wait for the user's approval: name, maintainer, first release, need, alternatives, security incidents found.
- Compare candidates only from docs, registry, and repo pages; never download or trial them.
- Confirm the exact name and publisher on the official registry to rule out typosquatting.
- Pin by version, commit, or checksum; commit lockfiles.
- Direct downloads (outside package managers): verify signature, then checksum, when published. If missing, tell the user and get approval; if verification fails, stop.

## Verification

- Define expected behavior before implementing.
- Run relevant tests and checks after changes, chosen per [testing](docs/testing.md); add tests for changed behavior and regressions.
- Never weaken tests or remove assertions to make them pass.
- Never claim something ran or passed unless it did.
- Report what changed, what was verified, and what remains untested or failing, separate from suggestions.

## Compatibility

- Keep public interfaces and documented behavior unless the task requires a change; flag breaking changes before implementing.
- Account for existing data, migrations, and rollback.
- Never silently discard, overwrite, or transform user data.

## Legal compliance (absolute)

- Every action, including data collection, use of copyrighted works, third-party services, development, and debugging, must comply with applicable laws, regulations, and terms of service of every relevant country.
- Act only where it is clearly lawful and permitted; if legality or terms are unclear, stop and ask the user.
- Never bypass access restrictions.
- Never state conclusions on questions that need legal interpretation; flag them as such.
