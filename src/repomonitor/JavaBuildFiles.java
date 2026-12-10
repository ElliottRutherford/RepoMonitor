package repomonitor;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;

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
            throw new IllegalArgumentException("Not a valid " + what + ": " + e.getMessage());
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

    /** The project's own &lt;dependencies&gt;: not dependencyManagement, not plugin dependencies. */
    static Parsed pom(String xml) {
        Element project = xml(xml, "pom.xml").getDocumentElement();
        List<Dependency> deps = new ArrayList<>();
        List<Unmapped> unread = new ArrayList<>();
        for (Element list : children(project, "dependencies")) {
            for (Element d : children(list, "dependency")) {
                String name = text(d, "groupId") + ":" + text(d, "artifactId");
                Dependency dep = new Dependency(name, text(d, "version"), text(d, "scope").equals("test"));
                if (name.contains("${")) unread.add(new Unmapped(dep, VARIABLE));
                else deps.add(dep);
            }
        }
        return new Parsed("maven", deps, unread);
    }
}
