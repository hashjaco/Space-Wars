package com.hashimjacobs.spacecase.update;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.KeyFactory;
import java.security.NoSuchAlgorithmException;
import java.security.PublicKey;
import java.security.Signature;
import java.security.SignatureException;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

/**
 * The signature on {@code update.txt}: proof that the release workflow wrote it.
 *
 * The checksums in the list only say that a download is the file the list names. Whoever can change
 * a release's files can change both, so the list itself is signed with a key only the workflow
 * holds, and a list this cannot verify is never read.
 *
 * The signature rides in the file, as its last lines:
 *
 * <pre>
 * version 2.10
 * linux  spacecase_2.10_amd64.deb  91bc...04
 * signature MEUCIQ...
 * </pre>
 *
 * What is signed is every byte before the first of those lines. In the file rather than beside it
 * so that one request fetches both: two files on a release are replaced one after the other, and a
 * game asking in between would see a list and a signature that do not belong together. More than
 * one {@code signature} line is allowed, so a release can be signed by an old key and its
 * replacement while games that know only the old one are still about.
 *
 * ECDSA on P-256 rather than Ed25519 because the Android build must have it too, and it does: it is
 * what TLS uses.
 */
final class Signed {

    /**
     * The public halves of the keys releases are signed with, as base64 X.509. The release workflow
     * refuses to sign with a key that is not listed here.
     */
    private static final String[] PUBLISHED = {
        "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEJoo9ZAtMfr6F/ElvEU0bGkwvO4ocemiR5qsjT+yYwZqJEbPoFGqP9ugcSEBCTWnCfncdY4Fsix6sfFURFr3zuA==",
    };

    private static final String LINE = "signature ";

    private Signed() {
    }

    /**
     * The keys this build trusts. Decoded when asked rather than when the class loads, so a runtime
     * without the algorithm is a sentence on the update screen and not a class that cannot load.
     */
    static List<PublicKey> trusted() throws IOException {
        List<PublicKey> keys = new ArrayList<>();
        for (String published : PUBLISHED) {
            keys.add(key(published));
        }
        return keys;
    }

    /** @param base64 an X.509 public key, as {@code openssl pkey -pubout -outform DER | base64} prints it */
    static PublicKey key(String base64) throws IOException {
        try {
            byte[] encoded = Base64.getDecoder().decode(base64.trim());
            return KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(encoded));
        } catch (NoSuchAlgorithmException missing) {
            throw new IOException("this copy cannot check update signatures", missing);
        } catch (InvalidKeySpecException | IllegalArgumentException unreadable) {
            throw new IOException("the key for checking updates could not be read", unreadable);
        }
    }

    /**
     * The list's own text, once one of its signatures has been checked against a trusted key.
     *
     * @param file {@code update.txt} exactly as it was served
     * @throws IOException if it is not signed, or by nobody trusted, with a sentence for the screen
     */
    static String open(byte[] file, List<PublicKey> trusted) throws IOException {
        int end = file.length;
        int body = end;
        List<byte[]> signatures = new ArrayList<>();
        // Backwards over the last lines: blank ones are skipped, signatures are collected, and the
        // first line that is neither is where the signed text ends.
        while (end > 0) {
            int start = end;
            while (start > 0 && file[start - 1] != '\n') {
                start--;
            }
            // Latin-1 keeps one char per byte, and a signature line is ASCII anyway.
            String line = new String(file, start, end - start, StandardCharsets.ISO_8859_1).trim();
            if (line.startsWith(LINE)) {
                try {
                    signatures.add(Base64.getDecoder().decode(line.substring(LINE.length()).trim()));
                } catch (IllegalArgumentException notBase64) {
                    // No signature at all, as far as checking goes; another line may still verify.
                }
                body = start;
            } else if (!line.isEmpty()) {
                break;
            }
            end = start > 0 ? start - 1 : 0;
        }
        if (body == file.length) {
            throw new IOException("the update list is not signed, so it was ignored");
        }
        byte[] text = Arrays.copyOf(file, body);
        for (byte[] signature : signatures) {
            for (PublicKey key : trusted) {
                if (verifies(text, signature, key)) {
                    return new String(text, StandardCharsets.UTF_8);
                }
            }
        }
        throw new IOException("the update list's signature does not match, so it was ignored");
    }

    private static boolean verifies(byte[] text, byte[] signature, PublicKey key) throws IOException {
        try {
            Signature check = Signature.getInstance("SHA256withECDSA");
            check.initVerify(key);
            check.update(text);
            return check.verify(signature);
        } catch (NoSuchAlgorithmException missing) {
            throw new IOException("this copy cannot check update signatures", missing);
        } catch (InvalidKeyException | SignatureException wrong) {
            // A key of another kind, or bytes that are not a signature: the same as not matching.
            return false;
        }
    }
}
