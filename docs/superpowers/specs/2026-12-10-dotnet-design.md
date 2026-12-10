# .NET (NuGet) — design

Approved by the user on 2026-12-10.

## Why
C#/.NET is the biggest ecosystem the tool doesn't read yet; teams point it at a project file in the app, `--deps`
or the GitHub Action.

## Facts that decide the design (checked 2026-12-10)
- `https://api.nuget.org/v3-flatcontainer/<id-lower>/index.json` lists versions (ascending); 404 for an unknown id.
- `…/<id-lower>/<version-lower>/<id-lower>.nuspec` (1–3 KB) has `<repository type="git" url="…"/>` and
  `<projectUrl>`: Newtonsoft.Json → JamesNK/Newtonsoft.Json, Serilog → serilog/serilog, Dapper → DapperLib/Dapper,
  Microsoft.Extensions.Logging → dotnet/dotnet (the .NET monorepo).
- NuGet's rate-limit page (learn.microsoft.com/nuget/api/rate-limits) lists no limit for the flat container.

## Approaches
- **Flat container index + nuspec (chosen):** two small static files per package, no limit.
- The registration API has `projectUrl` but no repository link; the website pages are limited to 50/minute.
- Running `dotnet list package`: needs the .NET SDK and runs the project's MSBuild code. Out.

## Reading project files (`DotNetFiles`) — XML, never built
- `*.csproj`, `*.fsproj`, `*.vbproj`: every `<PackageReference Include="Id">` (Update= entries ignored). Version from
  the `Version` or `VersionOverride` attribute or child element; else from central package management; else "".
  `PrivateAssets="all"` (attribute or child; analyzers, build tools) → dev. Conditions are ignored (all entries read).
- Central versions: `Directory.Packages.props` in the project's folder or up to 3 folders above (as the Gradle
  catalog): `<PackageVersion Include Version>`; its `<GlobalPackageReference Include Version>` entries are added to
  the project's packages as dev (they apply to every project and are analyzers/build tools by design).
- `packages.config`: `<package id version developmentDependency="true">` → dev when that flag is true.
- Not read: `.sln`/`.slnx`, `packages.lock.json`, `Directory.Build.props`. Versions like `$(X)` are shown as written.
- Invalid XML → "Not a valid <file>: …" (via `JavaBuildFiles.xml`, which blocks external entities).
- Ecosystem `"nuget"`, noun package(s); names compared lower case (NuGet ids are case-insensitive).

## Finding the repo (`NuGet.resolve`)
- Index → newest version without `-` (else newest) → nuspec. `repository@url`, then `projectUrl`: the first GitHub
  one wins. None: "repository not on GitHub: <host of the repository url, else projectUrl>" or "no repository listed".
- 404 on the index: "not found on NuGet". Other failures: "NuGet error: …" (a lookup error: fails CI).
- Ids are checked against `[A-Za-z0-9_.-]+` before any request; others: "not found on NuGet".
- User-Agent `CratesIo.USER_AGENT`. No pacing.

## Everything else
`Dependencies.read` accepts the three project extensions and `packages.config`; the unsupported-file message, CLI
help, app filter and tooltip, `action.yml`, README and a self-test sample (`.github/samples/dotnet/Sample.csproj`)
list them.
