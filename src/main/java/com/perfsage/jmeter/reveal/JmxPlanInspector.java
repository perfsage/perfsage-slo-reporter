package com.perfsage.jmeter.reveal;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.ErrorHandler;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the declared load of a JMX file: thread groups, their sizes and timings, and whether the
 * plan declares a closed (threads) or open (arrival rate) model. Nothing is inferred from behaviour.
 * <p>
 * Values written as plain numbers or as {@code ${__P(name,default)}} / {@code ${__property(name,,default)}}
 * are resolved; any other expression leaves the field unknown.
 */
public final class JmxPlanInspector {

    private static final Pattern P_FUNCTION = Pattern.compile("\\$\\{__P\\(\\s*([^,)]+?)\\s*(?:,\\s*([^)]*?)\\s*)?\\)}");
    private static final Pattern PROPERTY_FUNCTION =
            Pattern.compile("\\$\\{__property\\(\\s*([^,)]+?)\\s*(?:,[^,)]*(?:,\\s*([^)]*?)\\s*)?)?\\)}");

    private static final Map<String, String> KINDS = Map.of(
            "ThreadGroup", "closed",
            "SetupThreadGroup", "setup",
            "PostThreadGroup", "teardown",
            "kg.apc.jmeter.threads.SteppingThreadGroup", "closed",
            "kg.apc.jmeter.threads.UltimateThreadGroup", "closed",
            "com.blazemeter.jmeter.threads.concurrency.ConcurrencyThreadGroup", "closed",
            "com.blazemeter.jmeter.threads.arrivals.ArrivalsThreadGroup", "open",
            "com.blazemeter.jmeter.threads.arrivals.FreeFormArrivalsThreadGroup", "open",
            "org.apache.jmeter.threads.openmodel.OpenModelThreadGroup", "open");
    private static final String SHAPING_TIMER = "kg.apc.jmeter.timers.VariableThroughputTimer";

    private JmxPlanInspector() {
    }

    /**
     * @param props JMeter property lookup used to resolve {@code __P} / {@code __property}; returns null when unset
     */
    public static PlanInfo inspect(Path jmx, Function<String, String> props) throws IOException {
        byte[] bytes = Files.readAllBytes(jmx);
        String hash = "sha256:" + sha256(bytes);
        Document doc;
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            f.setExpandEntityReferences(false);
            DocumentBuilder b = f.newDocumentBuilder();
            b.setErrorHandler(new ErrorHandler() {
                @Override
                public void warning(SAXParseException e) {
                    // Warnings do not affect the parsed tree.
                }

                @Override
                public void error(SAXParseException e) throws SAXException {
                    throw e;
                }

                @Override
                public void fatalError(SAXParseException e) throws SAXException {
                    throw e;
                }
            });
            doc = b.parse(new ByteArrayInputStream(bytes));
        } catch (ParserConfigurationException | SAXException e) {
            throw new IllegalArgumentException("Cannot parse test plan " + jmx + " as JMX XML: " + e.getMessage(), e);
        }

        String planName = null;
        List<PlanInfo.ThreadGroupInfo> groups = new ArrayList<>();
        boolean shapingTimer = false;
        NodeList all = doc.getElementsByTagName("*");
        for (int i = 0; i < all.getLength(); i++) {
            Element el = (Element) all.item(i);
            String testclass = el.getAttribute("testclass");
            if (testclass.isEmpty() || "false".equals(el.getAttribute("enabled"))) {
                continue;
            }
            if (testclass.equals("TestPlan") && planName == null) {
                planName = el.getAttribute("testname");
            } else if (testclass.equals(SHAPING_TIMER)) {
                shapingTimer = true;
            } else if (KINDS.containsKey(testclass)) {
                groups.add(threadGroup(el, testclass, props));
            }
        }

        List<PlanInfo.ThreadGroupInfo> load = groups.stream()
                .filter(g -> g.kind().equals("closed") || g.kind().equals("open")).toList();
        String model;
        if (load.isEmpty()) {
            model = "unknown";
        } else if (shapingTimer || load.stream().allMatch(g -> g.kind().equals("open"))) {
            model = "open";
        } else if (load.stream().allMatch(g -> g.kind().equals("closed"))) {
            model = "closed";
        } else {
            model = "unknown";
        }
        Set<String> types = new LinkedHashSet<>();
        load.forEach(g -> types.add(g.type()));
        String executor = types.isEmpty() ? null : String.join("+", types);

        Integer users = null;
        if (model.equals("closed") && load.stream().allMatch(g -> g.threads() != null)) {
            users = load.stream().mapToInt(PlanInfo.ThreadGroupInfo::threads).sum();
        }
        Double rps = null;
        if (model.equals("open") && !shapingTimer && load.stream().allMatch(g -> g.targetRps() != null)) {
            rps = load.stream().mapToDouble(PlanInfo.ThreadGroupInfo::targetRps).sum();
        }
        Double ramp = null;
        if (!load.isEmpty() && load.stream().allMatch(g -> g.rampUpS() != null)) {
            ramp = load.stream().mapToDouble(PlanInfo.ThreadGroupInfo::rampUpS).max().orElseThrow();
        }
        Double steady = null;
        List<Double> steadies = new ArrayList<>();
        for (PlanInfo.ThreadGroupInfo g : load) {
            steadies.add(steadyOf(g));
        }
        if (!steadies.isEmpty() && steadies.stream().allMatch(s -> s != null)) {
            steady = steadies.stream().mapToDouble(Double::doubleValue).min().orElseThrow();
        }
        return new PlanInfo(hash, planName, List.copyOf(groups), model, executor, users, rps, ramp, steady);
    }

    private static Double steadyOf(PlanInfo.ThreadGroupInfo g) {
        if (g.type().equals("ThreadGroup")) {
            if (Boolean.TRUE.equals(g.scheduler()) && g.durationS() != null) {
                return Math.max(0, g.durationS() - (g.rampUpS() == null ? 0 : g.rampUpS()));
            }
            return null;
        }
        return g.durationS();
    }

    private static PlanInfo.ThreadGroupInfo threadGroup(Element el, String type, Function<String, String> props) {
        String kind = KINDS.get(type);
        String name = el.getAttribute("testname");
        if (type.startsWith("com.blazemeter.jmeter.threads.")) {
            double unit = "M".equals(resolve(prop(el, "Unit"), props)) ? 60.0 : 1.0;
            Double level = number(prop(el, "TargetLevel"), props);
            Double ramp = scale(number(prop(el, "RampUp"), props), unit);
            Double hold = scale(number(prop(el, "Hold"), props), unit);
            boolean open = kind.equals("open");
            return new PlanInfo.ThreadGroupInfo(name, type, kind,
                    open || level == null ? null : (int) Math.round(level),
                    open && level != null ? level / unit : null, ramp, hold, null, null, null);
        }
        Double threads = number(prop(el, "ThreadGroup.num_threads"), props);
        String schedulerRaw = resolve(prop(el, "ThreadGroup.scheduler"), props);
        Boolean scheduler = schedulerRaw == null ? null : Boolean.valueOf(schedulerRaw.trim());
        String loops = null;
        Element controller = elementProp(el, "ThreadGroup.main_controller");
        if (controller != null) {
            loops = resolve(prop(controller, "LoopController.loops"), props);
        }
        return new PlanInfo.ThreadGroupInfo(name, type, kind, threads == null ? null : (int) Math.round(threads), null,
                number(prop(el, "ThreadGroup.ramp_time"), props), number(prop(el, "ThreadGroup.duration"), props),
                number(prop(el, "ThreadGroup.delay"), props), loops, scheduler);
    }

    private static Double scale(Double v, double factor) {
        return v == null ? null : v * factor;
    }

    /** Text of the direct child property named {@code name}, or null. */
    private static String prop(Element el, String name) {
        for (Node n = el.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element c && c.getTagName().endsWith("Prop") && name.equals(c.getAttribute("name"))) {
                return c.getTextContent();
            }
        }
        return null;
    }

    private static Element elementProp(Element el, String name) {
        for (Node n = el.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element c && c.getTagName().equals("elementProp") && name.equals(c.getAttribute("name"))) {
                return c;
            }
        }
        return null;
    }

    private static Double number(String raw, Function<String, String> props) {
        String v = resolve(raw, props);
        if (v == null || v.isBlank()) {
            return null;
        }
        try {
            return Double.parseDouble(v.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Resolves plain values and whole-value {@code __P} / {@code __property} calls; null otherwise. */
    static String resolve(String raw, Function<String, String> props) {
        if (raw == null) {
            return null;
        }
        String v = raw.trim();
        Matcher m = P_FUNCTION.matcher(v);
        if (!m.matches()) {
            m = PROPERTY_FUNCTION.matcher(v);
            if (!m.matches()) {
                return v.contains("${") ? null : v;
            }
        }
        String value = props.apply(m.group(1).trim());
        if (value != null) {
            return value;
        }
        return m.group(2);
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available in this JVM", e);
        }
    }
}
