package com.hashimjacobs.spacecase.update;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import com.hashimjacobs.spacecase.net.Http;

/**
 * Fetching a release's file, and refusing it unless it is exactly the file the manifest names.
 *
 * The SHA-256 is checked as the bytes arrive, into a {@code .part} file beside the target, and only
 * a match is moved onto the target name. A mismatch -- a truncated download, a proxy's error page,
 * or anything else -- is deleted and never reaches an installer.
 */
public final class Download {

    /** How long to wait for an answer to begin. The body then takes as long as it takes. */
    private static final Duration TIMEOUT = Duration.ofSeconds(20);

    /** Told as a file arrives. */
    public interface Progress {
        /** @param total the file's size in bytes, or -1 when the server gave no length */
        void at(long done, long total);
    }

    private Download() {
    }

    /**
     * The bytes at {@code url}, for {@code update.txt}. Follows GitHub's redirects. Bytes rather
     * than text because the list's signature is over exactly what was served.
     *
     * @param limit the most it may be; a list is a few hundred bytes, and whatever answers with
     *              far more is not one
     */
    static byte[] bytes(URI url, int limit) throws IOException {
        HttpClient http = client();
        try {
            HttpResponse<InputStream> response = http.send(HttpRequest.newBuilder(url).timeout(TIMEOUT).GET().build(),
                    HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream in = response.body()) {
                if (response.statusCode() != 200) {
                    throw new IOException("the update list answered " + response.statusCode());
                }
                byte[] served = in.readNBytes(limit + 1);
                if (served.length > limit) {
                    throw new IOException("the update list is too large to be one");
                }
                return served;
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", interrupted);
        } finally {
            Http.close(http);
        }
    }

    /**
     * Downloads {@code url} to {@code target}, checking it against {@code sha256}.
     *
     * @throws IOException if it could not be fetched or is not the file the manifest names
     */
    public static Path fetch(URI url, Path target, String sha256, Progress progress) throws IOException {
        return fetch(url, target, sha256, progress, TIMEOUT);
    }

    /** @param firstByte how long to wait for the download to begin; a test's is shorter */
    static Path fetch(URI url, Path target, String sha256, Progress progress, Duration firstByte)
            throws IOException {
        Files.createDirectories(target.toAbsolutePath().getParent());
        Path part = target.resolveSibling(target.getFileName() + ".part");
        HttpClient http = client();
        try {
            HttpResponse<InputStream> response = begin(http, url, firstByte);
            if (response.statusCode() != 200) {
                response.body().close();
                throw new IOException("the download answered " + response.statusCode());
            }
            long length = response.headers().firstValueAsLong("Content-Length").orElse(-1);
            MessageDigest digest = sha256();
            try (InputStream in = new DigestInputStream(response.body(), digest);
                 OutputStream out = Files.newOutputStream(part)) {
                byte[] buffer = new byte[64 * 1024];
                long done = 0;
                int read;
                while ((read = in.read(buffer)) >= 0) {
                    out.write(buffer, 0, read);
                    done += read;
                    progress.at(done, length > 0 ? length : -1);
                }
            }
            String got = HexFormat.of().formatHex(digest.digest());
            if (!got.equalsIgnoreCase(sha256)) {
                Files.deleteIfExists(part);
                throw new IOException("the download did not match its checksum, so it was thrown away");
            }
            Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
            return target;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            Files.deleteIfExists(part);
            throw new IOException("interrupted", interrupted);
        } catch (IOException failed) {
            Files.deleteIfExists(part);
            throw failed;
        } finally {
            Http.close(http);
        }
    }

    /**
     * Asks for {@code url} and waits only for the answer to start.
     *
     * Not {@link HttpRequest.Builder#timeout}: on a current JDK (seen on 27) that covers the body
     * too, so twenty seconds meant for a server that never answers became twenty seconds to finish
     * downloading the whole game, and an update on an ordinary connection ended part-way with
     * "closed".
     */
    private static HttpResponse<InputStream> begin(HttpClient http, URI url, Duration firstByte)
            throws IOException, InterruptedException {
        CompletableFuture<HttpResponse<InputStream>> answer = http.sendAsync(
                HttpRequest.newBuilder(url).GET().build(), HttpResponse.BodyHandlers.ofInputStream());
        try {
            return answer.get(firstByte.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException silent) {
            answer.cancel(true);
            throw new IOException("the download did not start", silent);
        } catch (ExecutionException failed) {
            Throwable cause = failed.getCause();
            if (cause instanceof IOException) {
                throw (IOException) cause;
            }
            throw new IOException("the download could not be started", cause);
        }
    }

    private static HttpClient client() {
        // GitHub answers a release download with a redirect to its file store.
        return HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofSeconds(10)).build();
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("every Java runtime has SHA-256", impossible);
        }
    }
}
