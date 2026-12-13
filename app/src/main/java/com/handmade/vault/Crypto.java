package com.handmade.vault;

import android.util.Base64;

import java.security.SecureRandom;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 就干三件事：随机数、PBKDF2 派生口令密钥、AES-GCM 加解密。
 * 全部用 JDK 自带的 JCE，不引第三方库。
 */
public final class Crypto {

    /** 迭代次数：手机上 15 万次大约 0.3 秒，暴力破解的代价够高了 */
    public static final int ITER = 150000;

    private static final SecureRandom RNG = new SecureRandom();
    private static final int B64 = Base64.NO_WRAP;

    private Crypto() {}

    public static byte[] random(int n) {
        byte[] b = new byte[n];
        RNG.nextBytes(b);
        return b;
    }

    /** 两种可用的 PBKDF2 算法名。哪个能建出来就用哪个，名字必须记进库里 */
    public static final String KDF_SHA256 = "PBKDF2WithHmacSHA256";
    public static final String KDF_SHA1 = "PBKDF2WithHmacSHA1";

    /** 本机优先用 SHA256，建不出来才退回 SHA1 */
    public static String preferredKdf() {
        try {
            SecretKeyFactory.getInstance(KDF_SHA256);
            return KDF_SHA256;
        } catch (Exception e) {
            return KDF_SHA1;
        }
    }

    public static SecretKey derive(String password, byte[] salt, int iterations) throws Exception {
        return derive(password, salt, iterations, preferredKdf());
    }

    /**
     * 按指定算法派生。算法名来自库里记录的 kdf，
     * 不能在这里「自己挑一个」——同一主密码用不同算法会派生出完全不同的密钥。
     */
    public static SecretKey derive(String password, byte[] salt, int iterations, String kdf)
            throws Exception {
        int iter = Math.max(20000, iterations);
        String name = kdf == null || kdf.isEmpty() ? preferredKdf() : kdf;
        SecretKeyFactory f = SecretKeyFactory.getInstance(name);
        PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, iter, 256);
        try {
            return new SecretKeySpec(f.generateSecret(spec).getEncoded(), "AES");
        } finally {
            spec.clearPassword();
        }
    }

    public static String encrypt(SecretKey key, String plain, byte[] iv) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
        return Base64.encodeToString(c.doFinal(plain.getBytes("UTF-8")), B64);
    }

    public static String decrypt(SecretKey key, String cipherB64, byte[] iv) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
        return new String(c.doFinal(Base64.decode(cipherB64, B64)), "UTF-8");
    }

    public static String b64(byte[] b) {
        return Base64.encodeToString(b, B64);
    }

    public static byte[] unb64(String s) {
        return Base64.decode(s, B64);
    }
}