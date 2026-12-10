package repomonitor;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import org.xml.sax.helpers.DefaultHandler;

import repomonitor.Dependencies.Dependency;
import repomonitor.Dependencies.Parsed;
import repomonitor.Dependencies.Unmapped;

/** Reads a Java project's dependencies from pom.xml, build.gradle(.kts) and libs.versions.toml, as text only. */
final class JavaBuildFiles {

    private JavaBuildFiles() {}

    static final String VARIABLE = "name set by a variable";

    /**
     * An XML parser that never reads DTDs or external entities, so a hostile file can't make it fetch local
     * files or URLs (XXE).
     */
    static DocumentBuilder secureXml() {
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            f.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            f.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            f.setXIncludeAware(false);
            f.setExpandEntityReferences(false);
            DocumentBuilder b = f.newDocumentBuilder();
            b.setErrorHandler(new DefaultHandler() {   // throw instead of printing to stderr
                @Override public void fatalError(SAXParseException e) throws SAXException { throw e; }
                @Override public void error(SAXParseException e) throws SAXException { throw e; }
            });
            return b;
        } catch (ParserConfigurationException e) {
            throw new IllegalStateException("XML parser can't be made safe: " + e.getMessage(), e);
        }
    }

    /** Parses XML text with secureXml(); IllegalArgumentException("Not a valid <what>: ...") if it isn't XML. */
    static Document xml(String text, String what) {
        try {
            return secureXml().parse(new InputSource(new StringReader(text)));
        } catch (SAXException | IOException e) {
            String why = String.valueOf(e.getMessage());
            if (why.contains("DOCTYPE is disallowed")) why = "a DOCTYPE isn't allowed";   // refused on purpose: it can reach files and URLs
            throw new IllegalArgumentException("Not a valid " + what + ": " + why);
        }
    }

    /** Child elements of node with this local name (namespace prefixes ignored). */
    static List<Element> children(Node node, String name) {
        List<Element> out = new ArrayList<>();
        if (node == null) return out;
        for (Node c = node.getFirstChild(); c != null; c = c.getNextSibling()) {
            if (c instanceof Element e && localName(e).equals(name)) out.add(e);
        }
        return out;
    }

    /** Trimmed text of the first child element with this name, or "". */
    static String text(Node node, String name) {
        List<Element> found = children(node, name);
        return found.isEmpty() ? "" : found.get(0).getTextContent().strip();
    }

    private static String localName(Element e) {
        String n = e.getNodeName();
        int colon = n.indexOf(':');
        return colon >= 0 ? n.substring(colon + 1) : n;
    }

    // ---------- Gradle ----------

    static final String NOT_READ = "not a Maven dependency this tool can read";

    private static final Pattern DEPENDENCIES_BLOCK = Pattern.compile("(?<![\\w$])dependencies\\s*\\{");
    private static final Pattern CONFIG = Pattern.compile("^([A-Za-z_]\\w*)");
    private static final Pattern STRING = Pattern.compile("\"([^\"\\n]*)\"|'([^'\\n]*)'");
    private static final Pattern COORDINATE = Pattern.compile("^([^:\\s]+):([^:\\s@]+)(?:[:@].*)?$");
    private static final Pattern MAP_GROUP = Pattern.compile("\\bgroup\\s*[:=]\\s*[\"']([^\"']+)[\"']");
    private static final Pattern MAP_NAME = Pattern.compile("\\bname\\s*[:=]\\s*[\"']([^\"']+)[\"']");
    private static final Pattern CATALOG_REF = Pattern.compile("\\blibs\\.([\\w.]+)");

    /**
     * Dependencies declared in the dependencies { } blocks of a build.gradle or build.gradle.kts. catalog maps
     * version-catalog accessors ("junit.jupiter", lower case) to "group:artifact". Lines it can't read are
     * listed in unread, never dropped.
     */
    static Parsed gradle(String text, Map<String, String> catalog) {
        String code = withoutComments(text);
        List<Dependency> deps = new ArrayList<>();
        List<Unmapped> unread = new ArrayList<>();
        Matcher m = DEPENDENCIES_BLOCK.matcher(code);
        int from = 0;
        while (from < code.length() && m.find(from)) {
            int open = m.end() - 1;
            int close = matching(code, open, '{', '}');
            for (String statement : statements(code.substring(open + 1, close))) {
                read(statement, catalog, deps, unread);
            }
            from = close + 1;
        }
        return new Parsed("maven", deps, unread);
    }

    private static void read(String statement, Map<String, String> catalog, List<Dependency> deps, List<Unmapped> unread) {
        Matcher config = CONFIG.matcher(statement);
        boolean found = config.find();
        boolean dev = found && (config.group(1).startsWith("test") || config.group(1).startsWith("androidTest"));
        if (found && config.group(1).equals("classpath")) {
            unread.add(new Unmapped(new Dependency(statement, "", false), "build plugin, not checked"));
            return;
        }
        Matcher group = MAP_GROUP.matcher(statement);
        Matcher name = MAP_NAME.matcher(statement);
        if (group.find() && name.find()) {
            add(group.group(1) + ":" + name.group(1), "", dev, statement, deps, unread);
            return;
        }
        Matcher s = STRING.matcher(statement);
        if (s.find()) {
            String literal = s.group(1) != null ? s.group(1) : s.group(2);
            Matcher c = COORDINATE.matcher(literal);
            if (c.matches()) {
                if ((c.group(1) + c.group(2)).contains("$")) unread.add(new Unmapped(new Dependency(literal, "", dev), VARIABLE));
                else deps.add(new Dependency(c.group(1) + ":" + c.group(2), literal, dev));
                return;
            }
        }
        Matcher ref = CATALOG_REF.matcher(statement);
        if (ref.find() && catalog.containsKey(ref.group(1).toLowerCase(Locale.ROOT))) {
            deps.add(new Dependency(catalog.get(ref.group(1).toLowerCase(Locale.ROOT)), "", dev));
            return;
        }
        unread.add(new Unmapped(new Dependency(statement, "", dev), NOT_READ));
    }

    private static void add(String name, String spec, boolean dev, String statement,
                            List<Dependency> deps, List<Unmapped> unread) {
        if (name.contains("$")) unread.add(new Unmapped(new Dependency(statement, spec, dev), VARIABLE));
        else deps.add(new Dependency(name, spec, dev));
    }

    /**
     * The top-level statements of a block body: split at line ends and ';' outside parentheses. A nested
     * { } (a dependency's configuration, or a constraints block) is skipped; a statement that only opens one,
     * such as "constraints {", is dropped.
     */
    private static List<String> statements(String body) {
        List<String> out = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int parens = 0;
        for (int i = 0; i < body.length(); i++) {
            char ch = body.charAt(i);
            if (ch == '"' || ch == '\'') {
                int end = stringEnd(body, i);
                current.append(body, i, end);
                i = end - 1;
            } else if (ch == '(') {
                parens++;
                current.append(ch);
            } else if (ch == ')') {
                parens = Math.max(0, parens - 1);
                current.append(ch);
            } else if (ch == '{') {
                i = matching(body, i, '{', '}');
                String head = current.toString().strip();
                if (head.contains("(") || head.contains("\"") || head.contains("'")) out.add(head.replaceAll("\\s+", " "));
                current.setLength(0);
            } else if (ch == ';' && parens == 0
                    || ch == '\n' && parens == 0 && !current.toString().strip().endsWith(",")) {   // "group: 'a',\n name: 'b'"
                if (!current.toString().isBlank()) out.add(current.toString().strip().replaceAll("\\s+", " "));
                current.setLength(0);
            } else {
                current.append(ch);
            }
        }
        if (!current.toString().isBlank()) out.add(current.toString().strip().replaceAll("\\s+", " "));
        out.replaceAll(st -> st.replaceAll("\\(\\s+", "(").replaceAll("\\s+\\)", ")"));
        return out;
    }

    /** Index of the bracket closing the one at open, skipping strings; text.length() if it never closes. */
    private static int matching(String text, int open, char openCh, char closeCh) {
        int depth = 0;
        for (int i = open; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '"' || ch == '\'') {
                i = stringEnd(text, i) - 1;
            } else if (ch == openCh) {
                depth++;
            } else if (ch == closeCh && --depth == 0) {
                return i;
            }
        }
        return text.length();
    }

    /** Index just after the string literal starting at start (Kotlin """raw""" strings too). */
    private static int stringEnd(String text, int start) {
        char quote = text.charAt(start);
        if (quote == '"' && text.startsWith("\"\"\"", start)) {
            int end = text.indexOf("\"\"\"", start + 3);
            return end < 0 ? text.length() : end + 3;
        }
        for (int i = start + 1; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '\\') i++;
            else if (ch == quote || ch == '\n') return i + 1;
        }
        return text.length();
    }

    /** Replaces // and /* *&#47; comments outside strings with spaces, keeping line breaks. */
    private static String withoutComments(String text) {
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '"' || ch == '\'') {
                int end = stringEnd(text, i);
                out.append(text, i, end);
                i = end - 1;
            } else if (text.startsWith("//", i)) {
                while (i < text.length() && text.charAt(i) != '\n') i++;
                if (i < text.length()) out.append('\n');
            } else if (text.startsWith("/*", i)) {
                int end = text.indexOf("*/", i + 2);
                end = end < 0 ? text.length() : end + 2;
                for (int j = i; j < end; j++) out.append(text.charAt(j) == '\n' ? '\n' : ' ');
                i = end - 1;
            } else {
                out.append(ch);
            }
        }
        return out.toString();
    }

    // ---------- libs.versions.toml ----------

    private static final Pattern TOML_ENTRY = Pattern.compile("^([A-Za-z0-9_.-]+)\\s*=\\s*(.+)$");
    private static final Pattern TOML_MODULE = Pattern.compile("\\bmodule\\s*=\\s*\"([^\"]+)\"");
    private static final Pattern TOML_GROUP = Pattern.compile("\\bgroup\\s*=\\s*\"([^\"]+)\"");
    private static final Pattern TOML_NAME = Pattern.compile("\\bname\\s*=\\s*\"([^\"]+)\"");

    /** [libraries] of a version catalog: accessor (lower case, "-" and "_" as ".") to "group:artifact". */
    static Map<String, String> catalog(String toml) {
        Map<String, String> out = new LinkedHashMap<>();
        boolean libraries = false;
        for (String raw : toml.split("\\R")) {
            String line = raw.strip();
            if (line.startsWith("[")) {
                libraries = line.equals("[libraries]");
                continue;
            }
            if (!libraries || line.startsWith("#")) continue;
            Matcher e = TOML_ENTRY.matcher(line);
            if (!e.matches()) continue;
            String value = e.group(2);
            String coordinate = null;
            Matcher module = TOML_MODULE.matcher(value);
            Matcher group = TOML_GROUP.matcher(value);
            Matcher name = TOML_NAME.matcher(value);
            if (module.find()) coordinate = module.group(1);
            else if (group.find() && name.find()) coordinate = group.group(1) + ":" + name.group(1);
            else if (value.startsWith("\"")) {
                Matcher c = COORDINATE.matcher(value.substring(1, Math.max(1, value.lastIndexOf('"'))));
                if (c.matches()) coordinate = c.group(1) + ":" + c.group(2);
            }
            if (coordinate != null) {
                out.put(e.group(1).toLowerCase(Locale.ROOT).replace('-', '.').replace('_', '.'), coordinate);
            }
        }
        return out;
    }

    /** Every library of a version catalog loaded on its own. */
    static Parsed catalogFile(String toml) {
        List<Dependency> deps = new ArrayList<>();
        for (String coordinate : new LinkedHashSet<>(catalog(toml).values())) deps.add(new Dependency(coordinate, "", false));
        return new Parsed("maven", deps, List.of());
    }

    // ---------- pom.xml ----------

    /** The project's own &lt;dependencies&gt;: not dependencyManagement, not plugin dependencies. */
    static Parsed pom(String xml) {
        Element project = xml(xml, "pom.xml").getDocumentElement();
        List<Dependency> deps = new ArrayList<>();
        List<Unmapped> unread = new ArrayList<>();
        String ownGroup = text(project, "groupId");
        if (ownGroup.isEmpty()) ownGroup = text(children(project, "parent").stream().findFirst().orElse(null), "groupId");
        for (Element list : children(project, "dependencies")) {
            for (Element d : children(list, "dependency")) {
                String group = text(d, "groupId");
                if (!ownGroup.isEmpty() && (group.equals("${project.groupId}") || group.equals("${pom.groupId}"))) {
                    group = ownGroup;
                }
                String name = group + ":" + text(d, "artifactId");
                Dependency dep = new Dependency(name, text(d, "version"), text(d, "scope").equals("test"));
                if (name.contains("${")) unread.add(new Unmapped(dep, VARIABLE));
                else deps.add(dep);
            }
        }
        return new Parsed("maven", deps, unread);
    }
}
