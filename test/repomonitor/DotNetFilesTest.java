package repomonitor;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static repomonitor.PythonFilesTest.names;

class DotNetFilesTest {

    @Test
    void readsPackageReferences() {
        Dependencies.Parsed p = DotNetFiles.project("""
                <Project Sdk="Microsoft.NET.Sdk">
                  <ItemGroup>
                    <PackageReference Include="Serilog" Version="4.0.0" />
                    <PackageReference Include="Dapper"><Version>2.1.66</Version></PackageReference>
                    <PackageReference Include="StyleCop.Analyzers" Version="1.1.118" PrivateAssets="all" />
                    <PackageReference Include="Coverlet"><PrivateAssets>All</PrivateAssets></PackageReference>
                    <PackageReference Update="Serilog" Version="5" />
                    <ProjectReference Include="..\\Lib\\Lib.csproj" />
                  </ItemGroup>
                </Project>
                """, DotNetFiles.Central.NONE);
        assertEquals("nuget", p.ecosystem());
        assertEquals(List.of("Serilog", "Dapper", "StyleCop.Analyzers(dev)", "Coverlet(dev)"), names(p));
        assertEquals("4.0.0", p.deps().get(0).spec());
        assertEquals("2.1.66", p.deps().get(1).spec());
    }

    @Test
    void oldStyleNamespaceAndConditions() {
        Dependencies.Parsed p = DotNetFiles.project("""
                <?xml version="1.0" encoding="utf-8"?>
                <Project ToolsVersion="15.0" xmlns="http://schemas.microsoft.com/developer/msbuild/2003">
                  <ItemGroup Condition="'$(TargetFramework)'=='net8.0'">
                    <PackageReference Include="Newtonsoft.Json" Version="13.0.1" />
                  </ItemGroup>
                  <ItemGroup Condition="'$(TargetFramework)'=='net9.0'">
                    <PackageReference Include="Newtonsoft.Json" Version="13.0.3" />
                  </ItemGroup>
                </Project>
                """, DotNetFiles.Central.NONE);
        assertEquals(List.of("Newtonsoft.Json"), names(p));
    }

    @Test
    void centralVersions() {
        DotNetFiles.Central central = DotNetFiles.central("""
                <Project>
                  <ItemGroup>
                    <PackageVersion Include="Serilog" Version="4.1.0" />
                    <GlobalPackageReference Include="Nerdbank.GitVersioning" Version="3.7" />
                  </ItemGroup>
                </Project>
                """);
        Dependencies.Parsed p = DotNetFiles.project("""
                <Project Sdk="Microsoft.NET.Sdk">
                  <ItemGroup>
                    <PackageReference Include="serilog" />
                    <PackageReference Include="Dapper" VersionOverride="2.0" />
                  </ItemGroup>
                </Project>
                """, central);
        assertEquals(List.of("serilog", "Dapper", "Nerdbank.GitVersioning(dev)"), names(p));
        assertEquals(List.of("4.1.0", "2.0", "3.7"), p.deps().stream().map(Dependencies.Dependency::spec).toList());
    }

    @Test
    void packagesConfig() {
        Dependencies.Parsed p = DotNetFiles.packagesConfig("""
                <?xml version="1.0" encoding="utf-8"?>
                <packages>
                  <package id="jQuery" version="3.7.1" targetFramework="net48" />
                  <package id="NUnit" version="3.14.0" developmentDependency="true" />
                </packages>
                """);
        assertEquals("nuget", p.ecosystem());
        assertEquals(List.of("jQuery", "NUnit(dev)"), names(p));
    }

    @Test
    void listsVariablesAndCombinedPrivateAssets() {
        Dependencies.Parsed p = DotNetFiles.project("""
                <Project Sdk="Microsoft.NET.Sdk">
                  <ItemGroup>
                    <PackageReference Include="A; B" Version="1.0" />
                    <PackageReference Include="$(PkgName)" Version="2.0" />
                    <PackageReference Include="Tool" Version="3.0" PrivateAssets="compile; all" />
                  </ItemGroup>
                </Project>
                """, DotNetFiles.Central.NONE);
        assertEquals(List.of("A", "B", "Tool(dev)"), names(p));
        assertEquals(List.of("$(PkgName) -> " + JavaBuildFiles.VARIABLE), PythonFilesTest.unread(p));
    }

    @Test
    void doctypeGetsAPlainMessage() {
        IllegalArgumentException e = org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> DotNetFiles.project("<!DOCTYPE Project><Project />", DotNetFiles.Central.NONE));
        assertEquals("Not a valid project file: a DOCTYPE isn't allowed", e.getMessage());
    }
}
