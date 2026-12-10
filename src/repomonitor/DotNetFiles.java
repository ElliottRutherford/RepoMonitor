package repomonitor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;

import repomonitor.Dependencies.Dependency;
import repomonitor.Dependencies.Parsed;
import repomonitor.Dependencies.Unmapped;

/** Reads the NuGet packages of a .NET project file, Directory.Packages.props or packages.config. Nothing is built. */
final class DotNetFiles {

    /** Central package management: versions by lower-case id, and packages every project gets (analyzers, tools). */
    record Central(Map<String, String> versions, List<Dependency> global) {
        static final Central NONE = new Central(Map.of(), List.of());
    }

    private DotNetFiles() {}

    /** PackageReference items of a .csproj/.fsproj/.vbproj; conditions are ignored, so every item is read once. */
    static Parsed project(String text, Central central) {
        Element root = JavaBuildFiles.xml(text, "project file").getDocumentElement();
        Map<String, Dependency> byId = new LinkedHashMap<>();
        List<Unmapped> unread = new ArrayList<>();
        for (Element ref : descendants(root, "PackageReference")) {
            boolean dev = List.of(value(ref, "PrivateAssets").toLowerCase(Locale.ROOT).split("\\s*;\\s*")).contains("all");
            for (String id : value(ref, "Include").split("\\s*;\\s*")) {   // MSBuild items may list several
                if (id.isBlank()) continue;   // Update= changes an item defined elsewhere
                String spec = value(ref, "VersionOverride");
                if (spec.isEmpty()) spec = value(ref, "Version");
                if (spec.isEmpty()) spec = central.versions().getOrDefault(id.toLowerCase(Locale.ROOT), "");
                if (id.contains("$(")) unread.add(new Unmapped(new Dependency(id, spec, dev), JavaBuildFiles.VARIABLE));
                else byId.putIfAbsent(id.toLowerCase(Locale.ROOT), new Dependency(id, spec, dev));
            }
        }
        for (Dependency g : central.global()) byId.putIfAbsent(g.name().toLowerCase(Locale.ROOT), g);
        return new Parsed("nuget", new ArrayList<>(byId.values()), unread);
    }

    /** Directory.Packages.props: PackageVersion items and GlobalPackageReference items (dev). */
    static Central central(String text) {
        Element root = JavaBuildFiles.xml(text, "Directory.Packages.props").getDocumentElement();
        Map<String, String> versions = new LinkedHashMap<>();
        for (Element v : descendants(root, "PackageVersion")) {
            String id = value(v, "Include");
            if (!id.isEmpty()) versions.putIfAbsent(id.toLowerCase(Locale.ROOT), value(v, "Version"));
        }
        List<Dependency> global = new ArrayList<>();
        for (Element g : descendants(root, "GlobalPackageReference")) {
            String id = value(g, "Include");
            if (!id.isEmpty()) global.add(new Dependency(id, value(g, "Version"), true));
        }
        return new Central(versions, global);
    }

    /** The older packages.config: package elements; developmentDependency="true" marks dev. */
    static Parsed packagesConfig(String text) {
        Element root = JavaBuildFiles.xml(text, "packages.config").getDocumentElement();
        Map<String, Dependency> byId = new LinkedHashMap<>();
        for (Element p : descendants(root, "package")) {
            String id = value(p, "id");
            if (id.isEmpty()) continue;
            byId.putIfAbsent(id.toLowerCase(Locale.ROOT), new Dependency(id, value(p, "version"),
                    value(p, "developmentDependency").equalsIgnoreCase("true")));
        }
        return new Parsed("nuget", new ArrayList<>(byId.values()), List.of());
    }

    /** Every element below node with this local name, in document order. */
    private static List<Element> descendants(Node node, String name) {
        List<Element> out = new ArrayList<>();
        for (Node c = node.getFirstChild(); c != null; c = c.getNextSibling()) {
            if (!(c instanceof Element e)) continue;
            if (e.getNodeName().replaceFirst("^.*:", "").equals(name)) out.add(e);   // prefixes ignored
            out.addAll(descendants(e, name));
        }
        return out;
    }

    /** An item's metadata: the attribute (any case) or the child element of that name, trimmed. */
    private static String value(Element item, String name) {
        NamedNodeMap attrs = item.getAttributes();
        for (int i = 0; i < attrs.getLength(); i++) {
            Node a = attrs.item(i);
            if (a.getNodeName().equalsIgnoreCase(name)) return a.getNodeValue().strip();
        }
        return JavaBuildFiles.text(item, name);
    }
}
