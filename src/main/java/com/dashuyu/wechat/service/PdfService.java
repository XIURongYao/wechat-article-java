package com.dashuyu.wechat.service;

import com.dashuyu.wechat.config.WechatProperties;
import com.dashuyu.wechat.model.ArticleContent;
import com.dashuyu.wechat.model.ContentBlock;
import com.openhtmltopdf.pdfboxout.PdfRendererBuilder;
import org.apache.pdfbox.multipdf.PDFMergerUtility;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Base64;
import java.util.Date;
import java.util.List;

/**
 * PDF生成服务：把多篇文章渲染成HTML，用 OpenHTMLtoPDF 转成PDF。
 *
 * 分批生成策略：每 BATCH_SIZE 篇文章生成一个PDF，最后用PDFBox合并。
 * 避免一次性构建巨大HTML字符串导致OOM。
 *
 * 支持中文（注册系统字体）、图片（base64内嵌）、分页。
 */
@Service
public class PdfService {

    private static final Logger log = LoggerFactory.getLogger(PdfService.class);
    private static final int BATCH_SIZE = 10;

    private final WechatProperties props;

    public PdfService(WechatProperties props) {
        this.props = props;
    }

    /**
     * 生成单批PDF，直接写入文件（避免ByteArrayOutputStream占用额外内存）。
     *
     * @param articles   本批文章列表（调用后可释放）
     * @param title      合集标题
     * @param firstBatch 是否第一批（带封面）
     * @param totalCount 总文章数
     * @param batchPdf   输出到的临时PDF文件
     */
    public void generateSingleBatch(List<ArticleContent> articles, String title,
                                     boolean firstBatch, int totalCount, File batchPdf) throws Exception {
        log.info("生成批次PDF: {}篇, 带封面={}", articles.size(), firstBatch);
        String html = buildHtml(articles, title, firstBatch, totalCount);

        // 直接写入文件，不经过ByteArrayOutputStream
        PdfRendererBuilder builder = new PdfRendererBuilder();
        builder.useFastMode();
        registerFont(builder);
        builder.withHtmlContent(html, null);
        try (FileOutputStream fos = new FileOutputStream(batchPdf)) {
            builder.toStream(fos);
            builder.run();
        } catch (Exception e) {
            batchPdf.delete();
            throw e;
        }

        log.info("批次PDF写入完成: {} ({} KB)", batchPdf.getName(), batchPdf.length() / 1024);
    }

    /**
     * 分批生成PDF并合并到输出文件（内存友好版：直接写文件，小批次）。
     *
     * @param articles   文章列表
     * @param title      合集标题
     * @param outputFile 最终PDF输出文件
     */
    public void generatePdfToFile(List<ArticleContent> articles, String title, File outputFile) throws Exception {
        log.info("开始分批生成PDF，文章数: {}, 批大小: {}", articles.size(), BATCH_SIZE);

        java.util.List<File> batchPdfs = new java.util.ArrayList<>();
        int total = articles.size();
        int batchCount = (total + BATCH_SIZE - 1) / BATCH_SIZE;

        for (int i = 0; i < total; i += BATCH_SIZE) {
            int end = Math.min(i + BATCH_SIZE, total);
            List<ArticleContent> batch = articles.subList(i, end);
            int batchNum = i / BATCH_SIZE + 1;

            log.info("生成批次 {}/{}: 文章[{}-{}]", batchNum, batchCount, i, end - 1);

            File batchPdf = File.createTempFile("wechat_batch_" + batchNum + "_", ".pdf");
            batchPdf.deleteOnExit();
            generateSingleBatch(batch, title, i == 0, total, batchPdf);
            batchPdfs.add(batchPdf);
        }

        // 合并所有批次PDF
        log.info("合并 {} 个批次PDF到: {}", batchPdfs.size(), outputFile.getName());
        PDFMergerUtility merger = new PDFMergerUtility();
        for (File batchPdf : batchPdfs) {
            merger.addSource(batchPdf);
        }
        merger.setDestinationFileName(outputFile.getAbsolutePath());
        merger.mergeDocuments(null);

        // 清理临时文件
        for (File batchPdf : batchPdfs) {
            if (!batchPdf.delete()) {
                batchPdf.deleteOnExit();
            }
        }

        log.info("PDF生成完成: {} ({} KB)", outputFile.getName(), outputFile.length() / 1024);
    }

    // ==================== HTML构建 ====================

    private String buildHtml(List<ArticleContent> articles, String title, boolean withCover, int totalCount) {
        StringBuilder sb = new StringBuilder(256 * 1024); // 预分配256KB减少扩容
        sb.append("<!DOCTYPE html><html><head><meta charset='UTF-8'/>");
        sb.append("<style>");
        sb.append("@page { size: A4; margin: 20mm 18mm 18mm 18mm; }");
        sb.append("* { margin: 0; padding: 0; box-sizing: border-box; }");
        sb.append("body { font-family: 'Microsoft YaHei','SimSun',sans-serif; ");
        sb.append("font-size: 10.5pt; line-height: 1.8; color: #333; }");
        // 封面
        sb.append(".cover { text-align: center; padding-top: 200px; page-break-after: always; }");
        sb.append(".cover h1 { font-size: 26pt; margin-bottom: 16px; }");
        sb.append(".cover .info { font-size: 11pt; color: #888; margin-top: 8px; }");
        // 文章
        sb.append(".article { page-break-before: always; }");
        sb.append(".article:first-of-type { page-break-before: avoid; }");
        sb.append(".article-title { font-size: 17pt; font-weight: bold; line-height: 1.4; ");
        sb.append("margin-bottom: 6px; }");
        sb.append(".meta { font-size: 9pt; color: #999; margin-bottom: 12px; ");
        sb.append("border-bottom: 1px solid #eee; padding-bottom: 8px; }");
        sb.append(".content p { margin: 6px 0; text-indent: 2em; }");
        sb.append(".content img { max-width: 100%; display: block; margin: 10px auto; }");
        sb.append("</style></head><body>");

        // 封面（仅第一批）
        if (withCover) {
            sb.append("<div class='cover'>");
            sb.append("<h1>").append(escapeHtml(title)).append("</h1>");
            sb.append("<div class='info'>共 ").append(totalCount).append(" 篇文章</div>");
            sb.append("<div class='info'>").append(new SimpleDateFormat("yyyy-MM-dd").format(new Date()))
              .append(" 生成</div>");
            sb.append("</div>");
        }

        // 各篇文章
        for (ArticleContent article : articles) {
            sb.append("<div class='article'>");
            sb.append("<div class='article-title'>").append(escapeHtml(article.getTitle())).append("</div>");
            // 元信息
            sb.append("<div class='meta'>");
            if (article.getAccount() != null && !article.getAccount().isEmpty()) {
                sb.append("公众号: ").append(escapeHtml(article.getAccount()));
            }
            if (article.getAuthor() != null && !article.getAuthor().isEmpty()) {
                sb.append("  |  作者: ").append(escapeHtml(article.getAuthor()));
            }
            if (article.getPublishTime() != null && !article.getPublishTime().isEmpty()) {
                sb.append("  |  ").append(escapeHtml(article.getPublishTime()));
            }
            sb.append("</div>");
            // 正文
            sb.append("<div class='content'>");
            for (ContentBlock block : article.getBlocks()) {
                if ("text".equals(block.getType())) {
                    String text = block.getText();
                    if ("\n".equals(text)) {
                        sb.append("<br/>");
                    } else {
                        sb.append("<p>").append(escapeHtml(text)).append("</p>");
                    }
                } else if ("image".equals(block.getType()) && block.getImageData() != null) {
                    String mime = guessMime(block.getImageUrl());
                    String b64 = Base64.getEncoder().encodeToString(block.getImageData());
                    sb.append("<img src='data:").append(mime).append(";base64,").append(b64).append("'/>");
                    // 编码后立即释放原始字节（base64字符串已就绪，不再需要byte[]）
                    block.setImageData(null);
                }
            }
            sb.append("</div>"); // content
            sb.append("</div>"); // article
        }

        sb.append("</body></html>");
        return sb.toString();
    }

    // ==================== 字体注册 ====================

    private void registerFont(PdfRendererBuilder builder) {
        // 优先使用配置的字体路径
        if (props.getFontPath() != null && !props.getFontPath().isEmpty()) {
            File f = new File(props.getFontPath());
            if (f.exists()) {
                builder.useFont(f, "Microsoft YaHei");
                log.info("使用字体: {}", f.getAbsolutePath());
                return;
            }
        }
        // 自动探测系统字体
        String[] candidates = {
                "C:/Windows/Fonts/msyh.ttc",
                "C:/Windows/Fonts/msyh.ttf",
                "C:/Windows/Fonts/simhei.ttf",
                "C:/Windows/Fonts/simsun.ttc",
                "C:/Windows/Fonts/simkai.ttf",
                "/System/Library/Fonts/PingFang.ttc",
                "/usr/share/fonts/truetype/wqy/wqy-microhei.ttc"
        };
        for (String path : candidates) {
            File f = new File(path);
            if (f.exists()) {
                try {
                    String fontName = path.contains("msyh") ? "Microsoft YaHei"
                            : path.contains("simhei") ? "SimHei"
                            : path.contains("simsun") ? "SimSun"
                            : path.contains("PingFang") ? "PingFang SC"
                            : "WenQuanYi";
                    builder.useFont(f, fontName);
                    log.info("注册字体: {} as {}", f.getAbsolutePath(), fontName);
                    return;
                } catch (Exception e) {
                    log.warn("注册字体失败 {}: {}", path, e.getMessage());
                }
            }
        }
        log.warn("未找到中文字体，PDF中文可能显示为方框");
    }

    // ==================== 工具方法 ====================

    private String escapeHtml(String s) {
        if (s == null) return "";
        // 移除XML 1.0 非法的控制字符（除了 \\t \\n \\r）
        s = s.replaceAll("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F\\x7F]", "");
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&apos;");
    }

    private String guessMime(String url) {
        if (url == null) return "image/jpeg";
        String lower = url.toLowerCase();
        if (lower.contains(".png")) return "image/png";
        if (lower.contains(".gif")) return "image/gif";
        if (lower.contains(".webp")) return "image/webp";
        return "image/jpeg";
    }
}
