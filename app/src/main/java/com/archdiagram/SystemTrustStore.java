package com.archdiagram;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.Collections;

/** Na Windows dodaje do zaufanych certyfikatow Javy te, ktorym ufa sam system. */
final class SystemTrustStore {

    private SystemTrustStore() {
    }

    static void install() {
        boolean configured = System.getProperty("javax.net.ssl.trustStore") != null
            || System.getProperty("javax.net.ssl.trustStoreType") != null;
        if (configured || !System.getProperty("os.name").startsWith("Windows")) {
            return;
        }
        try {
            KeyStore merged = KeyStore.getInstance(KeyStore.getDefaultType());
            merged.load(null, null);
            int count = 0;
            for (TrustManager manager : trustManagers(null)) {
                if (manager instanceof X509TrustManager x509) {
                    for (X509Certificate certificate : x509.getAcceptedIssuers()) {
                        merged.setCertificateEntry("java-" + count++, certificate);
                    }
                }
            }
            KeyStore windows = KeyStore.getInstance("Windows-ROOT");
            windows.load(null, null);
            for (String alias : Collections.list(windows.aliases())) {
                Certificate certificate = windows.getCertificate(alias);
                if (certificate != null) {
                    merged.setCertificateEntry("windows-" + count++, certificate);
                }
            }
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, trustManagers(merged), null);
            SSLContext.setDefault(context);
        } catch (GeneralSecurityException | IOException e) {
            System.err.println("Nie udalo sie wczytac certyfikatow Windows, uzywam domyslnych Javy: " + e.getMessage());
        }
    }

    private static TrustManager[] trustManagers(KeyStore store) throws GeneralSecurityException {
        TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init(store);
        return factory.getTrustManagers();
    }
}
