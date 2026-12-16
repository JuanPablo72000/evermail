package com.juanpablo.evermail.service;

import com.juanpablo.evermail.config.Deadline;
import com.juanpablo.evermail.config.AppConstants;
import com.juanpablo.evermail.exception.EvermailException;
import com.juanpablo.evermail.model.BimiLogo;
import com.juanpablo.evermail.model.SenderLogo;
import jakarta.mail.Header;
import jakarta.mail.Folder;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.InternetHeaders;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.AddressException;
import org.eclipse.angus.mail.imap.IMAPFolder;
import org.eclipse.angus.mail.imap.protocol.BODY;
import org.eclipse.angus.mail.imap.protocol.FetchResponse;
import org.eclipse.angus.mail.imap.protocol.UID;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.regex.Pattern;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/** Checks Gmail's receipt before using an embedded indicator or looking up BIMI for the From domain. */
public final class BimiIndicator {
    private static final String[] HEADERS = {"From", "Delivered-To", "Received", "Authentication-Results", "BIMI-Indicator"};
    private static final int MAX_BYTES = 32_768;
    private static final int MAX_PATHS = 48;
    private static final int MAX_SEGMENTS = 2_048;
    private static final int MAX_GRADIENTS = 8;
    private static final int MAX_STOPS = 16;
    private static final String SVG = "http://www.w3.org/2000/svg";
    private static final Pattern RECEIVED_BY_GMAIL = Pattern.compile("(?i)^from[ \\t]+[^ \\t();]+"
            + "(?:[ \\t]+\\[[^\\] \\t]+\\])?[ \\t]+by[ \\t]+mx\\.google\\.com(?=[ \\t;])");
    private static final Pattern RECEIVED_RECIPIENT = Pattern.compile("(?i)[ \\t]+for[ \\t]+");
    private static final Pattern RECEIVED_MAILBOX = Pattern.compile("<([^<> \\t]+)>(?=[ \\t]*$)");
    private static final Pattern DOMAIN = Pattern.compile("(?i)[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?"
            + "(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+");
    private static final Pattern RESULT = Pattern.compile("(?i)([a-z][a-z0-9_-]*)(?:/[0-9]+)?[ \\t]*=[ \\t]*([a-z]+)(?=$|[ \\t])");
    private static final Pattern PROPERTY = Pattern.compile("[ \\t]+([a-zA-Z][a-zA-Z0-9.-]*)[ \\t]*=[ \\t]*"
            + "(?:\"((?:[^\"\\\\]|\\\\.)*)\"|([^ \\t\"();]+))(?=$|[ \\t])");
    private static final Pattern PAINT = Pattern.compile("(?i)#[0-9a-f]{3}(?:[0-9a-f]{3})?|black|white|none");
    private static final String SVG_ID = "[a-zA-Z_][a-zA-Z0-9_.:-]{0,63}";
    private static final Pattern GRADIENT_ID = Pattern.compile(SVG_ID);
    private static final Pattern GRADIENT_REFERENCE = Pattern.compile("url\\(#(" + SVG_ID + ")\\)");
    private static final Pattern NUMBER = Pattern.compile("[+-]?(?:[0-9]{1,7}(?:\\.[0-9]{0,8})?|\\.[0-9]{1,8})(?:[eE][+-]?[0-9]{1,2})?");

    private BimiIndicator() { }

    /** Reads only the selected headers of an existing, verified Gmail connection. */
    public static SenderLogo readGmail(IMAPFolder folder, long uid, String account, String sender, Deadline deadline,
                                      java.util.function.Consumer<String> diagnostic)
            throws MessagingException, EvermailException {
        return readGmail(folder, Map.of(uid, sender), account, deadline, diagnostic).get(uid);
    }

    public static Map<Long, SenderLogo> readGmail(IMAPFolder folder, Map<Long, String> senders, String account,
                                                  Deadline deadline) throws MessagingException, EvermailException {
        return readGmail(folder, senders, account, deadline, null);
    }

    private static Map<Long, SenderLogo> readGmail(IMAPFolder folder, Map<Long, String> senders, String account,
                                                   Deadline deadline, java.util.function.Consumer<String> diagnostic)
            throws MessagingException, EvermailException {
        if (folder.getMode() != Folder.READ_ONLY || senders.isEmpty() || senders.size() > AppConstants.BIMI_BATCH_SIZE
                || senders.keySet().stream().anyMatch(uid -> uid < 1)) return Map.of();
        deadline.check();
        final int headerLimit = 48 * 1024;
        var received = new HashMap<Long, byte[]>();
        var ambiguous = new HashSet<Long>();
        String uids = senders.keySet().stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(","));
        folder.doCommand(protocol -> {
            // Preserve header order without retaining the indicator in Angus's message cache.
            String section = "HEADER.FIELDS (" + String.join(" ", HEADERS) + ")";
            var responses = protocol.command("UID FETCH " + uids + " (UID BODY.PEEK[" + section
                    + "]<0." + (headerLimit + 1) + ">)", null);
            protocol.notifyResponseHandlers(responses);
            protocol.handleResult(responses[responses.length - 1]);
            for (var response : responses) {
                if (!(response instanceof FetchResponse fetched)) continue;
                UID responseUid = fetched.getItem(UID.class);
                BODY body = fetched.getItem(BODY.class);
                if (responseUid == null || !senders.containsKey(responseUid.uid) || body == null) continue;
                long uid = responseUid.uid;
                var literal = body.getByteArray();
                if (ambiguous.contains(uid)) continue;
                if (received.containsKey(uid) || body.getOrigin() != 0 || !body.isHeader()
                        || literal == null || literal.getCount() > headerLimit) {
                    received.remove(uid);
                    ambiguous.add(uid);
                } else received.put(uid, literal.getNewBytes());
            }
            return null;
        });
        Map<Long, SenderLogo> logos = new HashMap<>();
        for (var requested : senders.entrySet()) {
            deadline.check();
            SenderLogo logo = readHeaders(received.get(requested.getKey()), account, requested.getValue(), deadline, diagnostic);
            if (logo != null) logos.put(requested.getKey(), logo);
        }
        return logos;
    }

    private static SenderLogo readHeaders(byte[] headerBytes, String account, String sender, Deadline deadline,
                                         java.util.function.Consumer<String> diagnostic)
            throws MessagingException, EvermailException {
        if (headerBytes == null || headerBytes.length < 4) {
            if (diagnostic != null) diagnostic.accept("PEEK_EMPTY");
            return null;
        }
        int end = headerBytes.length;
        if (headerBytes[end - 4] != '\r' || headerBytes[end - 3] != '\n'
                || headerBytes[end - 2] != '\r' || headerBytes[end - 1] != '\n') {
            if (diagnostic != null) diagnostic.accept("PEEK_INCOMPLETE");
            return null;
        }
        deadline.check();
        var headers = new InternetHeaders(new ByteArrayInputStream(headerBytes));
        String[] from = headers.getHeader("From");
        if (from == null || from.length != 1 || from[0].length() > 1024) return null;
        InternetAddress[] addresses;
        try { addresses = InternetAddress.parseHeader(from[0], true); }
        catch (AddressException invalid) { return null; }
        if (addresses.length != 1 || !sender.equals(addresses[0].getAddress())) return null;
        SenderLogo result = gmail(headers.getAllHeaders(), account, sender, deadline);
        if (diagnostic != null && result == null) {
            if (headers.getHeader("Delivered-To", null) == null) diagnostic.accept("NO_DELIVERY_HEADER");
            if (headers.getHeader("Authentication-Results", null) == null) diagnostic.accept("NO_AUTH_RESULTS");
            var received = headers.getHeader("Received");
            if (received == null || Arrays.stream(received).noneMatch(value -> gmailReceipt(value, account)))
                diagnostic.accept("NO_GMAIL_RECEIPT_MATCH");
            if (received != null && Arrays.stream(received).anyMatch(value ->
                    unfold(value).toLowerCase(Locale.ROOT).contains("by mx.google.com"))) diagnostic.accept("MX_RECEIVED_PRESENT");
            diagnostic.accept("NO_LOGO");
        }
        return result;
    }

    /** Gmail message received over the account's existing verified IMAPS connection. */
    static SenderLogo gmail(Enumeration<Header> headers, String account, String from, Deadline deadline)
            throws EvermailException {
        String domain = fromDomain(from);
        if (domain == null) return null;
        String result = null;
        String indicator = null;
        boolean delivered = false;
        boolean ingress = false;
        boolean beyondIngress = false;
        int count = 0;
        while (headers.hasMoreElements()) {
            deadline.check();
            Header header = headers.nextElement();
            if (++count > 32) return null;
            String name = header.getName();
            if (name.equalsIgnoreCase("Delivered-To")) {
                if (delivered || ingress || header.getValue().length() > 320
                        || !account.equalsIgnoreCase(header.getValue().strip())) return null;
                delivered = true;
            } else if (name.equalsIgnoreCase("Received")) {
                if (header.getValue().length() > 4096) return null;
                if (ingress) beyondIngress = true;
                if (gmailReceipt(header.getValue(), account)) {
                    if (!delivered || ingress || result != null) return null;
                    ingress = true;
                }
            } else if (name.equalsIgnoreCase("Authentication-Results")) {
                String value = header.getValue();
                if (value.length() > 4096) return null;
                value = unfold(value);
                int end = value.indexOf(';');
                boolean gmail = end > 0 && value.substring(0, end).strip().equalsIgnoreCase("mx.google.com");
                if (result == null && (!gmail || !ingress || beyondIngress)) return null;
                if (gmail) {
                    if (result != null) return null; // An ambiguous receiver result makes the indicator unusable.
                    result = value.substring(end + 1);
                }
            } else if (name.equalsIgnoreCase("BIMI-Indicator")) {
                if (indicator != null || header.getValue().length() > (MAX_BYTES * 4 / 3 + 2048)) return null;
                indicator = header.getValue();
            }
        }
        if (result == null) return null;
        VerifiedResults verified = verifiedResults(result, domain);
        if (verified == null) return null;
        if (indicator != null && verified.indicatorHash() != null) {
            BimiLogo logo = embeddedArtwork(indicator, verified.indicatorHash(), deadline);
            if (logo != null) return logo;
        }
        return new SenderLogo.Published(domain);
    }

    /** The configured proxy checked the DNS assertion and transport. Validate the image again here. */
    public static BimiLogo publishedArtwork(byte[] xml, Deadline deadline) throws EvermailException {
        if (xml.length == 0 || xml.length > MAX_BYTES) return null;
        try {
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(xml));
            return parseArtwork(xml, digest, deadline);
        } catch (IllegalArgumentException | XMLStreamException rejected) {
            return null;
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static BimiLogo embeddedArtwork(String indicator, String hash, Deadline deadline) throws EvermailException {
        try {
            byte[] xml = Base64.getDecoder().decode(unfold(indicator).replace(" ", "").replace("\t", ""));
            if (xml.length == 0 || xml.length > MAX_BYTES) return null;
            String actual = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(xml));
            if (!actual.endsWith(hash)) return null;
            return parseArtwork(xml, actual, deadline);
        } catch (IllegalArgumentException | XMLStreamException ignored) {
            return null;
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static String unfold(String value) {
        return value.replaceAll("\\r?\\n[ \\t]+", " ");
    }

    private static boolean gmailReceipt(String value, String account) {
        if (value.length() > 4096) return false;
        // Received clauses can contain TLS annotations and nested comments. Only
        // the actual SMTP trace, excluding comments, can name the receiving MTA.
        List<String> parts = clauses(unfold(value));
        if (parts == null || parts.size() != 2 || parts.getLast().isBlank()) return false;
        String trace = parts.getFirst().strip();
        var receiver = RECEIVED_BY_GMAIL.matcher(trace);
        if (!receiver.lookingAt()) return false;
        var recipient = RECEIVED_RECIPIENT.matcher(trace).region(receiver.end(), trace.length());
        if (!recipient.find()) return true; // Delivered-To binds the message to this account.
        var mailbox = RECEIVED_MAILBOX.matcher(trace).region(recipient.end(), trace.length());
        return mailbox.lookingAt() && account.equalsIgnoreCase(mailbox.group(1));
    }

    private static String fromDomain(String from) {
        if (from == null || from.length() > 254) return null;
        int at = from.indexOf('@');
        if (at < 1 || at != from.lastIndexOf('@')) return null;
        String domain = from.substring(at + 1).toLowerCase(Locale.ROOT);
        return DOMAIN.matcher(domain).matches() ? domain : null;
    }

    private record VerifiedResults(String indicatorHash) { }

    private static VerifiedResults verifiedResults(String auth, String domain) {
        List<String> methods = clauses(auth);
        if (methods == null) return null;
        boolean dmarc = false;
        boolean bimi = false;
        String hash = null;
        for (String clause : methods) {
            String text = clause.strip();
            if (text.isEmpty()) continue;
            var result = RESULT.matcher(text);
            if (!result.lookingAt()) return null;
            String method = result.group(1).toLowerCase(Locale.ROOT);
            if (!method.equals("dmarc") && !method.equals("bimi")) continue;
            boolean pass = result.group(2).equalsIgnoreCase("pass");
            Map<String, String> properties = new HashMap<>();
            var property = PROPERTY.matcher(text);
            for (int start = result.end(); start < text.length(); start = property.end()) {
                if (!property.region(start, text.length()).lookingAt()) return null;
                String key = property.group(1).toLowerCase(Locale.ROOT);
                String value = property.group(2) == null ? property.group(3) : property.group(2);
                if (properties.putIfAbsent(key, value.toLowerCase(Locale.ROOT)) != null) return null;
            }
            if (method.equals("dmarc")) {
                if (dmarc || !pass || !domain.equals(properties.get("header.from"))) return null;
                dmarc = true;
            } else {
                if (bimi) return null;
                bimi = true;
                if (pass && domain.equals(properties.get("header.d")) && "pass".equals(properties.get("policy.authority"))) {
                    String candidate = properties.get("policy.indicator-hash");
                    // Use at least 128 bits of the documented SHA-256 suffix.
                    if (candidate != null && candidate.matches("[a-f0-9]{32,64}")) hash = candidate;
                }
            }
        }
        return dmarc ? new VerifiedResults(hash) : null;
    }

    // A semicolon in a comment or quoted property value cannot start a new method result.
    private static List<String> clauses(String auth) {
        List<String> result = new ArrayList<>();
        var clause = new StringBuilder();
        int commentDepth = 0;
        boolean quoted = false, escaped = false;
        for (int i = 0; i < auth.length(); i++) {
            char c = auth.charAt(i);
            if (Character.isISOControl(c) && c != '\t') return null;
            if (escaped) {
                if (quoted) clause.append(c);
                escaped = false;
            } else if (c == '\\' && (quoted || commentDepth > 0)) {
                if (quoted) clause.append(c);
                escaped = true;
            } else if (commentDepth != 0) {
                if (c == '(' && ++commentDepth > 4) return null;
                if (c == ')') commentDepth--;
            } else if (c == '\"') {
                quoted = !quoted;
                clause.append(c);
            } else if (!quoted && c == '(') {
                commentDepth = 1;
                clause.append(' ');
            } else if (!quoted && c == ';') {
                result.add(clause.toString());
                clause.setLength(0);
            } else {
                clause.append(c);
            }
        }
        if (escaped || quoted || commentDepth != 0) return null;
        result.add(clause.toString());
        return result;
    }

    private static BimiLogo parseArtwork(byte[] bytes, String digest, Deadline deadline)
            throws XMLStreamException, EvermailException {
        // Strict UTF-8 and a closed grammar. Only coordinates and normalized paint leave this parser.
        var factory = XMLInputFactory.newDefaultFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        factory.setXMLResolver((publicId, systemId, base, namespace) -> { throw new XMLStreamException("External reference"); });
        XMLStreamReader xml = factory.createXMLStreamReader(new ByteArrayInputStream(bytes), StandardCharsets.UTF_8.name());
        List<BimiLogo.Path> paths = new ArrayList<>();
        Map<String, BimiLogo.LinearGradient> gradients = new HashMap<>();
        Deque<Paint> paints = new ArrayDeque<>();
        paints.push(new Paint("black", false));
        double x = 0, y = 0, side = 0;
        int events = 0, segments = 0;
        boolean root = false, definitions = false;
        try {
            while (xml.hasNext()) {
                deadline.check();
                if (++events > 512) return null;
                switch (xml.next()) {
                    case XMLStreamConstants.START_ELEMENT -> {
                        if (!SVG.equals(xml.getNamespaceURI()) || paints.size() > 8) return null;
                        String element = xml.getLocalName();
                        if (element.equals("linearGradient")) {
                            if (!root || (!definitions && paints.size() != 2) || gradients.size() >= MAX_GRADIENTS) return null;
                            var entry = readGradient(xml, deadline);
                            if (entry == null || gradients.putIfAbsent(entry.getKey(), entry.getValue()) != null) return null;
                            continue;
                        }
                        if (definitions) return null;
                        if (element.equals("defs")) {
                            if (!root || paints.size() != 2 || xml.getAttributeCount() != 0) return null;
                            definitions = true;
                            paints.push(paints.peek());
                            continue;
                        }
                        if (element.equals("title") || element.equals("desc")) {
                            if (paints.size() != 2 || xml.getAttributeCount() != 0 || xml.getElementText().length() > 256)
                                return null;
                            continue;
                        }
                        Paint paint = paints.peek();
                        String box = null, data = null;
                        double rectX = 0, rectY = 0, rectWidth = 0, rectHeight = 0;
                        double centerX = 0, centerY = 0, radiusX = 0, radiusY = 0;
                        for (int i = 0; i < xml.getAttributeCount(); i++) {
                            String value = xml.getAttributeValue(i);
                            String namespace = xml.getAttributeNamespace(i);
                            if (javax.xml.XMLConstants.XML_NS_URI.equals(namespace)
                                    && xml.getAttributeLocalName(i).equals("space")
                                    && (value.equals("preserve") || value.equals("default"))) continue;
                            if (namespace != null) return null;
                            switch (xml.getAttributeLocalName(i)) {
                                case "viewBox" -> { if (!element.equals("svg")) return null; box = value; }
                                case "version" -> { if (!element.equals("svg") || !value.equals("1.2")) return null; }
                                case "baseProfile" -> { if (!element.equals("svg") || !value.equals("tiny-ps")) return null; }
                                case "d" -> { if (!element.equals("path")) return null; data = value; }
                                case "id" -> { if (value.length() > 128) return null; }
                                case "cx" -> { if (!ellipse(element)) return null; centerX = number(value); }
                                case "cy" -> { if (!ellipse(element)) return null; centerY = number(value); }
                                case "r" -> { if (!element.equals("circle")) return null; radiusX = radiusY = number(value); }
                                case "rx" -> { if (!element.equals("ellipse")) return null; radiusX = number(value); }
                                case "ry" -> { if (!element.equals("ellipse")) return null; radiusY = number(value); }
                                case "points" -> {
                                    if (!element.equals("polygon")) return null;
                                    data = polygon(value);
                                }
                                case "x" -> { if (!element.equals("rect")) return null; rectX = number(value); }
                                case "y" -> { if (!element.equals("rect")) return null; rectY = number(value); }
                                case "width" -> {
                                    if (element.equals("rect")) rectWidth = number(value);
                                    else if (!element.equals("svg") || number(value) <= 0) return null;
                                }
                                case "height" -> {
                                    if (element.equals("rect")) rectHeight = number(value);
                                    else if (!element.equals("svg") || number(value) <= 0) return null;
                                }
                                case "fill" -> {
                                    if (!PAINT.matcher(value).matches() && !GRADIENT_REFERENCE.matcher(value).matches()) return null;
                                    paint = new Paint(value, paint.evenOdd());
                                }
                                case "fill-rule" -> {
                                    if (!value.equals("nonzero") && !value.equals("evenodd")) return null;
                                    paint = new Paint(paint.color(), value.equals("evenodd"));
                                }
                                default -> { return null; }
                            }
                        }
                        if (element.equals("svg")) {
                            if (root || box == null || box.length() > 120) return null;
                            root = true;
                            String[] bounds = box.strip().split("[ ,\\t]+");
                            if (bounds.length != 4) return null;
                            x = number(bounds[0]); y = number(bounds[1]); side = number(bounds[2]);
                            if (side < 1 || side != number(bounds[3])) return null;
                        } else if (element.equals("path") || element.equals("rect") || element.equals("polygon") || ellipse(element)) {
                            if (element.equals("rect")) {
                                if (rectWidth <= 0 || rectHeight <= 0) return null;
                                data = "M " + rectX + " " + rectY + " h " + rectWidth
                                        + " v " + rectHeight + " h " + -rectWidth + " Z";
                            }
                            if (ellipse(element)) {
                                if (radiusX <= 0 || radiusY <= 0) return null;
                                data = "M " + centerX + " " + centerY + " m " + -radiusX + " 0 a " + radiusX
                                        + " " + radiusY + " 0 1 0 " + (2 * radiusX) + " 0 a " + radiusX + " " + radiusY
                                        + " 0 1 0 " + (-2 * radiusX) + " 0 Z";
                            }
                            if (!root || paints.size() < 2 || data == null || paths.size() >= MAX_PATHS) return null;
                            segments += checkPath(data);
                            if (segments > MAX_SEGMENTS) return null;
                            paths.add(new BimiLogo.Path(data, paint.color(), paint.evenOdd()));
                            // Path elements are leaves in the supported profile.
                            if (xml.nextTag() != XMLStreamConstants.END_ELEMENT) return null;
                            continue;
                        } else if (!element.equals("g") || !root || paints.size() < 2) return null;
                        paints.push(paint);
                    }
                    case XMLStreamConstants.END_ELEMENT -> {
                        if (xml.getLocalName().equals("defs")) definitions = false;
                        paints.pop();
                    }
                    case XMLStreamConstants.DTD, XMLStreamConstants.ENTITY_REFERENCE,
                         XMLStreamConstants.PROCESSING_INSTRUCTION -> { return null; }
                    case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA -> {
                        if (!xml.isWhiteSpace()) return null;
                    }
                    default -> { }
                }
            }
            for (int i = 0; i < paths.size(); i++) {
                BimiLogo.Path path = paths.get(i);
                var reference = GRADIENT_REFERENCE.matcher(path.fill());
                if (reference.matches()) {
                    var gradient = gradients.get(reference.group(1));
                    if (gradient == null) return null;
                    paths.set(i, new BimiLogo.Path(path.data(), null, path.evenOdd(), gradient));
                }
            }
            return paths.isEmpty() ? null : new BimiLogo(digest, x, y, side, paths);
        } finally {
            xml.close();
        }
    }

    private record Paint(String color, boolean evenOdd) { }

    private static Map.Entry<String, BimiLogo.LinearGradient> readGradient(XMLStreamReader xml, Deadline deadline)
            throws XMLStreamException, EvermailException {
        String id = null;
        double x1 = 0, y1 = 0, x2 = 1, y2 = 0;
        for (int i = 0; i < xml.getAttributeCount(); i++) {
            if (xml.getAttributeNamespace(i) != null) return null;
            String value = xml.getAttributeValue(i);
            switch (xml.getAttributeLocalName(i)) {
                case "id" -> { if (!GRADIENT_ID.matcher(value).matches()) return null; id = value; }
                case "x1" -> x1 = fraction(value, -4, 4);
                case "y1" -> y1 = fraction(value, -4, 4);
                case "x2" -> x2 = fraction(value, -4, 4);
                case "y2" -> y2 = fraction(value, -4, 4);
                case "gradientUnits" -> { if (!value.equals("objectBoundingBox")) return null; }
                case "spreadMethod" -> { if (!value.equals("pad")) return null; }
                default -> { return null; }
            }
        }
        if (id == null) return null;
        List<BimiLogo.Stop> stops = new ArrayList<>();
        for (int tag = gradientTag(xml, deadline); tag != XMLStreamConstants.END_ELEMENT; tag = gradientTag(xml, deadline)) {
            if (tag != XMLStreamConstants.START_ELEMENT || !SVG.equals(xml.getNamespaceURI())
                    || !xml.getLocalName().equals("stop") || stops.size() >= MAX_STOPS) return null;
            String color = "black";
            double offset = 0, opacity = 1;
            for (int i = 0; i < xml.getAttributeCount(); i++) {
                if (xml.getAttributeNamespace(i) != null) return null;
                String value = xml.getAttributeValue(i);
                switch (xml.getAttributeLocalName(i)) {
                    case "offset" -> offset = fraction(value, 0, 1);
                    case "stop-opacity" -> opacity = fraction(value, 0, 1);
                    case "stop-color" -> {
                        if (!PAINT.matcher(value).matches() || value.equalsIgnoreCase("none")) return null;
                        color = value;
                    }
                    default -> { return null; }
                }
            }
            if (gradientTag(xml, deadline) != XMLStreamConstants.END_ELEMENT) return null;
            if (!stops.isEmpty()) offset = Math.max(offset, stops.getLast().offset());
            stops.add(new BimiLogo.Stop(offset, color, opacity));
        }
        return stops.isEmpty() ? null : Map.entry(id, new BimiLogo.LinearGradient(x1, y1, x2, y2, stops));
    }

    private static int gradientTag(XMLStreamReader xml, Deadline deadline) throws XMLStreamException, EvermailException {
        while (xml.hasNext()) {
            deadline.check();
            int event = xml.next();
            if (event == XMLStreamConstants.START_ELEMENT || event == XMLStreamConstants.END_ELEMENT) return event;
            if (event == XMLStreamConstants.COMMENT || ((event == XMLStreamConstants.CHARACTERS
                    || event == XMLStreamConstants.CDATA) && xml.isWhiteSpace())) continue;
            break;
        }
        throw new XMLStreamException("Unexpected gradient content");
    }

    private static double fraction(String value, double min, double max) {
        boolean percent = value.endsWith("%");
        double result = percent ? number(value.substring(0, value.length() - 1)) / 100 : number(value);
        if (result < min || result > max) throw new IllegalArgumentException("Gradient value exceeds budget");
        return result;
    }

    private static boolean ellipse(String element) { return element.equals("circle") || element.equals("ellipse"); }

    private static String polygon(String points) {
        if (points.length() > 16_384) return null;
        String[] coordinates = points.strip().split("[,\\s]+");
        if (coordinates.length < 6 || coordinates.length % 2 != 0 || coordinates.length > MAX_SEGMENTS - 3) return null;
        for (String coordinate : coordinates) number(coordinate);
        return "M " + coordinates[0] + " " + coordinates[1] + " L "
                + String.join(" ", Arrays.copyOfRange(coordinates, 2, coordinates.length)) + " Z";
    }

    private static double number(String value) {
        if (!NUMBER.matcher(value).matches()) throw new IllegalArgumentException("Invalid coordinate");
        double number = Double.parseDouble(value);
        if (Math.abs(number) > 100_000) throw new IllegalArgumentException("Coordinate exceeds budget");
        return number;
    }

    private static int checkPath(String path) {
        if (path.isEmpty() || path.length() > 16_384 || !path.stripLeading().matches("(?s)[Mm].+"))
            throw new IllegalArgumentException("Invalid SVG path");
        int tokens = 0;
        var numbers = NUMBER.matcher(path);
        for (int offset = 0; offset < path.length();) {
            char c = path.charAt(offset);
            if (", \t\r\n".indexOf(c) >= 0) { offset++; continue; }
            if ("MmLlHhVvCcSsQqTtAaZz".indexOf(c) >= 0) {
                offset++;
            } else {
                if (!numbers.region(offset, path.length()).lookingAt()) throw new IllegalArgumentException("Invalid path token");
                number(numbers.group());
                offset = numbers.end();
            }
            if (++tokens > MAX_SEGMENTS) throw new IllegalArgumentException("Path exceeds budget");
        }
        return tokens;
    }
}
