package com.hashimjacobs.spacecase.update;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The release path end to end against a local server: check, download, refuse a bad list or file. */
class UpdatesTest {

    @TempDir
    Path dir;

    private HttpServer server;
    private final Map<String, byte[]> files = new ConcurrentHashMap<>();
    /** Paths served without a length, as a server that compresses or streams would. */
    private final Set<String> unsized = ConcurrentHashMap.newKeySet();
    /** Paths whose body arrives in pieces over a second and a half, as a large file on a slow line does. */
    private final Set<String> slow = ConcurrentHashMap.newKeySet();
    private URI list;

    private static KeyPair releaseKey;

    @BeforeAll
    static void makeKey() throws GeneralSecurityException {
        releaseKey = SignedTest.pair();
    }

    @BeforeEach
    void serve() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] body = files.get(exchange.getRequestURI().getPath());
            if (body == null) {
                exchange.sendResponseHeaders(404, -1);
            } else {
                exchange.sendResponseHeaders(200, unsized.contains(exchange.getRequestURI().getPath()) ? 0 : body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    if (slow.contains(exchange.getRequestURI().getPath())) {
                        for (byte piece : body) {
                            out.write(piece);
                            out.flush();
                            pause(1500 / body.length);
                        }
                    } else {
                        out.write(body);
                    }
                }
            }
            exchange.close();
        });
        server.start();
        list = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/latest/update.txt");
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private Updates jarAt(Path jar) {
        return new Updates(new Installation(Installation.Kind.JAR, "jar-linux", jar), list,
                List.of(releaseKey.getPublic()));
    }

    /** Publishes {@code body} as the update list, signed as the release workflow signs it. */
    private void publish(String body) throws GeneralSecurityException {
        files.put("/latest/update.txt", (body + SignedTest.signatureLine(body, releaseKey))
                .getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void theSameVersionIsNoOffer() throws Exception {
        publish("version 0.1\n");
        assertTrue(jarAt(dir.resolve("game.jar")).check().isEmpty());
    }

    @Test
    void aNewerReleaseIsDownloadedAndChecked() throws Exception {
        byte[] jar = "the new game".getBytes(StandardCharsets.UTF_8);
        files.put("/latest/space-case-linux.jar", jar);
        publish("version 999.0\nnote First thing\nnote Second thing\njar-linux space-case-linux.jar " + sha(jar) + "\n");

        Updates updates = jarAt(dir.resolve("game.jar"));
        Updates.Offer offer = updates.check().orElseThrow();
        assertEquals("Update to 999.0", offer.headline());
        assertTrue(offer.installable());
        assertEquals(List.of("First thing", "Second thing"), offer.notes());
        assertTrue(updates.known().isPresent());

        long[] last = new long[2];
        updates.prepare(offer, (done, total) -> {
            last[0] = done;
            last[1] = total;
        });
        assertTrue(offer.prepared());
        assertEquals(jar.length, last[0]);
        assertEquals(jar.length, last[1]);
        Path downloaded = Path.of(System.getProperty("java.io.tmpdir"), "space-case-update", "space-case-linux.jar");
        assertArrayEquals(jar, Files.readAllBytes(downloaded));
        updates.cleanUp();
        assertFalse(Files.exists(downloaded));
    }

    @Test
    void aDownloadWithNoLengthReportsNoTotal() throws Exception {
        byte[] file = "streamed".getBytes(StandardCharsets.UTF_8);
        files.put("/f.bin", file);
        unsized.add("/f.bin");
        long[] last = new long[2];
        Download.fetch(list.resolve("/f.bin"), dir.resolve("f.bin"), sha(file), (done, total) -> {
            last[0] = done;
            last[1] = total;
        });
        assertEquals(file.length, last[0]);
        assertEquals(-1, last[1]);
    }

    @Test
    void aDownloadMayTakeLongerThanTheWaitForItToStart() throws Exception {
        byte[] file = "a large file on a slow line".getBytes(StandardCharsets.UTF_8);
        files.put("/f.bin", file);
        slow.add("/f.bin");
        Path target = dir.resolve("f.bin");
        Download.fetch(list.resolve("/f.bin"), target, sha(file), (done, total) -> { }, Duration.ofMillis(400));
        assertArrayEquals(file, Files.readAllBytes(target));
    }

    @Test
    void aServerThatNeverAnswersIsGivenUpOn() {
        server.createContext("/silent", exchange -> pause(1500));
        IOException gaveUp = assertThrows(IOException.class, () -> Download.fetch(list.resolve("/silent"),
                dir.resolve("f.bin"), sha(new byte[0]), (done, total) -> { }, Duration.ofMillis(300)));
        assertTrue(gaveUp.getMessage().contains("did not start"), gaveUp.getMessage());
    }

    @Test
    void anUnsignedListIsNoOffer() {
        files.put("/latest/update.txt", "version 999.0\n".getBytes(StandardCharsets.UTF_8));
        Updates updates = jarAt(dir.resolve("game.jar"));
        IOException refused = assertThrows(IOException.class, updates::check);
        assertTrue(refused.getMessage().contains("not signed"), refused.getMessage());
        assertTrue(updates.known().isEmpty());
    }

    @Test
    void aListChangedAfterSigningIsNoOffer() throws Exception {
        byte[] evil = "not the game".getBytes(StandardCharsets.UTF_8);
        String honest = "version 999.0\njar-linux space-case-linux.jar " + sha("the game".getBytes(StandardCharsets.UTF_8)) + "\n";
        String changed = "version 999.0\njar-linux space-case-linux.jar " + sha(evil) + "\n";
        files.put("/latest/update.txt", (changed + SignedTest.signatureLine(honest, releaseKey))
                .getBytes(StandardCharsets.UTF_8));
        Updates updates = jarAt(dir.resolve("game.jar"));
        IOException refused = assertThrows(IOException.class, updates::check);
        assertTrue(refused.getMessage().contains("does not match"), refused.getMessage());
        assertTrue(updates.known().isEmpty());
    }

    @Test
    void aListFarTooLargeToBeOneIsRefused() {
        files.put("/latest/update.txt", new byte[200 * 1024]);
        assertThrows(IOException.class, () -> jarAt(dir.resolve("game.jar")).check());
    }

    @Test
    void aFileThatDoesNotMatchItsChecksumIsThrownAway() throws Exception {
        files.put("/f.bin", "tampered".getBytes(StandardCharsets.UTF_8));
        Path target = dir.resolve("f.bin");
        URI url = list.resolve("/f.bin");
        IOException refused = assertThrows(IOException.class,
                () -> Download.fetch(url, target, sha("original".getBytes(StandardCharsets.UTF_8)), (done, total) -> { }));
        assertTrue(refused.getMessage().contains("checksum"));
        assertFalse(Files.exists(target));
        assertFalse(Files.exists(dir.resolve("f.bin.part")));
    }

    @Test
    void aReleaseWithNothingForThisMachineSaysWhereToGetIt() throws Exception {
        publish("version 999.0\n");
        Updates.Offer offer = jarAt(dir.resolve("game.jar")).check().orElseThrow();
        assertFalse(offer.installable());
        assertTrue(offer.whyNot().contains(Updates.RELEASE_PAGE));
    }

    @Test
    void noListIsAnErrorNotAnOffer() {
        assertThrows(IOException.class, () -> jarAt(dir.resolve("game.jar")).check());
    }

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static String sha(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
