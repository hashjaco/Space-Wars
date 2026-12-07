package com.hashimjacobs.spacecase.update;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A list is read only when someone trusted signed exactly the bytes that arrived. */
class SignedTest {

    private static final String BODY = "version 2.10\nnote Something new\n";

    private static KeyPair ours;
    private static KeyPair someoneElse;

    @BeforeAll
    static void makeKeys() throws GeneralSecurityException {
        ours = pair();
        someoneElse = pair();
    }

    static KeyPair pair() throws GeneralSecurityException {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        return generator.generateKeyPair();
    }

    /** The line the release workflow appends: {@code body} signed by {@code key}. */
    static String signatureLine(String body, KeyPair key) throws GeneralSecurityException {
        Signature signer = Signature.getInstance("SHA256withECDSA");
        signer.initSign(key.getPrivate());
        signer.update(body.getBytes(StandardCharsets.UTF_8));
        return "signature " + Base64.getEncoder().encodeToString(signer.sign()) + "\n";
    }

    private static String open(String file, KeyPair... trusted) throws IOException {
        List<PublicKey> keys = java.util.Arrays.stream(trusted).map(KeyPair::getPublic).toList();
        return Signed.open(file.getBytes(StandardCharsets.UTF_8), keys);
    }

    private static void refused(String why, String file, KeyPair... trusted) {
        IOException refused = assertThrows(IOException.class, () -> open(file, trusted));
        assertTrue(refused.getMessage().contains(why), refused.getMessage());
    }

    @Test
    void aSignedListOpensToItsOwnText() throws Exception {
        assertEquals(BODY, open(BODY + signatureLine(BODY, ours), ours));
        assertEquals(BODY, open(BODY + signatureLine(BODY, ours).replace("\n", "\r\n") + "\n\n", ours),
                "blank lines and a Windows line ending after the signature change nothing");
    }

    @Test
    void anUnsignedListIsRefused() {
        refused("not signed", BODY, ours);
        refused("not signed", "", ours);
    }

    @Test
    void aChangedListIsRefused() throws Exception {
        String line = signatureLine(BODY, ours);
        refused("does not match", BODY.replace("2.10", "2.11") + line, ours);
        refused("does not match", BODY + "linux evil.deb 00\n" + line, ours);
    }

    @Test
    void aSignatureFromAnyoneElseIsRefused() throws Exception {
        refused("does not match", BODY + signatureLine(BODY, someoneElse), ours);
        refused("does not match", BODY + signatureLine(BODY, ours));
    }

    @Test
    void textAfterTheSignatureIsNotCoveredByIt() throws Exception {
        // The last lines are no longer signatures, so as far as the game can tell nothing is signed.
        refused("not signed", BODY + signatureLine(BODY, ours) + "linux evil.deb 00\n", ours);
    }

    @Test
    void oneGoodSignatureAmongOthersIsEnough() throws Exception {
        String file = BODY + signatureLine(BODY, someoneElse) + "signature not*base64\n"
                + "signature AAAA\n" + signatureLine(BODY, ours);
        assertEquals(BODY, open(file, ours), "a release signed by an old key and a new one");
        assertEquals(BODY, open(file, ours, someoneElse));
    }

    @Test
    void whatTheWorkflowsOpensslSignsThisVerifies() throws Exception {
        // Made once with the release workflow's own commands:
        //   openssl dgst -sha256 -sign key.pem -out sig update.txt; base64 -w0 sig
        //   openssl pkey -in key.pem -pubout -outform DER | base64 -w0
        String body = "version 3.0\nnote Signed by openssl, checked by Java\n";
        PublicKey key = Signed.key("MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE8lgB5y4TW5N3JV22nyVdJfo2SUKl9cd7LnhYciT9I/"
                + "Vraw91pdo1ifJh2SMMq8vrjctV2ItfIn8yK1dfKSuFBg==");
        String file = body + "signature MEYCIQCn+5Ont5cjtZrhCyBDvRkFPOBGv3pF2Wo5w/H5riexZgIhAI1jjKuYFQodXSX9R/"
                + "nGmoP5khg5e+9gb0/ILkOlUSXv\n";
        assertEquals(body, Signed.open(file.getBytes(StandardCharsets.UTF_8), List.of(key)));
    }

    @Test
    void theKeysThisBuildShipsWithCanBeRead() throws IOException {
        assertFalse(Signed.trusted().isEmpty());
        assertThrows(IOException.class, () -> Signed.key("not a key"));
    }
}
