import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 把上傳的檔案轉成純文字，給「丟檔案搜尋」找重點詞用（純 Java，不需要外部套件）。
 * 支援：.txt .md .csv（UTF-8，失敗再試 Big5）、.html .htm（去掉標籤）、.docx（解開 Word 的 XML）。
 * PDF 需要外部套件才能讀，目前不支援。
 */
public final class FileText {
    /** 檔案最大 5 MB */
    public static final int MAX_BYTES = 5 * 1024 * 1024;

    private FileText() { }

    public static String extract(String fileName, byte[] data) throws IOException {
        if (data == null || data.length == 0) throw new IllegalArgumentException("檔案是空的");
        if (data.length > MAX_BYTES) throw new IllegalArgumentException("檔案太大（上限 5 MB）");
        String name = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        String ext = name.contains(".") ? name.substring(name.lastIndexOf('.') + 1) : "";
        return switch (ext) {
            case "txt", "md", "csv", "" -> decode(data);
            case "html", "htm" -> new HtmlHandler(5).getBody(decode(data));
            case "docx" -> docx(data);
            case "pdf" -> throw new IllegalArgumentException("目前不支援 PDF，請先另存成 .txt 或 .docx");
            case "doc" -> throw new IllegalArgumentException("不支援舊版 Word（.doc），請另存成 .docx");
            case "jpg", "jpeg", "png", "gif", "webp" ->
                    throw new IllegalArgumentException("這是圖片檔，請改用以圖搜圖（提供圖片網址）");
            default -> throw new IllegalArgumentException("不支援的檔案類型：." + ext + "（支援 txt、md、csv、html、docx）");
        };
    }

    /** 文字檔：先用 UTF-8 解，解不開再用 Big5（繁體中文 Windows 記事本常見），去掉開頭的 BOM */
    static String decode(byte[] data) {
        for (Charset cs : new Charset[]{StandardCharsets.UTF_8, Charset.forName("MS950")}) {
            try {
                String s = cs.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(data)).toString();
                return s.startsWith("﻿") ? s.substring(1) : s;
            } catch (CharacterCodingException ignored) {
                // 換下一種編碼
            }
        }
        return new String(data, StandardCharsets.ISO_8859_1);
    }

    /** .docx 其實是 zip 壓縮檔，正文在 word/document.xml，段落是 <w:p>、文字是 <w:t> */
    static String docx(byte[] data) throws IOException {
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(data))) {
            for (ZipEntry e; (e = zip.getNextEntry()) != null; ) {
                if (!e.getName().equals("word/document.xml")) continue;
                String xml = new String(zip.readAllBytes(), StandardCharsets.UTF_8);
                String text = xml.replaceAll("</w:p>", "\n")
                        .replaceAll("<w:tab/>", " ")
                        .replaceAll("<[^>]+>", "");
                return text.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
                        .replace("&apos;", "'").replace("&amp;", "&").trim();
            }
        }
        throw new IllegalArgumentException("讀不到 Word 檔的內容（不是有效的 .docx）");
    }
}
