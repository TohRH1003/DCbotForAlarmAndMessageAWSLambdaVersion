package com.eventbot.interactions;

import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.HexFormat;

/**
 * Every request Discord sends to your Interactions Endpoint URL is signed with Ed25519.
 * You MUST verify this signature and reject invalid requests, or Discord will refuse to
 * activate the endpoint at all. See: https://discord.com/developers/docs/interactions/overview
 *
 * Java has built-in Ed25519 support since JDK 15, but it expects a full X.509
 * SubjectPublicKeyInfo structure, while Discord only gives us the raw 32-byte public key.
 * We prepend the fixed Ed25519 ASN.1 header ourselves to bridge the two.
 */
public class DiscordSignatureVerifier {

    private static final byte[] ED25519_X509_HEADER = HexFormat.of().parseHex("302a300506032b6570032100");

    public static boolean isValid(String publicKeyHex, String signatureHex, String timestamp, String body) {
        if (publicKeyHex == null || signatureHex == null || timestamp == null || body == null) {
            return false;
        }
        try {
            byte[] publicKeyBytes = HexFormat.of().parseHex(publicKeyHex);
            byte[] x509Bytes = concat(ED25519_X509_HEADER, publicKeyBytes);

            KeyFactory keyFactory = KeyFactory.getInstance("Ed25519");
            PublicKey publicKey = keyFactory.generatePublic(new X509EncodedKeySpec(x509Bytes));

            byte[] signatureBytes = HexFormat.of().parseHex(signatureHex);
            byte[] message = (timestamp + body).getBytes(StandardCharsets.UTF_8);

            Signature signature = Signature.getInstance("Ed25519");
            signature.initVerify(publicKey);
            signature.update(message);
            return signature.verify(signatureBytes);
        } catch (Exception e) {
            System.err.println("Signature verification failed: " + e.getMessage());
            return false;
        }
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] result = new byte[a.length + b.length];
        System.arraycopy(a, 0, result, 0, a.length);
        System.arraycopy(b, 0, result, a.length, b.length);
        return result;
    }
}
