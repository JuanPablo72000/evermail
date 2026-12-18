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
    private static final Path DEPLOYMENT = Path.of("deployment.html");
    private static final Pattern SENTENCES = Pattern.compile("(?<=\\.) (?=[A-Z])");
    private final Map<String, String> spanish = new LinkedHashMap<>();
    private final Map<String, String> prefixes = new LinkedHashMap<>();
    private final Map<Path, Integer> typesByPackage = new TreeMap<>();

    public static void main(String[] args) throws IOException {
        Path output = Path.of(args[0]), tools = Path.of(args[1]), figures = Path.of(args[2]);
        var site = new ReferenceSite();
        site.loadTranslations(tools.resolve("api-es.tsv"));
        site.loadTranslations(tools.resolve("interface-es.tsv"));
        Path english = output.resolve("en");
        Path assets = output.resolve("evermail-assets");
        Path overview = output.resolve(MODULE).resolve("module-summary.html");
        // Snapshot the single doclet run before writing localized pages or shared resources.
        List<Path> originals;
        try (var paths = Files.walk(output)) {
            originals = paths.filter(Files::isRegularFile)
                    .filter(file -> !file.startsWith(english) && !file.startsWith(assets) && !file.equals(output.resolve(DEPLOYMENT)))
                    // Render the overview after counting all type pages, including non-static inner classes.
                    .sorted(Comparator.comparing(overview::equals)).toList();
        }
        for (Path file : originals) {
            Path relative = output.relativize(file);
            Path counterpart = english.resolve(relative);
            Files.createDirectories(counterpart.getParent());
            if (file.toString().endsWith(".html")) {
                Document doc = Jsoup.parse(Files.readString(file));
                if (doc.body().hasClass("class-declaration-page")) site.typesByPackage.merge(relative.getParent(), 1, Integer::sum);
                doc.outputSettings().prettyPrint(false);
                site.writePage(doc.clone(), relative, counterpart, false);
                site.writePage(doc, relative, file, true);
            } else if (Set.of("search.js", "search-page.js").contains(relative.toString())) {
                // Keep the skip link first and give each section permalink a single tab stop.
                String script = Files.readString(file).replace("    search.focus();", "")
                        .replace(" tabindex='0'\"", "\"");
                Files.writeString(counterpart, script);
                for (var entry : site.spanish.entrySet()) {
                    script = script.replace("\"" + entry.getKey() + "\"", "\"" + entry.getValue() + "\"");
                }
                Files.writeString(file, script.replace(">Go to search page</a>", ">Ver todos los resultados</a>"));
            } else {
                Files.copy(file, counterpart, REPLACE_EXISTING);
            }
        }
        String guide = Files.readString(tools.resolve(DEPLOYMENT)).replace("{{version}}", args[3]);
        for (boolean es : List.of(true, false)) {
            Document page = Jsoup.parse(guide);
            page.select(es ? "[lang=en]" : "[lang=es]").remove();
            page.title(page.selectFirst("h1").text() + " · Evermail " + args[3]);
            site.writePage(page, DEPLOYMENT, (es ? output : english).resolve(DEPLOYMENT), es);
        }
        Files.createDirectories(assets);
        Files.copy(tools.resolve("language.js"), assets.resolve("language.js"), REPLACE_EXISTING);
        // Gradle places the bundled fonts beside the generated stylesheet.
        String css = Files.readString(tools.resolve("evermail.css"));
        Files.writeString(assets.resolve("evermail.css"),
                css.replace("../../src/main/resources/com/juanpablo/evermail/fonts/", "fonts/"));
        Files.copy(figures.resolve("ventana-correo.png"), assets.resolve("ventana-correo.png"), REPLACE_EXISTING);
        Files.copy(figures.resolve("adjuntos-arrastrar.png"), assets.resolve("adjuntos-arrastrar.png"), REPLACE_EXISTING);
        Map<String, String> figureLabels = readPairs(tools.resolve("figures-en.tsv"));
        for (Figure figure : List.of(DATABASE, IDENTITY, MAIL, OUTBOX, READ, SEND)) {
            String name = figure.asset() + ".svg";
            String source = Files.readString(figures.resolve(name));
            Files.writeString(assets.resolve(name), fullSizeFigure(source, figure, true));
            // Match whole SVG text labels, preserving Mermaid's geometry, attributes and code identifiers.
            for (var label : figureLabels.entrySet()) {
                source = source.replace(">" + label.getKey() + "<", ">" + label.getValue() + "<");
            }
            Files.writeString(assets.resolve("en-" + name), fullSizeFigure(source, figure, false));
        }
    }

    // Keep the inline preview responsive. Opening the SVG itself reveals its native detail, even on a phone.
    private static String fullSizeFigure(String source, Figure figure, boolean es) throws IOException {
        int end = source.indexOf('>') + 1;
        Element svg = Jsoup.parse(source.substring(0, end), Parser.xmlParser()).selectFirst("svg");
        if (svg == null) throw new IOException("Missing SVG root: " + figure.asset());
        String[] box = svg.attr("viewBox").trim().split("\\s+");
        if (box.length != 4) throw new IOException("Missing SVG viewBox: " + figure.asset());
        svg.attr("width", box[2]).attr("height", box[3]).attr("xml:lang", es ? "es" : "en")
                .attr("aria-labelledby", "figure-title").attr("aria-describedby", "figure-description")
                .attr("aria-roledescription", es ? "diagrama" : "diagram");
        svg.appendElement("title").attr("id", "figure-title").text(es ? figure.titleEs() : figure.titleEn());
        svg.appendElement("desc").attr("id", "figure-description").text(es ? figure.summaryEs() : figure.summaryEn());
        String opening = svg.outerHtml();
        return opening.substring(0, opening.lastIndexOf("</svg>")) + source.substring(end);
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
        // The JDK doclet prefixes parameter and exception descriptions with a dash.
        if (text.startsWith("- ")) return "- " + translate(text.substring(2));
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
            Element search = doc.selectFirst(".nav-list-search");
            if (search != null) {
                search.attr("role", "search");
                search.selectFirst("a").text(es ? "Búsqueda" : "Search");
                bar.appendChild(search);
            }
            bar.appendElement("a").addClass("evermail-language")
                    .attr("lang", es ? "en" : "es").attr("hreflang", es ? "en" : "es")
                    .attr("href", root + (es ? "en/" : "../") + path).text(es ? "English" : "Español");
            String searchLabel = es ? "Buscar clases o métodos" : "Search classes or methods";
            doc.select("#search-input, #page-search-input").attr("aria-label", searchLabel).attr("placeholder", searchLabel);
            String clear = es ? "Limpiar búsqueda" : "Clear search";
            doc.select("#reset-button, #page-search-reset").attr("aria-label", clear).attr("title", clear);
            doc.select("#page-search-reset").attr("value", es ? "Limpiar" : "Clear");
            doc.select("#page-search-notify").attr("role", "status");
            if (!relative.equals(DEPLOYMENT)) prepareNavigation(doc, root, path, es);
            if (path.endsWith("/module-summary.html")) addOverview(doc, root, es);
            if (path.equals(PACKAGE_PATH + "install/WindowsInstallation.html")
                    || path.equals(PACKAGE_PATH + "install/package-summary.html")) {
                main.selectFirst(".header").appendElement("p").appendElement("a")
                        .attr("href", root + DEPLOYMENT).text(es ? "Guía de instalación y despliegue" : "Installation and deployment guide");
            }
            addFigures(doc, path, assets, es);
            if (path.equals(PACKAGE_PATH + "ui/MailWindow.html") || path.equals(PACKAGE_PATH + "ui/package-summary.html")) {
                addWindowPreview(doc, assets, es);
            }
            if (path.equals(PACKAGE_PATH + "ui/ComposeController.html")) addAttachmentPreview(doc, assets, es);
        }
        Files.writeString(destination, doc.outerHtml());
    }

    private static void prepareNavigation(Document doc, String root, String path, boolean es) {
        doc.select(".flex-header > nav").attr("aria-label", es ? "Navegación de la API" : "API navigation");
        doc.selectFirst("#navbar-toggle-button").attr("aria-label", es ? "Menú de navegación" : "Navigation menu")
                .appendElement("span").addClass("evermail-menu-label")
                .text(es ? "Menú" : "Menu");
        // On pages without a particular class or package, the doclet leaves the tab as plain text.
        for (Element item : doc.select("#navbar-top-firstrow > li:not(:has(a)):not(.nav-bar-cell1-rev)")) {
            String index = switch (item.text()) {
                case "Paquete", "Package" -> "allpackages-index.html";
                case "Clase", "Class" -> "allclasses-index.html";
                default -> null;
            };
            if (index == null) continue;
            String label = index.startsWith("allpackages") ? (es ? "Paquetes" : "Packages") : (es ? "Tipos" : "Types");
            item.empty();
            if (index.equals(path)) item.addClass("nav-bar-cell1-rev").text(label);
            else item.appendElement("a").attr("href", root + index).text(label);
        }
        doc.select(".nav-bar-cell1-rev").attr("aria-current", "page");
        for (Element list : doc.select("ul.sub-nav-list")) {
            if (list.select("a").isEmpty()) list.remove();
            else {
                list.select("li:not(:first-child):not(:has(a))").remove();
                list.select("li:has(a)").forEach(item -> item.textNodes().forEach(TextNode::remove));
            }
        }
        doc.select(".sub-nav-list-small > li:not(:has(a)), .sub-nav-list-small ul > li:not(:has(a))").remove();
        for (Element tabs : doc.select(".table-tabs[role=tablist]")) {
            Element section = tabs.closest("section, main");
            Element heading = section.selectFirst("h1, h2, h3");
            if (heading != null) tabs.attr("aria-label", heading.text());
        }
    }

    private void addOverview(Document doc, String root, boolean es) {
        Element hero = doc.selectFirst("main .header").addClass("evermail-hero");
        Element intro = hero.appendElement("div").addClass("evermail-intro");
        Element signature = doc.selectFirst("main .module-signature");
        intro.appendChild(signature);
        String title = es ? "Referencia de la API" : "Java API reference";
        Element heading = hero.selectFirst("h1");
        heading.text(title).removeAttr("title");
        intro.appendChild(heading);
        doc.title(doc.title().replace(MODULE + " (", title + " · ").replaceFirst(" — [^)]+\\)$", ""));
        intro.appendElement("p").text(es
                ? "Sigue el recorrido de un correo por Evermail o consulta los paquetes, las clases y los métodos que lo hacen posible."
                : "Trace a message through Evermail or look up the packages, classes and methods behind each step.");
        Element actions = intro.appendElement("div").addClass("evermail-actions");
        actions.appendElement("a").attr("href", root + "allclasses-index.html")
                .text(es ? "Consultar tipos" : "Browse types");
        actions.appendElement("a").attr("href", "#packages-summary").text(es ? "Ver paquetes" : "Browse packages");
        actions.appendElement("a").attr("href", root + DEPLOYMENT)
                .text(es ? "Instalación y despliegue" : "Installation and deployment");
        addPackageChart(hero, root, es);
        addRoutes(hero, root, es);
    }

    private void addPackageChart(Element hero, String root, boolean es) {
        var largestPackages = typesByPackage.entrySet().stream()
                .sorted(Map.Entry.<Path, Integer>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                .limit(5).toList();
        Element chart = hero.appendElement("figure").addClass("evermail-chart");
        Element caption = chart.appendElement("figcaption");
        caption.appendElement("h2").text(es ? "Tipos por paquete" : "Types by package");
        caption.appendElement("p").text(es ? "Los cinco paquetes con más tipos documentados."
                : "The five packages with the most documented types.");
        Element bars = chart.appendElement("ol");
        int maximum = largestPackages.getFirst().getValue();
        for (var pkg : largestPackages) {
            String path = pkg.getKey().toString().replace('\\', '/');
            String name = pkg.getKey().getFileName().toString();
            Element row = bars.appendElement("li").appendElement("a").attr("href", root + path + "/package-summary.html")
                    .attr("aria-label", name + ", " + pkg.getValue() + (es ? " tipos documentados" : " documented types"));
            row.appendElement("code").text(name);
            Element track = row.appendElement("span").addClass("evermail-track").attr("aria-hidden", "true");
            if (pkg.getValue() == maximum) track.addClass("maximum");
            track.appendElement("span").attr("style", "width:" + Math.round(100.0 * pkg.getValue() / maximum) + "%");
            row.appendElement("strong").text(pkg.getValue().toString());
        }
    }

    private static void addRoutes(Element hero, String root, boolean es) {
        Element nav = new Element("nav").addClass("evermail-routes")
                .attr("aria-labelledby", "code-routes");
        nav.appendElement("h2").attr("id", "code-routes").text(es ? "Explorar el código" : "Explore the code");
        var targets = List.of("service/InboxService", "service/MailSendService", "model/package-summary",
                "repository/package-summary", "util/AttachmentDownloads", "service/AvatarService",
                "service/ImageProxySessions", "install/WindowsInstallation");
        var labels = es ? List.of("Leer un correo", "Enviar un mensaje", "Modelos de correo", "Almacenamiento local",
                "Descargar adjuntos", "Fotos de Google", "Imágenes y logotipos", "Instalar y desinstalar")
                : List.of("Read a message", "Send a message", "Mail models", "Local storage",
                "Download attachments", "Google photos", "Images and logos", "Install and uninstall");
        var descriptions = es ? List.of("De la caché o IMAP al cuerpo que muestra el lector.",
                "De la selección de archivos a la entrega por SMTP.", "Cómo se relacionan carpetas, mensajes y destinatarios.",
                "Persistencia, límites de caché y migración al esquema 7.",
                "Cómo se comprueban y guardan los PDF y las imágenes en Descargas.",
                "La foto de la cuenta en la barra lateral y las fotos de los remitentes.",
                "Sesiones de Azure para imágenes externas y logotipos BIMI.",
                "Configuración de Windows y borrado opcional de datos locales.")
                : List.of("From the cache or IMAP to the body shown in the reader.",
                "From selecting files to SMTP delivery.", "How folders, messages and recipients fit together.",
                "Persistence, cache limits and migration to schema 7.",
                "How PDFs and images are checked and saved in Downloads.",
                "The account photo in the sidebar and sender photos.",
                "Azure sessions for external images and BIMI logos.",
                "Windows setup and optional removal of local data.");
        Element list = nav.appendElement("ul");
        for (int i = 0; i < targets.size(); i++) {
            String target = targets.get(i);
            String id = "route-" + i;
            Element card = list.appendElement("li").appendElement("a").addClass("evermail-route")
                    .attr("href", root + PACKAGE_PATH + target + ".html")
                    .attr("aria-labelledby", id).attr("aria-describedby", id + "-description");
            card.appendElement("code").text(target.endsWith("/package-summary")
                    ? target.substring(0, target.indexOf('/')) : target.substring(target.indexOf('/') + 1));
            card.appendElement("span").addClass("evermail-route-title").attr("id", id).text(labels.get(i));
            card.appendElement("p").attr("id", id + "-description").text(descriptions.get(i));
        }
        hero.after(nav);
    }

    private record Figure(String asset, String titleEs, String titleEn, String summaryEs, String summaryEn) {}
    private static final Figure DATABASE = new Figure("er-diagram-1", "Tablas principales de SQLite", "Core SQLite tables",
            "La cuenta posee los mensajes, los cursores por carpeta, las fotos y los intentos de envío. Cada destinatario pertenece a un mensaje o a un intento. Fuera del diagrama, account_archive y archived_mail conservan las cuentas y los mensajes migrados.",
            "An account owns messages, per-folder cursors, photos and send attempts. Each recipient belongs to a message or an attempt. Two additional tables, account_archive and archived_mail, preserve migrated accounts and messages.");
    private static final Figure IDENTITY = new Figure("uml-model-1", "Identidad y credenciales", "Identity and credentials",
            "Account vincula la identidad del proveedor con la clave local. OAuthCredentials mantiene en memoria la prueba de identidad que permite solicitar una sesión del proxy.",
            "Account links the provider identity to its local key. OAuthCredentials keeps the identity proof used to request a proxy session in memory.");
    private static final Figure MAIL = new Figure("uml-model-2", "Carpetas y contenido", "Mailboxes and content",
            "InboxPage contiene encabezados y un cursor de continuación. RemoteMailId identifica el mensaje por carpeta y generación. MailContent incluye la lista de adjuntos. MailPresentation prepara una copia del DOM solo cuando el lector necesita actualizarlo.",
            "InboxPage contains headers and a continuation cursor. RemoteMailId identifies a message within a folder and generation. MailContent lists attachments. MailPresentation prepares a DOM snapshot only when the reader needs an update.");
    private static final Figure OUTBOX = new Figure("uml-model-3", "Modelos de envío", "Submission models",
            "ComposeRequest incluye las rutas de los adjuntos. OutboxMessage conserva la huella de los archivos para comprobar los reintentos y SendResult comunica el estado.",
            "ComposeRequest includes attachment paths. OutboxMessage keeps the file fingerprint for retry checks and SendResult reports the outcome.");
    private static final Figure READ = new Figure("lectura-y-cache-1", "Del buzón al lector", "From mailbox to reader",
            "La apertura busca el cuerpo en caché, lo recupera por IMAP si hace falta y prepara el texto o HTML antes de cargar imágenes externas.",
            "Opening a message checks the cached body, fetches it via IMAP if needed, and prepares the text or HTML before loading external images.");
    private static final Figure SEND = new Figure("envio-y-recuperacion-1", "Envío y registro local", "Sending and local recording",
            "El intento se guarda antes de SMTP. Tras la aceptación del proveedor se registra la copia local. Si la entrega es incierta, se conserva el estado para su revisión.",
            "Evermail records the attempt before SMTP. After provider acceptance it records a local sent copy. An uncertain delivery remains available for review.");

    private static void addWindowPreview(Document doc, String assets, boolean es) {
        Element group = new Element("div").addClass("evermail-figures");
        String title = es ? "Captura · Ventana de correo" : "Screenshot · Mail window";
        addIllustration(group, title, assets + "ventana-correo.png",
                es ? "Vista de prueba con una sesión local simulada. Desde la barra lateral se elige la carpeta. En el centro se busca o selecciona el correo y, a la derecha, se redacta un mensaje."
                        : "Test view with a simulated local session. Choose a folder in the sidebar, search or select mail in the middle, and compose a message on the right.",
                es ? "Bandeja de entrada con una fila seleccionada y el editor abierto." : "Inbox with a selected row and the composer open.",
                es ? "Ampliar captura" : "Open full-size screenshot");
        doc.selectFirst("main .header").after(group);
    }

    private static void addAttachmentPreview(Document doc, String assets, boolean es) {
        Element group = new Element("div").addClass("evermail-figures");
        addIllustration(group, es ? "Captura · Arrastrar archivos" : "Screenshot · Drag files",
                assets + "adjuntos-arrastrar.png",
                es ? "El rectángulo completo se resalta cuando puede recibir los archivos del arrastre. Al soltarlos, aparecen en el borrador."
                        : "The entire rectangle highlights when it can accept the dragged files. Dropping them adds them to the draft.",
                es ? "Rectángulo de adjuntos resaltado con el botón Adjuntar y el texto Suelta archivos aquí."
                        : "Highlighted attachment rectangle with the Adjuntar button and drop hint.",
                es ? "Ampliar captura" : "Open full-size screenshot");
        group.selectFirst("details").attr("open", "");
        doc.selectFirst("main .class-description").after(group);
    }

    private static void addIllustration(Element group, String title, String image, String caption, String alt, String link) {
        Element details = group.appendElement("details");
        details.appendElement("summary").text(title);
        Element figure = details.appendElement("figure");
        figure.appendElement("figcaption").text(caption);
        figure.appendElement("a").attr("href", image).text(link);
        figure.appendElement("img").attr("src", image).attr("alt", alt).attr("loading", "lazy");
    }

    private static void addFigures(Document doc, String path, String assets, boolean es) {
        if (!path.startsWith(PACKAGE_PATH) || !(doc.body().hasClass("class-declaration-page") || doc.body().hasClass("package-declaration-page"))) return;
        String pkg = path.substring(PACKAGE_PATH.length(), path.lastIndexOf('/') + 1);
        String type = path.substring(path.lastIndexOf('/') + 1).split("[.]")[0];
        List<Figure> figures = switch (pkg) {
            case "dao/", "repository/" -> List.of(DATABASE);
            case "model/" -> switch (type) {
                case "package-summary" -> List.of(IDENTITY, MAIL, OUTBOX);
                case "Account", "AccountStatus", "AvatarPhoto", "AuthorizationResult", "Identity", "OAuthProvider", "OAuthCredentials", "CryptoContext", "StartupResult", "StartupStatus" -> List.of(IDENTITY);
                case "AttachmentFormat", "ComposeRequest", "OutboxMessage", "SendResult", "DeliveryState" -> List.of(OUTBOX);
                default -> List.of(MAIL);
            };
            default -> switch (type) {
                case "MailPresenter" -> List.of(READ, SEND);
                case "AttachmentDownloads", "MailPresentationService", "InboxService", "SafeMailBody" -> List.of(READ);
                case "MailSendService" -> List.of(SEND);
                default -> List.of();
            };
        };
        if (figures.isEmpty()) return;
        Element group = new Element("div").addClass("evermail-figures");
        for (Figure fig : figures) {
            String title = es ? fig.titleEs() : fig.titleEn();
            String image = assets + (es ? "" : "en-") + fig.asset() + ".svg";
            addIllustration(group, (es ? "Diagrama · " : "Diagram · ") + title, image,
                    es ? fig.summaryEs() : fig.summaryEn(), title,
                    es ? "Abrir diagrama a tamaño completo" : "Open full-size diagram");
        }
        doc.selectFirst("main .header").after(group);
    }
}
