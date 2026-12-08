import java.io.*;
import java.nio.file.*;
import java.security.*;

/** Detached RSA/SHA-256 signature over the exact DEB bytes; no exported private key. */
class SignDesktopPackage {
    public static void main(String[] args) throws Exception {
        var store = KeyStore.getInstance(new File(System.getenv("PTT_KEYSTORE_PATH")),
            System.getenv("PTT_KEYSTORE_PASSWORD").toCharArray());
        var alias = System.getenv("PTT_KEY_ALIAS");
        var key = store.getKey(alias, System.getenv("PTT_KEY_PASSWORD").toCharArray());
        if (!(key instanceof PrivateKey privateKey) || !"RSA".equals(privateKey.getAlgorithm()))
            throw new IllegalStateException("RSA release key required");
        var signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(privateKey);
        try (var in = Files.newInputStream(Path.of(args[0]))) {
            byte[] buf = new byte[65536];
            for (int n; (n = in.read(buf)) != -1;) signer.update(buf, 0, n);
        }
        byte[] sig = signer.sign();
        var verifier = Signature.getInstance("SHA256withRSA");
        verifier.initVerify(store.getCertificate(alias));
        try (var in = Files.newInputStream(Path.of(args[0]))) {
            byte[] buf = new byte[65536];
            for (int n; (n = in.read(buf)) != -1;) verifier.update(buf, 0, n);
        }
        if (!verifier.verify(sig)) throw new IllegalStateException("DEB signature verification failed");
        Files.write(Path.of(args[1]), sig);
    }
}
