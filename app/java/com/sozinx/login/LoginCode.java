package com.sozinx.login;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.Map;

/** The 3 ID values -> SHA-256 -> QR code. No Android code in here, so it can be tested on a computer. */
final class LoginCode {
    static final int QUIET_ZONE = 4;

    private LoginCode() {}

    /** The 3 values joined as DN|DOB|Full Name. The website has to join them the same way. */
    static String fromId(String dn, String dob, String name) throws NoSuchAlgorithmException {
        return sha256(dn + "|" + dob + "|" + name);
    }

    /** SHA-256 as 64 lowercase hex characters. */
    static String sha256(String value) throws NoSuchAlgorithmException {
        return hex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    static String hex(byte[] hash) {
        StringBuilder hex = new StringBuilder(64);
        for (byte b : hash) {
            hex.append(Character.forDigit((b >> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
        }
        return hex.toString();
    }

    /** The QR code, one cell per module, with the white border scanners need. */
    static BitMatrix qr(String text) throws WriterException {
        Map<EncodeHintType, Object> hints = new HashMap<EncodeHintType, Object>();
        hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M);
        hints.put(EncodeHintType.MARGIN, QUIET_ZONE);
        return new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, hints);
    }
}
