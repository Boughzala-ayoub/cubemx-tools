package io.visionpilot.cubemx;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads CubeMX's own IP database to answer "what parameters can this peripheral
 * take, and what values are allowed?" — the ground truth CubeMX's headless console
 * does not expose. Resolution: the MCU's {@code db/mcu/<MCU>.xml} names each
 * peripheral's IP + version; the matching {@code db/mcu/IP/<Name>-<Version>_Modes.xml}
 * lists every parameter with its default and enumerated values.
 *
 * <p>This is why suggestions are trustworthy: they come from the same files the GUI
 * reads, not from guesses — and CubeMX itself does <em>not</em> validate values you
 * set, so a correct suggestion is the only guard against silently broken code.
 */
public final class IpDatabase {

    /** One configurable parameter and its allowed values (empty for free/integer types). */
    public record Param(String name, String type, String defaultValue, List<Value> values) {
    }

    /** One allowed value with its human-readable label. */
    public record Value(String value, String comment) {
    }

    private static final Pattern REF_PARAM = Pattern.compile(
            "<RefParameter\\b([^>]*?)(/>|>(.*?)</RefParameter>)", Pattern.DOTALL);
    private static final Pattern POSSIBLE = Pattern.compile(
            "<PossibleValue\\b([^>]*?)/?>");

    private IpDatabase() {
    }

    /**
     * @return the peripheral's parameters (name, default, allowed values), in file order
     * @throws IOException           if a database file cannot be read
     * @throws IllegalStateException if the MCU or peripheral cannot be resolved
     */
    public static List<Param> parameters(Path home, String mcu, String peripheral) throws IOException {
        Path mcuFile = home.resolve("db").resolve("mcu").resolve(mcu + ".xml");
        if (!Files.exists(mcuFile)) {
            throw new IllegalStateException("Unknown MCU '" + mcu + "' (no " + mcuFile + ")");
        }
        String mcuXml = Files.readString(mcuFile);
        Matcher ip = Pattern.compile(
                "<IP\\b[^>]*InstanceName=\"" + Pattern.quote(peripheral) + "\"[^>]*>").matcher(mcuXml);
        if (!ip.find()) {
            throw new IllegalStateException("Peripheral '" + peripheral + "' not found on " + mcu
                    + ". Available: " + instanceNames(mcuXml));
        }
        String ipTag = ip.group();
        String name = attr(ipTag, "Name");
        String version = attr(ipTag, "Version");
        if (name == null || version == null) {
            throw new IllegalStateException("Could not resolve IP config for " + peripheral);
        }
        Path ipFile = home.resolve("db").resolve("mcu").resolve("IP").resolve(name + "-" + version + "_Modes.xml");
        if (!Files.exists(ipFile)) {
            throw new IllegalStateException("IP definition file not found: " + ipFile);
        }
        return parseParams(Files.readString(ipFile));
    }

    private static List<Param> parseParams(String ipXml) {
        List<Param> params = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        Matcher m = REF_PARAM.matcher(ipXml);
        while (m.find()) {
            String attrs = m.group(1);
            String name = attr(attrs, "Name");
            if (name == null || !seen.add(name)) {
                continue; // skip duplicates (same param repeats under different modes)
            }
            String type = attr(attrs, "Type");
            String def = attr(attrs, "DefaultValue");
            List<Value> values = new ArrayList<>();
            String inner = m.group(3);
            if (inner != null) {
                Matcher pv = POSSIBLE.matcher(inner);
                while (pv.find()) {
                    String v = attr(pv.group(1), "Value");
                    if (v != null) {
                        values.add(new Value(v, attr(pv.group(1), "Comment")));
                    }
                }
            }
            params.add(new Param(name, type == null ? "" : type, def == null ? "" : def, values));
        }
        return params;
    }

    private static String instanceNames(String mcuXml) {
        Set<String> names = new LinkedHashSet<>();
        Matcher m = Pattern.compile("InstanceName=\"([^\"]+)\"").matcher(mcuXml);
        while (m.find()) {
            names.add(m.group(1));
        }
        return String.join(", ", names);
    }

    private static String attr(String tag, String name) {
        // Lookbehind so "Name" does not match inside "InstanceName", nor "Value" inside "DefaultValue".
        Matcher m = Pattern.compile("(?<![A-Za-z])" + name + "=\"([^\"]*)\"").matcher(tag);
        return m.find() ? m.group(1) : null;
    }
}
