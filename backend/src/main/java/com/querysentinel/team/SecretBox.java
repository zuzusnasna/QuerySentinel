package com.querysentinel.team;

import com.querysentinel.common.ApiException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 팀의 DB 비밀번호와 웹훅 주소를 AES-GCM으로 암호화한다. 도구 DB나 백업만으로는 읽을 수 없게 열쇠는 환경변수로 받는다. */
@Component
class SecretBox {

	private static final int MIN_KEY_LENGTH = 32;

	private static final int NONCE_BYTES = 12;

	private static final int TAG_BITS = 128;

	private final SecureRandom random = new SecureRandom();

	/** 열쇠를 정하지 않았으면 null */
	private final SecretKeySpec key;

	SecretBox(@Value("${querysentinel.secret-key}") String secret) {
		if (!secret.isBlank() && secret.length() < MIN_KEY_LENGTH) {
			throw new IllegalStateException("QS_SECRET_KEY는 " + MIN_KEY_LENGTH + "자 이상이어야 합니다.");
		}
		this.key = secret.isBlank() ? null : new SecretKeySpec(sha256(secret), "AES");
	}

	/** @param purpose 어느 팀의 무엇인지. 암호문을 다른 자리로 옮기면 풀리지 않는다 */
	String seal(String plain, String purpose) {
		if (key == null) {
			throw ApiException.conflict("서버에 QS_SECRET_KEY가 없어 저장할 수 없습니다. 32자 이상의 임의 값을 정하고 다시 띄우세요.");
		}
		byte[] nonce = new byte[NONCE_BYTES];
		random.nextBytes(nonce);
		byte[] sealed = apply(Cipher.ENCRYPT_MODE, nonce, plain.getBytes(StandardCharsets.UTF_8), purpose);
		return Base64.getEncoder()
			.encodeToString(ByteBuffer.allocate(nonce.length + sealed.length).put(nonce).put(sealed).array());
	}

	String open(String sealed, String purpose) {
		if (key == null) {
			throw unreadable();
		}
		ByteBuffer bytes = ByteBuffer.wrap(Base64.getDecoder().decode(sealed));
		byte[] nonce = new byte[NONCE_BYTES];
		bytes.get(nonce);
		byte[] body = new byte[bytes.remaining()];
		bytes.get(body);
		return new String(apply(Cipher.DECRYPT_MODE, nonce, body, purpose), StandardCharsets.UTF_8);
	}

	private byte[] apply(int mode, byte[] nonce, byte[] input, String purpose) {
		try {
			Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
			cipher.init(mode, key, new GCMParameterSpec(TAG_BITS, nonce));
			cipher.updateAAD(purpose.getBytes(StandardCharsets.UTF_8));
			return cipher.doFinal(input);
		}
		catch (GeneralSecurityException e) {
			throw unreadable();
		}
	}

	private static ApiException unreadable() {
		return ApiException.conflict("저장된 연결 정보를 읽을 수 없습니다. QS_SECRET_KEY가 바뀌었는지 확인하고, 바뀌었으면 팀 화면에서 다시 입력하세요.");
	}

	private static byte[] sha256(String text) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
		}
		catch (GeneralSecurityException e) {
			throw new IllegalStateException(e);
		}
	}

}
