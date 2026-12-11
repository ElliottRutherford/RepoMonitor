# Known minors (1.7.1): short design

Approved by the user on 2026-12-11.

**Why:** fix the problems left over from the 1.6.0 and 1.7.0 reviews before adding features. One of them can stop a run.

**Goal:** each case below behaves as described. No new options and no new output formats.

**Anti-goals:**
- Guessing a version: when the lock can't say which version you have, the build file's version is used, as today.
- A lock file stopping a run.

## Fixes

0. **Deep nesting.** A lock nested deeply enough to overflow the stack becomes the usual "couldn't be read" note instead of stopping the run.
1. **Vulnerability check fails partway.** Direct dependencies are checked in their own request(s), before the packages they pull in. If a later request fails, the direct results are kept, and the note says only that checking the pulled-in packages failed. If the direct request fails, behavior is as today.
2. **Desktop warnings split.** The desktop detail panel shows one ⚠ line per warning from the warning list. Text inside a warning is never split.
3. **Cut-off Gemfile.lock.** A Gemfile.lock with gem specs but no `DEPENDENCIES` section gets the note "Gemfile.lock couldn't be read (it ends early); versions from Gemfile".
4. **Workspace without a root package** (Cargo virtual workspace, uv member folder). When the root entry isn't found, a dependency's locked version comes from the workspace's own (local) packages. It is used only if exactly one version of that dependency is named across them.
5. **Yarn `resolutions`.** If the direct dependency's range isn't a key in yarn.lock, and the lock has exactly one entry for that package name, that entry is used. Applies to both yarn formats.
6. **Unrelated lock above the project.** A pnpm-lock.yaml, yarn.lock, uv.lock or Cargo.lock found in a folder above the manifest is used only if that folder declares a workspace:
   - pnpm: `pnpm-workspace.yaml` exists;
   - yarn: its package.json has `"workspaces"`;
   - uv: its pyproject.toml has `[tool.uv.workspace]`;
   - cargo: its Cargo.toml has `[workspace]`.

   Otherwise the search goes on upward, then the build file's versions are used with no note. A lock in the manifest's own folder is always used.

## Left alone (ruling, approved)

Platform-only packages (npm `os`/`cpu`, Pipfile markers) stay reported on every platform. They are in the lock, and they install on some machine.

## Approaches

- Each fix goes into the reader or code path that has the problem, with no new shared layer.
- For 4 and 5, the alternative was reading the manifest's `resolutions` or workspace member lists and resolving exactly. It was rejected: it means much more parsing, for the same answer in the common case. The "exactly one" rule never reports a wrong version.
