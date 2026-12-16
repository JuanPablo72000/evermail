package com.juanpablo.evermail.service;

import com.juanpablo.evermail.config.Deadline;
import com.juanpablo.evermail.exception.*;
import com.juanpablo.evermail.model.*;
import com.juanpablo.evermail.util.HtmlMail;
import com.juanpablo.evermail.config.AppConstants;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import com.juanpablo.evermail.config.EnvConfig;

/** Produces the initial safe document and resolves external resources in bounded batches for the reader. */
public final class MailPresentationService implements AutoCloseable {
    private record DownloadedImages(Map<String, String> images, boolean proxyDenied) { }
    private record ImageResult(String url, ImageProxyClient.Download download) { }
    private final Supplier<ImageProxyClient> images;
    private final ThreadPoolExecutor pool = new ThreadPoolExecutor(3, 3, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(24), Thread.ofPlatform().daemon().name("evermail-images-", 0).factory());
    public MailPresentationService() { this(() -> new ImageProxyClient(new EnvConfig())); }
    public MailPresentationService(ImageProxyClient images) {
        this(() -> images);
    }
    private MailPresentationService(Supplier<ImageProxyClient> images) {
        this.images = images;
        pool.allowCoreThreadTimeOut(true);
    }
    @Override public void close() {
        pool.shutdownNow();
        try {
            if (!pool.awaitTermination(10, TimeUnit.SECONDS)) throw new IllegalStateException("Image workers did not stop");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while stopping image workers", interrupted);
        }
    }
    /** Builds the first displayable body while keeping external image references inert. Embedded, validated MIME images may already be present. */
    public MailPresentation prepareInitial(MailContent content, Deadline deadline) throws EvermailException {
        deadline.check();
        return content.getHtml() == null ? new MailPresentation(content, null)
                : render(content, new DownloadedImages(Map.of(), false), deadline, false);
    }

    /** A local update may replace an existing DOM, even when the image bytes came from cache. */
    public MailPresentation prepareWithoutImages(MailContent content, Deadline deadline) throws EvermailException {
        deadline.check();
        return content.getHtml() == null ? new MailPresentation(content, null)
                : render(content, new DownloadedImages(Map.of(), false), deadline, true);
    }
    public MailPresentation prepare(MailContent content, Deadline deadline) throws EvermailException {
        return prepare(content, deadline, ignored -> {});
    }
    public MailPresentation prepare(MailContent content, Deadline deadline,
                                    java.util.function.Consumer<MailPresentation> progress) throws EvermailException {
        return prepare(content, deadline, progress, images.get());
    }

    public MailPresentation prepare(MailContent content, Deadline deadline,
                                    java.util.function.Consumer<MailPresentation> progress,
                                    ImageProxyClient authenticated) throws EvermailException {
        deadline.check();
        if (content.getHtml() == null) return new MailPresentation(content, null);
        try {
            // Bound all image downloads together and leave time to render the text on failure.
            long budget = Math.min(15000, deadline.remainingMillis() - 1000L);
            Deadline imageDeadline = Deadline.after(java.time.Duration.ofMillis(Math.max(1, budget)));
            // Read the profile on the image worker after backend initialization, not when constructing the window.
            ImageProxyClient proxy = budget > 0 ? authenticated : null;
            DownloadedImages downloaded = proxy != null && proxy.configured()
                    ? downloadImages(proxy, content.getHtml(), imageDeadline, deadline, partial -> {
                        try { progress.accept(render(content, new DownloadedImages(partial, false), deadline, true)); }
                        catch (EvermailException failure) { throw new CompletionException(failure); }
                    }) : new DownloadedImages(Map.of(), false);
            return render(content, downloaded, deadline, true);
        } catch (EvermailException e) { throw e; }
        catch (Exception e) {
            throw new MailFetchException(ErrorCode.IMAP_FETCH_FAILED, "Cannot prepare message for display", e);
        }
    }

    private MailPresentation render(MailContent content, DownloadedImages downloaded, Deadline deadline, boolean patch) throws EvermailException {
        try {
            var safe = HtmlMail.sanitize(content.getHtml(), cid -> null,
                    downloaded.images()::get,
                    false, deadline);
            deadline.check();
            boolean blocked = safe.blockedRemoteImages()
                    || (content.isBlockedRemoteImages() && content.missingResources());
            var displayed = content.withBlockedImages(blocked);
            String document = HtmlMail.document(safe.html());
            return patch ? new MailPresentation(displayed, document, downloaded.proxyDenied())
                    : MailPresentation.initial(displayed, document);
        } catch (EvermailException e) { throw e; }
        catch (Exception e) {
            throw new MailFetchException(ErrorCode.IMAP_FETCH_FAILED, "Cannot prepare message for display", e);
        }
    }

    private DownloadedImages downloadImages(ImageProxyClient proxy, String html, Deadline imageDeadline, Deadline deadline,
                                            java.util.function.Consumer<Map<String, String>> progress) throws Exception {
        Set<String> urls = new LinkedHashSet<>();
        // Discover only resources accepted by the same sanitizer, including CSS backgrounds.
        HtmlMail.sanitize(html, cid -> null, url -> {
            if (urls.size() < 24) urls.add(url);
            return null;
        }, false, deadline);
        if (urls.isEmpty()) return new DownloadedImages(Map.of(), false);
        CompletionService<ImageResult> completed = new ExecutorCompletionService<>(pool);
        List<Future<ImageResult>> pending = new ArrayList<>();
        Map<String, String> result = new HashMap<>();
        AtomicInteger retainedChars = new AtomicInteger();
        int limit = AppConstants.MAX_INLINE_TOTAL_BYTES * 4 / 3;
        int published = 0;
        long lastPublished = System.nanoTime();
        try {
            for (String url : urls) pending.add(completed.submit(() -> {
                if (retainedChars.get() >= limit) return new ImageResult(url, ImageProxyClient.UNAVAILABLE);
                var download = proxy.fetch(url, imageDeadline);
                String data = download.data();
                if (data == null) return new ImageResult(url, download);
                int previous;
                do {
                    previous = retainedChars.get();
                    if (data.length() > limit - previous) return new ImageResult(url, ImageProxyClient.UNAVAILABLE);
                } while (!retainedChars.compareAndSet(previous, previous + data.length()));
                return new ImageResult(url, download);
            }));
            for (int i = 0; i < pending.size();) {
                deadline.check();
                Future<ImageResult> ready = completed.poll(Math.min(150, imageDeadline.remainingMillis()), TimeUnit.MILLISECONDS);
                if (ready == null) {
                    if (result.size() > published) {
                        progress.accept(Map.copyOf(result));
                        published = result.size(); lastPublished = System.nanoTime();
                    }
                    continue;
                }
                i++;
                try {
                    var image = ready.get();
                    if (image.download().denied()) return new DownloadedImages(result, true);
                    if (image.download().data() != null) result.put(image.url(), image.download().data());
                } catch (ExecutionException failedImage) {
                    deadline.check(); // One bad resource must not discard other completed images.
                }
                if (result.size() > published && (result.size() - published >= 3
                        || System.nanoTime() - lastPublished >= TimeUnit.MILLISECONDS.toNanos(150))) {
                    progress.accept(Map.copyOf(result));
                    published = result.size();
                    lastPublished = System.nanoTime();
                }
            }
        } catch (RejectedExecutionException busy) {
            // Cancelled requests still unwinding may temporarily occupy the shared bounded pool.
        } catch (com.juanpablo.evermail.exception.SessionException expired) {
            deadline.check(); // Preserve cancellation/outer timeout, tolerate only the image budget expiring.
        } catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt();
            deadline.check();
        } finally {
            pending.forEach(task -> task.cancel(true));
            pool.purge();
        }
        return new DownloadedImages(result, false);
    }
}
