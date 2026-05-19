package com.example.ghostmesh;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

public class GhostSecurity {

    // AES-128 (16 bayt) anahtar üretimi için SHA-256 kullanılır.
    private static SecretKeySpec generateKey(String pin) {
        try {
            byte[] key = pin.getBytes(StandardCharsets.UTF_8);
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            key = sha.digest(key);
            key = Arrays.copyOf(key, 16); // AES-128 için 16 bayt zorunlu
            return new SecretKeySpec(key, "AES");
        } catch (Exception e) {
            return null;
        }
    }

    // --- ŞİFRELEME ---
    // GhostService ile uyumlu olması için List<byte[]> döndürür.
    public static List<byte[]> encrypt(String rawPacket, String pin) {
        try {
            SecretKeySpec secretKey = generateKey(pin);
            // AES/ECB/PKCS5Padding kullanıyoruz.
            Cipher cipher = Cipher.getInstance("AES/ECB/PKCS5Padding");
            cipher.init(Cipher.ENCRYPT_MODE, secretKey);
            
            // Veriyi şifrele
            byte[] encryptedBytes = cipher.doFinal(rawPacket.getBytes(StandardCharsets.UTF_8));
            
            // Servis yapısı List beklediği için listeye sarıp gönderiyoruz
            List<byte[]> chunks = new ArrayList<>();
            chunks.add(encryptedBytes);
            return chunks;

        } catch (Exception e) {
            e.printStackTrace();
            return null;
        }
    }

    // --- ŞİFRE ÇÖZME ---
    public static String decrypt(byte[] data, String pin) {
        try {
            SecretKeySpec secretKey = generateKey(pin);
            Cipher cipher = Cipher.getInstance("AES/ECB/PKCS5Padding");
            cipher.init(Cipher.DECRYPT_MODE, secretKey);
            
            // AES için bayt dizisi uzunluğu 16'nın katı olmalı
            if (data.length % 16 != 0) {
                return null;
            }
            
            byte[] decryptedBytes = cipher.doFinal(data);
            String decryptedText = new String(decryptedBytes, StandardCharsets.UTF_8).trim();

            // Protokol Kontrolü: En az 6 parça olmalı (ID|USER|MSG|TTL|TOTAL|INDEX)
            // Eğer PIN yanlışsa saçma sapan karakterler çıkar ve bu kontrol null döndürür.
            if (decryptedText.split("\\|").length < 6) {
                return null;
            }
            
            return decryptedText;
        } catch (Exception e) {
            // Yanlış PIN veya bozuk paket
            return null;
        }
    }
}