package io.mirofish.pocket;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.text.PDFTextStripper;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import org.json.JSONObject;

final class Documents {
    static final int READ = 101, WRITE = 102;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArrayDeque<String> replies = new ArrayDeque<>();
    private volatile Activity owner;
    private WebView page;
    private boolean ready;
    private String export;

    /** One object serves every page the activity builds, so a file that is still being read reaches the next one. */
    void attach(Activity owner, WebView page) {
        this.owner = owner;
        this.page = page;
        ready = false;
    }

    /** Replies wait while there is no page that could take them. */
    void ready(WebView from, boolean now) {
        if (from != page) return;
        ready = now;
        while (ready && !replies.isEmpty()) page.evaluateJavascript(replies.poll(), null);
    }

    @JavascriptInterface public void pick() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")
                .addCategory(Intent.CATEGORY_OPENABLE)
                .putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"text/*", "application/pdf"})
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        launch(intent, READ, null);
    }

    @JavascriptInterface public void saveConfig(String data) {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/json")
                .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE, "MiroFish-config.json");
        launch(intent, WRITE, data);
    }

    @JavascriptInterface public void save(String data) {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("text/plain")
                .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE, "MiroFish.md");
        launch(intent, WRITE, data);
    }

    private static final int CLIP_LIMIT = 200000;

    @JavascriptInterface public void copy(String text) {
        if (tooLong(text)) return;
        owner.runOnUiThread(() -> {
            try {
                owner.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("MiroFish", text));
                notifyPage("", "已复制");
            } catch (RuntimeException e) {
                notifyPage("", "复制失败，请用「保存文件」");
            }
        });
    }

    @JavascriptInterface public void share(String title, String text) {
        if (tooLong(text)) return;
        Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, title).putExtra(Intent.EXTRA_TEXT, text);
        owner.runOnUiThread(() -> {
            try {
                owner.startActivity(Intent.createChooser(send, "分享"));
                notifyPage("", "");
            } catch (RuntimeException e) {
                notifyPage("", "分享失败，请用「保存文件」");
            }
        });
    }

    // Clipboard and share data cross processes through a buffer of about 1 MB.
    private boolean tooLong(String text) {
        if (text.length() <= CLIP_LIMIT) return false;
        notifyPage("", "内容超过二十万字，请用「保存文件」");
        return true;
    }

    @JavascriptInterface public void saveAs(String name, String mime, String data) {
        String type = mime != null && mime.matches("[\\w.+-]+/[\\w.+-]+") ? mime : "text/plain";
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).setType(type)
                .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE, fileName(name));
        launch(intent, WRITE, data);
    }

    static String fileName(String name) {
        String clean = name == null ? "" : name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "").trim().replaceAll("^\\.+", "");
        if (clean.length() > 100) {
            int dot = clean.lastIndexOf('.');
            String suffix = dot > clean.length() - 10 && dot >= 0 ? clean.substring(dot) : "";
            int end = 100 - suffix.length();
            if (Character.isHighSurrogate(clean.charAt(end - 1))) end--;
            clean = clean.substring(0, end) + suffix;
        }
        return clean.isEmpty() ? "MiroFish.txt" : clean;
    }

    private void launch(Intent intent, int request, String data) {
        owner.runOnUiThread(() -> {
            export = data;
            try {
                owner.startActivityForResult(intent, request);
            } catch (android.content.ActivityNotFoundException e) {
                notifyPage("", "没有找到系统文件选择器");
            }
        });
    }

    private void notifyPage(String text, String message) {
        String js = "window.documentReply(" + JSONObject.quote(text) + "," + JSONObject.quote(message) + ")";
        main.post(() -> {
            replies.add(js);
            ready(page, ready);
        });
    }

    private String read(Uri uri) throws Exception {
        if (uri == null || !"content".equals(uri.getScheme())) throw new IOException();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (InputStream stream = owner.getContentResolver().openInputStream(uri)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = stream.read(buf)) != -1) {
                if (bytes.size() + n > 5 * 1024 * 1024) throw new IOException();
                bytes.write(buf, 0, n);
            }
        }
        return decode(owner.getApplicationContext(), bytes.toByteArray());
    }

    static String decode(android.content.Context context, byte[] raw) throws Exception {
        if (raw.length >= 5 && new String(raw, 0, 5, StandardCharsets.US_ASCII).equals("%PDF-")) {
            PDFBoxResourceLoader.init(context);
            try (PDDocument doc = PDDocument.load(raw)) {
                if (doc.getNumberOfPages() > 80) throw new IOException();
                return new PDFTextStripper().getText(doc).trim();
            }
        }
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString().trim();
    }

    void result(int request, Intent data) {
        String report = export;
        export = null;
        if (data == null) { notifyPage("", ""); return; }
        new Thread(() -> {
            try {
                if (request == WRITE) {
                    if (report == null || !"content".equals(data.getScheme())) throw new IOException();
                    try (OutputStream output = owner.getContentResolver().openOutputStream(data.getData(), "wt")) {
                        output.write(report.getBytes(StandardCharsets.UTF_8));
                    }
                    notifyPage("", "文件已导出");
                } else {
                    android.content.ClipData files = data.getClipData();
                    int count = files == null ? 1 : files.getItemCount();
                    if (count > 8) throw new IOException();
                    StringBuilder result = new StringBuilder();
                    for (int i = 0; i < count; i++) {
                        String text = read(files == null ? data.getData() : files.getItemAt(i).getUri());
                        if (text.isEmpty() || text.indexOf(0) >= 0) throw new IOException();
                        if (i > 0) result.append("\n\n---\n\n");
                        result.append(text);
                        if (result.length() > 80000) {
                            notifyPage("", "资料超过八万字符，请节选后导入");
                            return;
                        }
                    }
                    notifyPage(result.toString(), "已导入 " + count + " 份资料");
                }
            } catch (Exception e) {
                notifyPage("", request == WRITE ? "导出失败，请重新选择保存位置"
                        : "无法导入。请选择 UTF-8 文本或带文字的 PDF，单份 ≤ 5 MB、80 页以内，最多 8 份。");
            }
        }, "pocket-files").start();
    }
}
