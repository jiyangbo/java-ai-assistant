package com.aiassistant.tool;

import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.hslf.usermodel.HSLFSlideShow;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.hwpf.HWPFDocument;
import org.apache.poi.hwpf.extractor.WordExtractor;
import org.apache.poi.sl.usermodel.Slide;
import org.apache.poi.sl.usermodel.TextShape;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.nio.charset.Charset;
import java.nio.file.*;
import java.util.List;

/**
 * 文档内容提取工具
 *
 * 支持格式：
 *   PDF (.pdf)          — Apache PDFBox
 *   Word  (.docx/.doc)  — Apache POI
 *   Excel (.xlsx/.xls)  — Apache POI
 *   PPT   (.pptx/.ppt)  — Apache POI
 *   文本类 (.txt/.md/.csv/.json/.xml/.yaml/.html 等) — 直接读取
 */
@Slf4j
@Component
public class DocumentTool {

    private static final int MAX_CHARS = 80_000;

    @Tool(description = "readDocument: 提取文档文字内容，支持 PDF/Word/Excel/PPT/TXT/CSV/Markdown 等格式。返回文本内容（超过限制时截断）。路径须为绝对路径。")
    public String readDocument(@ToolParam(description = "文件绝对路径") String path) {
        Path file = Paths.get(path);
        if (!Files.exists(file)) return "错误：文件不存在: " + path;
        if (!Files.isReadable(file)) return "错误：文件无读取权限: " + path;

        String name = file.getFileName().toString().toLowerCase();
        try {
            String content = switch (extension(name)) {
                case "pdf"             -> extractPdf(file);
                case "docx"            -> extractDocx(file);
                case "doc"             -> extractDoc(file);
                case "xlsx"            -> extractXlsx(file);
                case "xls"             -> extractXls(file);
                case "pptx"            -> extractPptx(file);
                case "ppt"             -> extractPpt(file);
                default                -> extractPlainText(file);
            };
            if (content.length() > MAX_CHARS) {
                content = content.substring(0, MAX_CHARS) + "\n\n[内容过长，已截断，共 " + content.length() + " 字符]";
            }
            log.info("[DocumentTool] 提取完成: {} ({} 字符)", path, content.length());
            return content;
        } catch (Exception e) {
            log.error("[DocumentTool] 提取失败: {}", path, e);
            return "文档提取失败: " + e.getMessage();
        }
    }

    // ── PDF ───────────────────────────────────────────────────────────
    private String extractPdf(Path file) throws Exception {
        try (PDDocument doc = Loader.loadPDF(file.toFile())) {
            PDFTextStripper stripper = new PDFTextStripper();
            return stripper.getText(doc);
        }
    }

    // ── Word .docx ────────────────────────────────────────────────────
    private String extractDocx(Path file) throws Exception {
        try (XWPFDocument doc = new XWPFDocument(Files.newInputStream(file))) {
            StringBuilder sb = new StringBuilder();
            for (XWPFParagraph p : doc.getParagraphs()) {
                sb.append(p.getText()).append('\n');
            }
            return sb.toString();
        }
    }

    // ── Word .doc ─────────────────────────────────────────────────────
    private String extractDoc(Path file) throws Exception {
        try (HWPFDocument doc = new HWPFDocument(Files.newInputStream(file));
             WordExtractor extractor = new WordExtractor(doc)) {
            return extractor.getText();
        }
    }

    // ── Excel .xlsx ───────────────────────────────────────────────────
    private String extractXlsx(Path file) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook(Files.newInputStream(file))) {
            return workbookToText(wb);
        }
    }

    // ── Excel .xls ────────────────────────────────────────────────────
    private String extractXls(Path file) throws Exception {
        try (HSSFWorkbook wb = new HSSFWorkbook(Files.newInputStream(file))) {
            return workbookToText(wb);
        }
    }

    private String workbookToText(org.apache.poi.ss.usermodel.Workbook wb) {
        StringBuilder sb = new StringBuilder();
        for (int s = 0; s < wb.getNumberOfSheets(); s++) {
            org.apache.poi.ss.usermodel.Sheet sheet = wb.getSheetAt(s);
            sb.append("=== Sheet: ").append(sheet.getSheetName()).append(" ===\n");
            for (org.apache.poi.ss.usermodel.Row row : sheet) {
                for (org.apache.poi.ss.usermodel.Cell cell : row) {
                    sb.append(cellValue(cell)).append('\t');
                }
                sb.append('\n');
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    private String cellValue(org.apache.poi.ss.usermodel.Cell cell) {
        return switch (cell.getCellType()) {
            case STRING  -> cell.getStringCellValue();
            case NUMERIC -> {
                double d = cell.getNumericCellValue();
                yield d == Math.floor(d) ? String.valueOf((long) d) : String.valueOf(d);
            }
            case BOOLEAN -> String.valueOf(cell.getBooleanCellValue());
            case FORMULA -> cell.getCellFormula();
            default      -> "";
        };
    }

    // ── PPT .pptx ─────────────────────────────────────────────────────
    private String extractPptx(Path file) throws Exception {
        try (XMLSlideShow ppt = new XMLSlideShow(Files.newInputStream(file))) {
            return slidesToText(ppt.getSlides());
        }
    }

    // ── PPT .ppt ──────────────────────────────────────────────────────
    private String extractPpt(Path file) throws Exception {
        try (HSLFSlideShow ppt = new HSLFSlideShow(Files.newInputStream(file))) {
            return slidesToText(ppt.getSlides());
        }
    }

    private String slidesToText(List<? extends Slide<?, ?>> slides) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < slides.size(); i++) {
            sb.append("=== 第 ").append(i + 1).append(" 页 ===\n");
            for (Object shape : slides.get(i).getShapes()) {
                if (shape instanceof TextShape<?, ?> ts) {
                    String t = ts.getText();
                    if (t != null && !t.isBlank()) sb.append(t).append('\n');
                }
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    // ── 纯文本 ────────────────────────────────────────────────────────
    private String extractPlainText(Path file) throws Exception {
        // 先尝试 UTF-8，失败则用系统默认编码
        try {
            return Files.readString(file);
        } catch (Exception e) {
            return Files.readString(file, Charset.defaultCharset());
        }
    }

    private static String extension(String filename) {
        int dot = filename.lastIndexOf('.');
        return dot < 0 ? "" : filename.substring(dot + 1);
    }
}