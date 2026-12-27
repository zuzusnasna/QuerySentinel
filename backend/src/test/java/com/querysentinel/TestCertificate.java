package com.querysentinel;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.util.Base64;

/** TLS 테스트에 쓰는, 이름이 localhost뿐인 자체 서명 인증서. 실행할 때마다 새로 만든다. */
final class TestCertificate {

	private static final char[] PASSWORD = "changeit".toCharArray();

	final PrivateKey key;

	final Certificate certificate;

	private final Path trustStore;

	TestCertificate() {
		try {
			Path directory = Files.createTempDirectory("qs-tls");
			Path keyStore = directory.resolve("server.p12");
			int exit = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(), "-genkeypair",
					"-alias", "server", "-keyalg", "RSA", "-keysize", "2048", "-validity", "2", "-dname", "CN=localhost", "-ext",
					"SAN=dns:localhost", "-storetype", "PKCS12", "-keystore", keyStore.toString(), "-storepass",
					new String(PASSWORD))
				.inheritIO()
				.start()
				.waitFor();
			if (exit != 0) {
				throw new IllegalStateException("keytool 실패: " + exit);
			}
			KeyStore server = KeyStore.getInstance(keyStore.toFile(), PASSWORD);
			key = (PrivateKey) server.getKey("server", PASSWORD);
			certificate = server.getCertificate("server");
			trustStore = trusting(certificate);
		}
		catch (IOException | GeneralSecurityException e) {
			throw new IllegalStateException(e);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException(e);
		}
	}

	/** 서버가 직접 만든 인증서를 믿을 때 쓴다. 서버에 넣을 키는 없다. */
	TestCertificate(Certificate certificate) {
		this.key = null;
		this.certificate = certificate;
		try {
			this.trustStore = trusting(certificate);
		}
		catch (IOException | GeneralSecurityException e) {
			throw new IllegalStateException(e);
		}
	}

	private static Path trusting(Certificate certificate) throws IOException, GeneralSecurityException {
		KeyStore trusted = KeyStore.getInstance("PKCS12");
		trusted.load(null, null);
		trusted.setCertificateEntry("server", certificate);
		Path file = Files.createTempDirectory("qs-trust").resolve("trust.p12");
		try (OutputStream out = Files.newOutputStream(file)) {
			trusted.store(out, PASSWORD);
		}
		return file;
	}

	/** 이 JVM의 드라이버가 인증서를 믿게 한다. 금융권의 사설 CA를 JVM 신뢰 저장소에 넣는 것과 같다. */
	void trust() {
		System.setProperty("javax.net.ssl.trustStore", trustStore.toString());
		System.setProperty("javax.net.ssl.trustStorePassword", new String(PASSWORD));
		System.setProperty("javax.net.ssl.trustStoreType", "PKCS12");
	}

	static void distrust() {
		System.clearProperty("javax.net.ssl.trustStore");
		System.clearProperty("javax.net.ssl.trustStorePassword");
		System.clearProperty("javax.net.ssl.trustStoreType");
	}

	byte[] certificatePem() {
		try {
			return pem("CERTIFICATE", certificate.getEncoded());
		}
		catch (GeneralSecurityException e) {
			throw new IllegalStateException(e);
		}
	}

	byte[] keyPem() {
		return pem("PRIVATE KEY", key.getEncoded());
	}

	private static byte[] pem(String type, byte[] der) {
		return ("-----BEGIN " + type + "-----\n" + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(der)
				+ "\n-----END " + type + "-----\n").getBytes(StandardCharsets.US_ASCII);
	}

}
