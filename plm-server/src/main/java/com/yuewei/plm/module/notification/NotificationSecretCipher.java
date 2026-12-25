package com.yuewei.plm.module.notification;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

@Component
public class NotificationSecretCipher {
    private static final String PREFIX = "enc:v1:";
    private final String configuredKey;
    private final SecureRandom random = new SecureRandom();

    public NotificationSecretCipher(@Value("${app.notifications.encryption-key:}") String configuredKey) {
        this.configuredKey = configuredKey == null ? "" : configuredKey.trim();
    }

    public boolean isConfigured() {
        return configuredKey.length() >= 32;
    }

    public String encrypt(String value) {
        if (value == null || value.isBlank()) return null;
        byte[] nonce = new byte[12];
        random.nextBytes(nonce);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key(), new GCMParameterSpec(128, nonce));
            byte[] encrypted = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
            byte[] packed = new byte[nonce.length + encrypted.length];
            System.arraycopy(nonce, 0, packed, 0, nonce.length);
            System.arraycopy(encrypted, 0, packed, nonce.length, encrypted.length);
            return PREFIX + Base64.getEncoder().encodeToString(packed);
        } catch (Exception failure) {
            throw new IllegalStateException("通知凭证加密失败", failure);
        }
    }

    public String decrypt(String value) {
        if (value == null || value.isBlank()) return "";
        if (!value.startsWith(PREFIX)) throw new IllegalStateException("通知凭证格式无效");
        try {
            byte[] packed = Base64.getDecoder().decode(value.substring(PREFIX.length()));
            if (packed.length < 29) throw new IllegalArgumentException("密文长度无效");
            byte[] nonce = new byte[12];
            byte[] encrypted = new byte[packed.length - nonce.length];
            System.arraycopy(packed, 0, nonce, 0, nonce.length);
            System.arraycopy(packed, nonce.length, encrypted, 0, encrypted.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, nonce));
            return new String(cipher.doFinal(encrypted), StandardCharsets.UTF_8);
        } catch (Exception failure) {
            throw new IllegalStateException("通知凭证无法解密，请检查服务端加密密钥", failure);
        }
    }

    public String fingerprint(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (Exception failure) {
            throw new IllegalStateException("通知凭证指纹计算失败", failure);
        }
    }

    private SecretKeySpec key() throws Exception {
        if (!isConfigured()) throw new IllegalStateException("请在服务端配置至少 32 个字符的 APP_NOTIFICATION_ENCRYPTION_KEY");
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(configuredKey.getBytes(StandardCharsets.UTF_8));
        return new SecretKeySpec(digest, "AES");
    }
}
