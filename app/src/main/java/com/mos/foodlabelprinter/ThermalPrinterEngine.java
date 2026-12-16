package com.mos.foodlabelprinter;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Typeface;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 原生 TCP Port 9100 熱敏出單列印引擎（v5 緊湊留白版）
 * 修正上下留白過多問題：
 * 1. 點陣圖模式依實際文字高度裁切，不再強制撐滿 384/576 點造成上下大留白
 * 2. 90° 橫印時先將直向長條文字區塊繪製成緊湊高度，再旋轉 90° 並裁切白邊
 * 3. 走紙行數預設改為 1 行（可於設定頁調整 0~4 行），不再預設走紙 4 行
 */
public final class ThermalPrinterEngine {

    private static final int CONNECT_TIMEOUT_MS = 4500;
    private static final int READ_TIMEOUT_MS = 5000;

    private ThermalPrinterEngine() {}

    public static String testConnection(String ip, int port) throws Exception {
        String cleanIp = ip == null ? "" : ip.trim();
        if (cleanIp.isEmpty()) {
            throw new IllegalArgumentException("尚未輸入打印機 IP 位址");
        }
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(cleanIp, port), CONNECT_TIMEOUT_MS);
        }
        return "已成功連線至打印機 " + cleanIp + ":" + port;
    }

    public static String printBatch(
            String ip,
            int port,
            String charsetName,
            int paperWidthMm,
            boolean rotate90,
            String fontSize,
            int fontSizePx,
            boolean compactMargin,
            int feedLines,
            boolean useRaster,
            boolean useTspl,
            boolean autoCut,
            List<List<String>> labels
    ) throws Exception {
        String cleanIp = ip == null ? "" : ip.trim();
        if (cleanIp.isEmpty()) {
            throw new IllegalArgumentException("尚未輸入打印機 IP 位址");
        }
        if (labels == null || labels.isEmpty()) {
            throw new IllegalArgumentException("沒有要列印的標籤內容");
        }

        int safeFeed = Math.max(0, Math.min(10, feedLines));
        ByteArrayOutputStream payload = new ByteArrayOutputStream();

        if (useTspl && !useRaster) {
            for (List<String> lines : labels) {
                payload.write(buildTsplLabel(lines, paperWidthMm, rotate90, compactMargin, charsetName));
            }
        } else if (useRaster) {
            for (List<String> lines : labels) {
                payload.write(buildEscPosRasterLabel(lines, paperWidthMm, rotate90, fontSize, fontSizePx, compactMargin, safeFeed, autoCut));
            }
        } else {
            for (List<String> lines : labels) {
                payload.write(buildEscPosTextLabel(lines, charsetName, rotate90, compactMargin, safeFeed, autoCut));
            }
        }

        byte[] data = payload.toByteArray();
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(cleanIp, port), CONNECT_TIMEOUT_MS);
            socket.setSoTimeout(READ_TIMEOUT_MS);
            OutputStream out = socket.getOutputStream();
            out.write(data);
            out.flush();
        }
        return "成功送出 " + labels.size() + " 張標籤至 " + cleanIp + ":" + port;
    }

    private static Charset resolveCharset(String charsetName) {
        try {
            if (charsetName != null && !charsetName.trim().isEmpty()) {
                return Charset.forName(charsetName.trim());
            }
        } catch (Exception ignored) {
        }
        return StandardCharsets.UTF_8;
    }

    /** ESC/POS 純文字模式（緊湊行距與可調走紙行數） */
    private static byte[] buildEscPosTextLabel(
            List<String> lines,
            String charsetName,
            boolean rotate90,
            boolean compactMargin,
            int feedLines,
            boolean autoCut
    ) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Charset cs = resolveCharset(charsetName);

        out.write(new byte[]{0x1B, 0x40}); // ESC @ 初始化
        if (compactMargin) {
            out.write(new byte[]{0x1B, 0x33, 0x18}); // ESC 3 24: 緊湊行距
        } else {
            out.write(new byte[]{0x1B, 0x32}); // ESC 2: 預設行距
        }
        if ("Big5".equalsIgnoreCase(charsetName) || "GBK".equalsIgnoreCase(charsetName)) {
            out.write(new byte[]{0x1C, 0x26}); // FS & 開啟中文雙位元組模式
        }
        if (rotate90) {
            out.write(new byte[]{0x1B, 0x56, 0x01}); // ESC V 1 順時針旋轉 90°
        } else {
            out.write(new byte[]{0x1B, 0x56, 0x00});
        }
        out.write(new byte[]{0x1B, 0x45, 0x01}); // 加粗

        for (String line : lines) {
            out.write((line + "\n").getBytes(cs));
        }

        out.write(new byte[]{0x1B, 0x45, 0x00});
        out.write(new byte[]{0x1B, 0x56, 0x00});
        out.write(new byte[]{0x1B, 0x32});
        if (feedLines > 0) {
            out.write(new byte[]{0x1B, 0x64, (byte) feedLines});
        }
        if (autoCut) {
            out.write(new byte[]{0x1D, 0x56, 0x42, 0x00}); // 半切紙
        }
        return out.toByteArray();
    }

    /** TSPL 標籤指令模式 */
    private static byte[] buildTsplLabel(
            List<String> lines,
            int paperWidthMm,
            boolean rotate90,
            boolean compactMargin,
            String charsetName
    ) throws Exception {
        Charset cs = resolveCharset(charsetName);
        int lineStep = compactMargin ? 30 : 38;
        int topMargin = compactMargin ? 8 : 20;
        int heightMm = compactMargin ? 28 : Math.max(30, paperWidthMm == 80 ? 50 : 40);
        StringBuilder sb = new StringBuilder();
        sb.append("SIZE ").append(paperWidthMm).append(" mm,").append(heightMm).append(" mm\r\n");
        sb.append("GAP 1 mm,0 mm\r\n");
        sb.append("DIRECTION 1\r\n");
        sb.append("CLS\r\n");

        int y = topMargin;
        for (String line : lines) {
            String safe = line.replace("\"", "'");
            sb.append("TEXT 12,").append(y).append(",\"TSS24.BF2\",")
              .append(rotate90 ? "90" : "0").append(",1,1,\"")
              .append(safe).append("\"\r\n");
            y += lineStep;
        }
        sb.append("PRINT 1,1\r\n");
        return sb.toString().getBytes(cs);
    }

    /**
     * ESC/POS 點陣圖防缺字模式（緊湊留白版）
     * 修正原本因 rawHeight = max(paperDots, totalTextH) 導致上下空白過多的問題：
     * 改為依實際文字內容高度（tightBlockH）建立畫布，旋轉 90° 後僅保留緊湊邊距。
     */
    private static byte[] buildEscPosRasterLabel(
            List<String> lines,
            int paperWidthMm,
            boolean rotate90,
            String fontSize,
            int fontSizePx,
            boolean compactMargin,
            int feedLines,
            boolean autoCut
    ) throws Exception {
        int paperDots = (paperWidthMm >= 80) ? 576 : 384;
        float textSizePx;
        if (fontSizePx > 0) {
            textSizePx = Math.max(16f, Math.min(48f, (float) fontSizePx));
        } else if ("sm".equalsIgnoreCase(fontSize)) {
            textSizePx = (paperWidthMm >= 80) ? 26f : 22f;
        } else if ("lg".equalsIgnoreCase(fontSize)) {
            textSizePx = (paperWidthMm >= 80) ? 38f : 32f;
        } else {
            textSizePx = (paperWidthMm >= 80) ? 32f : 27f;
        }

        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(Color.BLACK);
        paint.setTextSize(textSizePx);
        paint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));

        Paint.FontMetrics fm = paint.getFontMetrics();
        float lineSpacingMult = compactMargin ? 1.15f : 1.32f;
        float lineHeight = (fm.descent - fm.ascent) * lineSpacingMult;
        int pad = compactMargin ? 4 : 14;

        Bitmap finalBmp;
        if (rotate90) {
            float maxLineW = 120f;
            for (String line : lines) {
                float w = paint.measureText(line);
                if (w > maxLineW) maxLineW = w;
            }
            int contentLen = Math.min(1100, Math.max(80, (int) Math.ceil(maxLineW) + pad * 2));
            // 關鍵修正：使用實際文字行數高度，而非強制撐高至 paperDots
            int tightBlockH = Math.max(40, (int) Math.ceil(lines.size() * lineHeight) + pad * 2);

            Bitmap rawBmp = Bitmap.createBitmap(contentLen, tightBlockH, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(rawBmp);
            canvas.drawColor(Color.WHITE);

            float startY = pad - fm.ascent;
            for (int i = 0; i < lines.size(); i++) {
                canvas.drawText(lines.get(i), pad, startY + i * lineHeight, paint);
            }

            Matrix matrix = new Matrix();
            matrix.postRotate(90f);
            Bitmap rotated = Bitmap.createBitmap(rawBmp, 0, 0, rawBmp.getWidth(), rawBmp.getHeight(), matrix, true);
            rawBmp.recycle();

            if (rotated.getWidth() > paperDots) {
                float scale = (float) paperDots / rotated.getWidth();
                int scaledH = Math.max(1, Math.round(rotated.getHeight() * scale));
                finalBmp = Bitmap.createScaledBitmap(rotated, paperDots, scaledH, true);
                rotated.recycle();
            } else {
                finalBmp = rotated;
            }
        } else {
            List<String> wrapped = new ArrayList<>();
            float maxW = Math.max(80f, paperDots - pad * 2);
            for (String line : lines) {
                int start = 0;
                while (start < line.length()) {
                    int count = paint.breakText(line, start, line.length(), true, maxW, null);
                    if (count <= 0) count = 1;
                    wrapped.add(line.substring(start, start + count));
                    start += count;
                }
            }
            int bmpHeight = Math.max(36, (int) Math.ceil(wrapped.size() * lineHeight) + pad * 2);
            finalBmp = Bitmap.createBitmap(paperDots, bmpHeight, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(finalBmp);
            canvas.drawColor(Color.WHITE);

            float y = pad - fm.ascent;
            for (String wLine : wrapped) {
                canvas.drawText(wLine, pad, y, paint);
                y += lineHeight;
            }
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[]{0x1B, 0x40}); // ESC @ 初始化
        out.write(new byte[]{0x1B, 0x61, 0x01}); // 置中對齊
        writeBitmapAsEscPosBands(out, finalBmp);
        finalBmp.recycle();

        if (feedLines > 0) {
            out.write(new byte[]{0x1B, 0x64, (byte) feedLines});
        }
        if (autoCut) {
            out.write(new byte[]{0x1D, 0x56, 0x42, 0x00}); // 半切紙
        }
        return out.toByteArray();
    }

    private static void writeBitmapAsEscPosBands(ByteArrayOutputStream out, Bitmap bmp) {
        int width = bmp.getWidth();
        int height = bmp.getHeight();
        int widthBytes = (width + 7) / 8;
        int[] pixels = new int[width * height];
        bmp.getPixels(pixels, 0, width, 0, 0, width, height);

        int bandHeight = 256;
        for (int startY = 0; startY < height; startY += bandHeight) {
            int curH = Math.min(bandHeight, height - startY);
            out.write(0x1D);
            out.write(0x76);
            out.write(0x30);
            out.write(0x00);
            out.write(widthBytes & 0xFF);
            out.write((widthBytes >> 8) & 0xFF);
            out.write(curH & 0xFF);
            out.write((curH >> 8) & 0xFF);

            for (int y = startY; y < startY + curH; y++) {
                int rowOffset = y * width;
                for (int byteX = 0; byteX < widthBytes; byteX++) {
                    int b = 0;
                    for (int bit = 0; bit < 8; bit++) {
                        int x = byteX * 8 + bit;
                        if (x < width) {
                            int color = pixels[rowOffset + x];
                            int r = (color >> 16) & 0xFF;
                            int g = (color >> 8) & 0xFF;
                            int bl = color & 0xFF;
                            int lum = (r * 299 + g * 587 + bl * 114) / 1000;
                            if (lum < 165) {
                                b |= (0x80 >> bit);
                            }
                        }
                    }
                    out.write(b);
                }
            }
        }
    }
}
