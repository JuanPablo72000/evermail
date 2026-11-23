import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.TextNode;
import org.jsoup.parser.Parser;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;

import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

/** Builds a Spanish and an English edition of the JDK 21 doclet output. Runs only during Javadoc generation. */
class ReferenceSite {
    private static final String MODULE = "com.juanpablo.evermail";
    private static final String PACKAGE_PATH = MODULE + "/com/juanpablo/evermail/";
    private static final Pattern SENTENCES = Pattern.compile("(?<=\\.) (?=[A-Z])");
    private final Map<String, String> spanish = new LinkedHashMap<>();
    private final Map<String, String> prefixes = new LinkedHashMap<>();

    public static void main(String[] args) throws IOException {
        Path output = Path.of(args[0]), tools = Path.of(args[1]), figures = Path.of(args[2]);
        var site = new ReferenceSite();
        site.loadTranslations(tools.resolve("api-es.tsv"));
        site.loadTranslations(tools.resolve("interface-es.tsv"));
        Path english = output.resolve("en");
        Path assets = output.resolve("evermail-assets");
        // Snapshot the single doclet run before writing localized pages or shared resources.
        List<Path> originals;
        try (var paths = Files.walk(output)) {
            originals = paths.filter(Files::isRegularFile)
                    .filter(file -> !file.startsWith(english) && !file.startsWith(assets)).toList();
        }
        for (Path file : originals) {
            Path relative = output.relativize(file);
            Path counterpart = english.resolve(relative);
            Files.createDirectories(counterpart.getParent());
            if (file.toString().endsWith(".html")) {
                Document doc = Jsoup.parse(Files.readString(file));
                doc.outputSettings().prettyPrint(false);
                site.writePage(doc.clone(), relative, counterpart, false);
                site.writePage(doc, relative, file, true);
            } else if (Set.of("search.js", "search-page.js").contains(relative.toString())) {
                // The stock header grabs focus after every navigation, bypassing the skip link.
                String script = Files.readString(file).replace("    search.focus();", "");
                Files.writeString(counterpart, script);
                for (var entry : site.spanish.entrySet()) {
                    script = script.replace("\"" + entry.getKey() + "\"", "\"" + entry.getValue() + "\"");
                }
                Files.writeString(file, script.replace(">Go to search page</a>", ">Ver todos los resultados</a>"));
            } else {
                Files.copy(file, counterpart, REPLACE_EXISTING);
            }
        }
        Files.createDirectories(assets);
        for (String file : List.of("evermail.css", "language.js")) {
            Files.copy(tools.resolve(file), assets.resolve(file), REPLACE_EXISTING);
        }
        Map<String, String> figureLabels = readPairs(tools.resolve("figures-en.tsv"));
        try (var files = Files.newDirectoryStream(figures, "*.svg")) {
            for (Path svg : files) {
                String original = fullSizeFigure(svg);
                Files.writeString(assets.resolve(svg.getFileName()), original);
                String translated = original;
                // Match whole SVG text labels, preserving Mermaid's geometry, attributes and code identifiers.
                for (var label : figureLabels.entrySet()) {
                    translated = translated.replace(">" + label.getKey() + "<", ">" + label.getValue() + "<");
                }
                Files.writeString(assets.resolve("en-" + svg.getFileName()), translated);
            }
        }
    }

    // Keep the inline preview responsive. Opening the SVG itself reveals its native detail, even on a phone.
    private static String fullSizeFigure(Path file) throws IOException {
        String source = Files.readString(file);
        int end = source.indexOf('>') + 1;
        Element svg = Jsoup.parse(source.substring(0, end), Parser.xmlParser()).selectFirst("svg");
        if (svg == null) throw new IOException("Missing SVG root: " + file);
        String[] box = svg.attr("viewBox").trim().split("\\s+");
        if (box.length != 4) throw new IOException("Missing SVG viewBox: " + file);
        svg.attr("width", box[2]).attr("height", box[3]);
        String opening = svg.outerHtml();
        return opening.substring(0, opening.indexOf('>')).replaceFirst("/$", "") + ">" + source.substring(end);
    }

    private void loadTranslations(Path file) throws IOException {
        for (var entry : readPairs(file).entrySet()) {
            String key = entry.getKey();
            if (key.endsWith("*")) prefixes.put(key.substring(0, key.length() - 1), entry.getValue() + " ");
            else spanish.put(key, entry.getValue());
        }
    }

    private static Map<String, String> readPairs(Path file) throws IOException {
        Map<String, String> pairs = new LinkedHashMap<>();
        for (String line : Files.readAllLines(file)) {
            if (line.isBlank() || line.startsWith("#")) continue;
            String[] pair = line.split("\t", -1);
            if (pair.length != 2 || pair[1].isBlank()) throw new IOException("Invalid translation in " + file + ": " + line);
            pairs.put(pair[0], pair[1]);
        }
        return pairs;
    }

    private String translate(String text) {
        String exact = spanish.get(text);
        if (exact != null) return exact;
        if (text.endsWith(" |")) return translate(text.substring(0, text.length() - 2)) + " |";
        for (var entry : prefixes.entrySet()) {
            if (text.startsWith(entry.getKey())) return entry.getValue() + text.substring(entry.getKey().length());
        }
        String[] sentences = SENTENCES.split(text);
        if (sentences.length == 1) return text;
        for (int i = 0; i < sentences.length; i++) sentences[i] = spanish.getOrDefault(sentences[i], sentences[i]);
        return String.join(" ", sentences);
    }

    private void translatePage(Document doc) {
        for (Element el : doc.getAllElements()) {
            for (String attr : List.of("aria-label", "title", "alt", "placeholder", "data-copied")) {
                if (el.hasAttr(attr)) el.attr(attr, translate(el.attr(attr)));
            }
            if (el.closest("code, pre, script, style, .member-signature, .type-signature, .module-signature, .package-signature") != null) continue;
            for (TextNode node : el.textNodes()) {
                String raw = node.getWholeText();
                String normalized = node.text().replace('\u00a0', ' ').strip();
                if (normalized.isEmpty()) continue;
                String translated = translate(normalized);
                if (!translated.equals(normalized)) {
                    String leading = Character.isSpaceChar(raw.charAt(0)) || Character.isWhitespace(raw.charAt(0)) ? " " : "";
                    String trailing = Character.isSpaceChar(raw.charAt(raw.length()-1)) || Character.isWhitespace(raw.charAt(raw.length()-1)) ? " " : "";
                    node.text(leading + translated + trailing);
                }
            }
        }
        String title = doc.title();
        int product = title.indexOf(" (Evermail ");
        if (product >= 0) title = translate(title.substring(0, product)) + title.substring(product);
        doc.title(title.replace(" — Java API", " — Referencia Java"));
    }

    private void writePage(Document doc, Path relative, Path destination, boolean es) throws IOException {
        if (es) translatePage(doc);
        doc.selectFirst("html").attr("lang", es ? "es" : "en");
        Element header = doc.selectFirst("header.flex-header");
        if (header != null) {
            String path = relative.toString().replace('\\', '/');
            String root = "../".repeat(relative.getNameCount() - 1);
            String assets = root + (es ? "" : "../") + "evermail-assets/";
            doc.head().appendElement("link").attr("rel", "stylesheet").attr("href", assets + "evermail.css");
            doc.head().appendElement("script").attr("defer", "").attr("src", assets + "language.js");
            doc.select("div.skip-nav").remove();
            Element fallback = doc.selectFirst("body noscript");
            if (fallback != null) {
                fallback.empty().appendText(es ? "Índices para navegar sin JavaScript: " : "Browse without JavaScript: ");
                fallback.appendElement("a").attr("href", root + "allclasses-index.html").text(es ? "Clases" : "Classes");
                fallback.appendText(" · ");
                fallback.appendElement("a").attr("href", root + "index-all.html").text(es ? "Índice alfabético" : "Alphabetical index");
            }
            Element bar = header.prependElement("div").addClass("evermail-bar");
            Element main = doc.selectFirst("main");
            main.attr("id", "evermail-main").attr("tabindex", "-1");
            bar.appendElement("a").addClass("evermail-skip").attr("href", "#evermail-main")
                    .text(es ? "Saltar al contenido" : "Skip to content");
            bar.appendElement("a").addClass("evermail-brand").attr("href", root + MODULE + "/module-summary.html")
                    .text("Evermail").appendElement("span").text(es ? "Referencia Java" : "Java reference");
            bar.appendElement("a").addClass("evermail-language")
                    .attr("lang", es ? "en" : "es").attr("hreflang", es ? "en" : "es")
                    .attr("href", root + (es ? "en/" : "../") + path).text(es ? "English" : "Español");
            String searchLabel = es ? "Buscar clases o métodos" : "Search classes or methods";
            doc.select("#search-input, #page-search-input").attr("aria-label", searchLabel).attr("placeholder", searchLabel);
            String clear = es ? "Limpiar búsqueda" : "Clear search";
            doc.select("#reset-button, #page-search-reset").attr("aria-label", clear).attr("title", clear);
            doc.select("#page-search-reset").attr("value", es ? "Limpiar" : "Clear");
            doc.select("#page-search-notify").attr("role", "status");
            if (path.endsWith("/module-summary.html")) addRoutes(doc, root, es);
            addFigures(doc, path, assets, es);
        }
        Files.writeString(destination, doc.outerHtml());
    }

    private static void addRoutes(Document doc, String root, boolean es) {
        Element nav = new Element("nav").addClass("evermail-routes")
                .attr("aria-label", es ? "Recorridos por el código" : "Paths through the code");
        nav.appendElement("h2").text(es ? "Explorar el código" : "Explore the code");
        var targets = List.of("service/InboxService", "service/MailSendService", "model/package-summary", "repository/package-summary");
        var labels = es ? List.of("Leer un correo", "Enviar un mensaje", "Modelos de correo", "Almacenamiento local")
                : List.of("Read a message", "Send a message", "Mail models", "Local storage");
        Element list = nav.appendElement("ul");
        for (int i = 0; i < targets.size(); i++) {
            list.appendElement("li").appendElement("a").attr("href", root + PACKAGE_PATH + targets.get(i) + ".html").text(labels.get(i));
        }
        doc.selectFirst("main .header").after(nav);
    }

    private record Figure(String asset, String titleEs, String titleEn, String summaryEs, String summaryEn) {}
    private static final Figure DATABASE = new Figure("er-diagram-1", "Relaciones de SQLite", "SQLite relationships",
            "La cuenta posee los mensajes, los cursores por carpeta, las fotos y los intentos de envío. Cada destinatario pertenece a un mensaje o a un intento. Un envío confirmado puede tener una copia local vinculada.",
            "An account owns messages, per-folder cursors, photos and send attempts. Each recipient belongs to a message or an attempt. A confirmed submission can have a linked local sent copy.");
    private static final Figure IDENTITY = new Figure("uml-model-1", "Identidad y credenciales", "Identity and credentials",
            "Account vincula la identidad del proveedor con la clave local. AuthorizationResult reúne la identidad validada y sus credenciales.",
            "Account links the provider identity to its local key. AuthorizationResult carries the verified identity and its credentials.");
    private static final Figure MAIL = new Figure("uml-model-2", "Carpetas y contenido", "Mailboxes and content",
            "InboxPage contiene encabezados y un cursor de continuación. RemoteMailId identifica el mensaje por carpeta y generación. MailPresentation contiene el resultado saneado que muestra el lector.",
            "InboxPage contains headers and a continuation cursor. RemoteMailId identifies a message within a folder and generation. MailPresentation holds the sanitized result shown in the reader.");
    private static final Figure OUTBOX = new Figure("uml-model-3", "Modelos de envío", "Submission models",
            "ComposeRequest contiene destinatarios y texto. OutboxMessage conserva el intento y SendResult comunica su estado.",
            "ComposeRequest carries recipients and text. OutboxMessage preserves the attempt and SendResult reports its state.");
    private static final Figure READ = new Figure("lectura-y-cache-1", "Del buzón al lector", "From mailbox to reader",
            "La apertura busca el cuerpo en caché, lo recupera por IMAP si hace falta y prepara el texto o HTML antes de cargar imágenes externas.",
            "Opening a message checks the cached body, fetches it via IMAP if needed, and prepares the text or HTML before loading external images.");
    private static final Figure SEND = new Figure("envio-y-recuperacion-1", "Envío y registro local", "Sending and local recording",
            "El intento se guarda antes de SMTP. Tras la aceptación del proveedor se registra la copia local. Si la entrega es incierta, se conserva el estado para su revisión.",
            "Evermail records the attempt before SMTP. After provider acceptance it records a local sent copy. An uncertain delivery remains available for review.");

    private static void addFigures(Document doc, String path, String assets, boolean es) {
        if (!path.startsWith(PACKAGE_PATH) || !(doc.body().hasClass("class-declaration-page") || doc.body().hasClass("package-declaration-page"))) return;
        String pkg = path.substring(PACKAGE_PATH.length(), path.lastIndexOf('/') + 1);
        String type = path.substring(path.lastIndexOf('/') + 1).split("[.]")[0];
        List<Figure> figures = switch (pkg) {
            case "dao/", "repository/" -> List.of(DATABASE);
            case "model/" -> switch (type) {
                case "package-summary" -> List.of(IDENTITY, MAIL, OUTBOX);
                case "Account", "AccountStatus", "AvatarPhoto", "AuthorizationResult", "Identity", "OAuthProvider", "OAuthCredentials", "CryptoContext", "StartupResult", "StartupStatus" -> List.of(IDENTITY);
                case "ComposeRequest", "OutboxMessage", "SendResult", "DeliveryState" -> List.of(OUTBOX);
                default -> List.of(MAIL);
            };
            default -> switch (type) {
                case "MailPresenter" -> List.of(READ, SEND);
                case "MailPresentationService", "InboxService", "SafeMailBody" -> List.of(READ);
                case "MailSendService" -> List.of(SEND);
                default -> List.of();
            };
        };
        if (figures.isEmpty()) return;
        Element group = new Element("div").addClass("evermail-figures");
        for (Figure fig : figures) {
            String title = es ? fig.titleEs() : fig.titleEn();
            String image = assets + (es ? "" : "en-") + fig.asset() + ".svg";
            Element details = group.appendElement("details");
            details.appendElement("summary").text((es ? "Diagrama · " : "Diagram · ") + title);
            Element figure = details.appendElement("figure");
            figure.appendElement("figcaption").text(es ? fig.summaryEs() : fig.summaryEn());
            figure.appendElement("a").attr("href", image).text(es ? "Abrir diagrama a tamaño completo" : "Open full-size diagram");
            figure.appendElement("img").attr("src", image).attr("alt", title).attr("loading", "lazy");
        }
        doc.selectFirst("main .header").after(group);
    }
}
