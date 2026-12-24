package br.com.iv.service;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.eclipse.microprofile.config.ConfigProvider;

import jakarta.enterprise.context.ApplicationScoped;

/**
 * Cofre da senha de acesso sem perguntar do GhbamDesk (RustDesk) de cada computador.
 * Mesmo esquema do cofre SUS (AES-GCM). Chave própria em ghbam.suporte-remoto.key; sem ela,
 * usa a chave do cofre SUS para não exigir configuração nova onde o cofre SUS já existe.
 */
@ApplicationScoped
public class SuporteRemotoCryptoService {

    private static final int IV_LENGTH = 12;
    private static final int TAG_BITS = 128;

    private final SecureRandom secureRandom = new SecureRandom();

    public boolean isConfigured() {
        return !chaveConfigurada().isBlank();
    }

    public String encrypt(String plainText) {
        if (plainText == null || plainText.isBlank()) return null;
        try {
            byte[] iv = new byte[IV_LENGTH];
            secureRandom.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key(), "AES"), new GCMParameterSpec(TAG_BITS, iv));
            byte[] encrypted = cipher.doFinal(plainText.getBytes(StandardCharsets.UTF_8));
            ByteBuffer buffer = ByteBuffer.allocate(iv.length + encrypted.length);
            buffer.put(iv);
            buffer.put(encrypted);
            return Base64.getEncoder().encodeToString(buffer.array());
        } catch (Exception e) {
            throw new IllegalStateException("Nao foi possivel criptografar a senha do GhbamDesk", e);
        }
    }

    public String decrypt(String encryptedText) {
        if (encryptedText == null || encryptedText.isBlank()) return null;
        try {
            ByteBuffer buffer = ByteBuffer.wrap(Base64.getDecoder().decode(encryptedText));
            byte[] iv = new byte[IV_LENGTH];
            buffer.get(iv);
            byte[] encrypted = new byte[buffer.remaining()];
            buffer.get(encrypted);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key(), "AES"), new GCMParameterSpec(TAG_BITS, iv));
            return new String(cipher.doFinal(encrypted), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("Nao foi possivel descriptografar a senha do GhbamDesk", e);
        }
    }

    private static String chaveConfigurada() {
        var cfg = ConfigProvider.getConfig();
        String propria = cfg.getOptionalValue("ghbam.suporte-remoto.key", String.class).orElse("");
        if (!propria.isBlank()) return propria;
        return cfg.getOptionalValue("ghbam.sus.credentials.key", String.class).orElse("");
    }

    private byte[] key() throws Exception {
        String chave = chaveConfigurada();
        if (chave.isBlank()) {
            throw new IllegalStateException("Configure GHBAM_SUPORTE_REMOTO_KEY (ou GHBAM_SUS_CREDENTIALS_KEY) para guardar a senha do GhbamDesk");
        }
        return MessageDigest.getInstance("SHA-256").digest(("suporte-remoto:" + chave).getBytes(StandardCharsets.UTF_8));
    }
}
