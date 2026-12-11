# yarn.lock, pnpm-lock.yaml and uv.lock: design (short)

Approved in conversation on 2026-12-11. Extends docs/superpowers/specs/2026-12-11-lockfiles-design.md; everything
there (goals, texts, anti-goals, "Settled after the builder check") applies unchanged.

**Intent.** Yarn, pnpm and uv projects get what 1.6.0 gives the other lock files: dependencies checked at the
installed version, and the vulnerable packages they pull in listed "via" the direct dependency. Today these three
only give "<file> isn't read yet".

**What changes.**
- Finding the lock: package.json → package-lock.json, else npm-shrinkwrap.json (same folder), else pnpm-lock.yaml,
  else yarn.lock (same folder or up to 3 above: workspace roots). pyproject.toml → poetry.lock for Poetry projects,
  otherwise uv.lock (same folder or up to 3 above). The "isn't read yet" note goes away for all three.
- pnpm-lock.yaml (lockfileVersion 6 and 9): only the importer for the manifest's folder (its path relative to the
  lock's folder, "." when the same) gives the direct dependencies; the graph comes from `packages` (v6) or
  `snapshots` (v9); peer suffixes such as `(react@18.2.0)` are dropped from versions; `link:`/`file:`/workspace
  entries are walked, not checked.
- yarn.lock: classic (v1) and Yarn 2+ (`__metadata:`) formats; each entry's keys are `name@range` (Yarn 2+:
  `name@npm:range`), so direct dependencies and edges resolve by name and range; non-npm protocols (`workspace:`,
  `patch:`, `git`, `file:`, `link:`, `portal:`) are walked, not checked.
- uv.lock: `[[package]]` with `source`; the root is the package with `editable = "."` or `virtual = "."` (or the
  project's name); `dependencies`, `optional-dependencies` and `dev-dependencies` give edges as `{ name = …[, version = …] }`;
  only `registry` sources are checked.

**Non-goals.** Bun's lockfile; Yarn PnP specifics beyond the lock file; pnpm catalogs beyond reading resolved versions.

**Approaches.** Hand-written readers (chosen, as in 1.6.0: no new library, nothing run). A YAML library was rejected
for the same reasons as before; both lock formats are machine-written and regular.

**Left to the builder.** Reader internals; test fixtures (small hand-written locks, plus one real lock of each kind
for a sanity run); the self-test gets a pnpm sample.
