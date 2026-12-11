package com.juanpablo.evermail.ui;

import com.juanpablo.evermail.config.AppConstants;
import com.juanpablo.evermail.model.MailPresentation;
import com.juanpablo.evermail.presentation.MailViewState.BodyMode;
import com.juanpablo.evermail.util.HtmlMail;
import java.net.URI;
import java.util.function.Consumer;
import javafx.animation.PauseTransition;
import javafx.concurrent.Worker;
import javafx.scene.control.TextArea;
import javafx.scene.layout.StackPane;
import javafx.scene.web.WebView;
import javafx.util.Duration;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.events.EventListener;
import org.w3c.dom.events.EventTarget;

/** Renders only the sanitized document prepared by the backend. No session or credentials enter this view. */
public final class SafeMailBody extends StackPane {
    private final TextArea text = new TextArea();
    private final PauseTransition timeout = new PauseTransition(Duration.millis(AppConstants.CONTENT_BUDGET.toMillis()));
    private final Consumer<URI> openLink;
    private final Consumer<String> notice;
    private WebView web;
    private EventTarget linkDocument;
    private EventListener linkListener;
    private MailPresentation current;
    private BodyMode mode;
    private boolean htmlActive;

    public SafeMailBody(Consumer<URI> openLink, Consumer<String> notice) {
        this.openLink = openLink; this.notice = notice;
        setMinSize(0, 0);
        text.setEditable(false); text.setWrapText(true); text.getStyleClass().add("reader-text");
        timeout.setOnFinished(e -> fallback());
        getChildren().setAll(text);
    }

    private void initializeWebView() {
        WebView renderer = new WebView();
        web = renderer;
        renderer.setMinSize(0, 0); renderer.setContextMenuEnabled(false);
        var engine = renderer.getEngine();
        engine.setJavaScriptEnabled(false);
        engine.setCreatePopupHandler(features -> null);
        engine.setConfirmHandler(message -> false);
        engine.setPromptHandler(prompt -> null);
        engine.locationProperty().addListener((o, old, location) -> {
            if (web == renderer && location != null && !location.isEmpty() && !location.equals("about:blank")) fallback();
        });
        engine.getLoadWorker().stateProperty().addListener((o, old, state) -> {
            if (web != renderer || !htmlActive) return;
            if (state == Worker.State.SUCCEEDED) {
                timeout.stop(); updateBody(); attachLinks(); getChildren().setAll(renderer);
            } else if (state == Worker.State.FAILED) fallback();
        });
    }

    /** Updates the DOM in place for another HTML snapshot of the same mail ID. A new message or mode resets the renderer. */
    public void show(MailPresentation presentation, BodyMode requestedMode) {
        if (current == presentation && mode == requestedMode) return;
        if (current != null && presentation != null && htmlActive && mode == BodyMode.HTML
                && requestedMode == BodyMode.HTML && presentation.getDocument() != null
                && current.getContent().getMailId().equals(presentation.getContent().getMailId())) {
            current = presentation;
            if (web.getEngine().getLoadWorker().getState() == Worker.State.SUCCEEDED) updateBody();
            return;
        }
        boolean formatted = presentation != null && requestedMode == BodyMode.HTML && presentation.getDocument() != null;
        resetPage(!formatted);
        current = presentation; mode = requestedMode;
        if (presentation == null) return;
        text.setText(presentation.getContent().getPlainText());
        if (formatted) {
            if (web == null) initializeWebView();
            htmlActive = true;
            timeout.playFromStart();
            web.getEngine().loadContent(presentation.getDocument(), "text/html");
        }
    }

    private void updateBody() {
        var doc = web.getEngine().getDocument();
        if (doc == null || current == null || current.getBody() == null) return;
        Node body = doc.getElementsByTagName("body").item(0);
        if (body != null) patch(body, current.getBody());
    }

    /** Patch the existing document; no navigation, JavaScript or full-page reload per batch. */
    private void patch(Node node, MailPresentation.DisplayNode desired) {
        var pending = new java.util.ArrayDeque<DomPatch>();
        pending.add(new DomPatch(node, desired));
        while (!pending.isEmpty()) {
            var next = pending.removeFirst();
            patchNode(next.node(), next.desired(), pending);
        }
    }
    private record DomPatch(Node node, MailPresentation.DisplayNode desired) { }
    private void patchNode(Node node, MailPresentation.DisplayNode desired, java.util.ArrayDeque<DomPatch> pending) {
        if (desired.tag() == null) {
            if (!java.util.Objects.equals(node.getNodeValue(), desired.text())) node.setNodeValue(desired.text());
            return;
        }
        Element element = (Element) node;
        var attrs = element.getAttributes();
        for (int i = attrs.getLength() - 1; i >= 0; i--) {
            String name = attrs.item(i).getNodeName();
            if (!desired.attributes().containsKey(name)) element.removeAttribute(name);
        }
        desired.attributes().forEach((name, value) -> {
            if (!value.equals(element.getAttribute(name))) element.setAttribute(name, value);
        });
        int index = 0;
        for (var child : desired.children()) {
            Node existing = node.getChildNodes().item(index++);
            boolean matches = existing != null && (child.tag() == null
                    ? existing.getNodeType() == Node.TEXT_NODE
                    : existing instanceof Element && existing.getNodeName().equalsIgnoreCase(child.tag()));
            if (!matches) {
                Node replacement = child.tag() == null ? node.getOwnerDocument().createTextNode(child.text())
                        : node.getOwnerDocument().createElement(child.tag());
                if (existing == null) node.appendChild(replacement); else node.replaceChild(replacement, existing);
                existing = replacement;
            }
            pending.addLast(new DomPatch(existing, child));
        }
        while (node.getChildNodes().getLength() > index) node.removeChild(node.getLastChild());
    }

    private void fallback() {
        releasePage(true);
        notice.accept("No se pudo mostrar el formato. Se muestra el texto disponible.");
    }

    private void attachLinks() {
        var doc = web.getEngine().getDocument();
        if (doc == null) return;
        detachLinks();
        java.util.UUID expected = current.getContent().getMailId();
        linkDocument = (EventTarget) doc;
        linkListener = event -> {
            event.preventDefault();
            if (!htmlActive || current == null || !current.getContent().getMailId().equals(expected) || doc != web.getEngine().getDocument()) return;
            Node node = event.getTarget() instanceof Node value ? value : null;
            while (node instanceof Element element) {
                String href = element.getAttribute("data-evermail-link");
                if (HtmlMail.safeLink(href)) { openLink.accept(URI.create(href)); return; }
                node = node.getParentNode();
            }
        };
        linkDocument.addEventListener("click", linkListener, true);
    }

    private void detachLinks() {
        if (linkDocument == null) return;
        linkDocument.removeEventListener("click", linkListener, true);
        linkDocument = null;
        linkListener = null;
    }

    public void clear() {
        resetPage(true);
    }

    private void resetPage(boolean releaseRenderer) {
        releasePage(releaseRenderer);
        current = null;
        mode = null;
        text.clear();
    }

    private void releasePage(boolean releaseRenderer) {
        htmlActive = false;
        timeout.stop();
        detachLinks();
        var previous = web;
        if (releaseRenderer) web = null;
        getChildren().setAll(text);
        if (previous != null) {
            var engine = previous.getEngine();
            engine.getLoadWorker().cancel();
            engine.load(null);
        }
    }
}
