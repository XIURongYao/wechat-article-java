package com.dashuyu.wechat.service;

import com.dashuyu.wechat.model.ArticleContent;
import com.dashuyu.wechat.model.ArticleInfo;
import org.apache.pdfbox.multipdf.PDFMergerUtility;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * PDF生成任务管理（异步）。
 *
 * 前端轮询 /api/pdf/status 获取进度，完成后调 /api/pdf/download 下载。
 * PDF生成到文件，避免byte[]占满内存。
 */
@Service
public class PdfGenerationService {

    private static final Logger log = LoggerFactory.getLogger(PdfGenerationService.class);
    /** 每批抓取并生成PDF的文章数（越小越省内存） */
    private static final int FETCH_BATCH = 10;

    private final ArticleFetchService fetchService;
    private final PdfService pdfService;
    private final ArticleCacheService cacheService;

    // 任务状态（volatile保证可见性，单写多读）
    private volatile String state = "idle";   // idle / running / done / error
    private volatile String message = "";
    private volatile int current = 0;
    private volatile int total = 0;
    private volatile File pdfFile;

    public PdfGenerationService(ArticleFetchService fetchService, PdfService pdfService,
                                 ArticleCacheService cacheService) {
        this.fetchService = fetchService;
        this.pdfService = pdfService;
        this.cacheService = cacheService;
    }

    /**
     * 异步开始生成PDF（分批抓取+立即生成，避免全部文章堆在内存中）
     */
    @Async
    public void start(List<String> links, String title, String sortOrder) {
        // 按发布时间排序（asc=正序最早在前, desc=倒序最新在前）
        links = sortLinksByPublishTime(links, sortOrder);

        state = "running";
        total = links.size();
        current = 0;
        message = "开始抓取文章...";
        pdfFile = null;

        List<File> batchPdfFiles = new ArrayList<>();
        int cacheHit = 0;
        int processedCount = 0;

        // 分批处理：每 FETCH_BATCH 篇抓取并生成一批PDF，然后释放内存
        int batchCount = (total + FETCH_BATCH - 1) / FETCH_BATCH;

        for (int bi = 0; bi < batchCount; bi++) {
            int startIdx = bi * FETCH_BATCH;
            int endIdx = Math.min(startIdx + FETCH_BATCH, total);

            // ---- 抓取本批文章 ----
            List<ArticleContent> batch = new ArrayList<>();
            for (int i = startIdx; i < endIdx; i++) {
                current = i;
                String url = links.get(i);

                // 1. 先查缓存
                ArticleContent c = cacheService.loadArticle(url);
                if (c != null) {
                    batch.add(c);
                    cacheHit++;
                    log.info("[{}/{}] {} (缓存)", i + 1, total, c.getTitle());
                    message = "正在加载缓存第 " + (i + 1) + "/" + total + " 篇 (已命中" + cacheHit + ")";
                    continue;
                }

                // 2. 缓存未命中，抓取
                message = "正在抓取第 " + (i + 1) + "/" + total + " 篇";
                try {
                    c = fetchService.fetch(url);
                    batch.add(c);
                    cacheService.saveArticle(c);
                    log.info("[{}/{}] {}", i + 1, total, c.getTitle());
                } catch (Exception e) {
                    log.warn("抓取失败 {}: {}", url, e.getMessage());
                    message = "第 " + (i + 1) + " 篇抓取失败: " + e.getMessage();
                }
                // 礼貌延迟
                try {
                    Thread.sleep(800);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }

            processedCount += batch.size();
            log.info("批次 {}/{} 抓取完成: {}篇 (累计{}/{})", bi + 1, batchCount,
                    batch.size(), processedCount, total);

            // ---- 立即生成本批PDF，然后释放本批文章 ----
            current = processedCount;
            message = "正在生成PDF 第" + (bi + 1) + "/" + batchCount + " 批 (" + processedCount + "/" + total + "篇)...";
            try {
                File batchPdf = File.createTempFile("wechat_batch_" + (bi + 1) + "_", ".pdf");
                batchPdf.deleteOnExit();
                pdfService.generateSingleBatch(batch, title, bi == 0, total, batchPdf);
                batchPdfFiles.add(batchPdf);
            } catch (Exception e) {
                log.error("批次 {} PDF生成失败", bi + 1, e);
                // 清理已生成的临时文件
                for (File f : batchPdfFiles) {
                    f.delete();
                }
                state = "error";
                message = "PDF生成失败(批次" + (bi + 1) + "): " + e.getMessage();
                return;
            }

            // 释放本批文章的内存（关键！）
            batch.clear();
            batch = null;
            System.gc();
        }

        log.info("抓取阶段完成: 总{}篇, 缓存命中{}篇, 新抓取{}篇", processedCount, cacheHit, processedCount - cacheHit);

        // ---- 合并所有批次PDF ----
        current = total;
        message = "正在合并 " + batchPdfFiles.size() + " 个批次PDF...";
        try {
            File output = new File(System.getProperty("java.io.tmpdir"),
                    "wechat_articles_" + System.currentTimeMillis() + ".pdf");

            if (batchPdfFiles.size() == 1) {
                // 只有一个批次，直接重命名
                batchPdfFiles.get(0).renameTo(output);
            } else {
                PDFMergerUtility merger = new PDFMergerUtility();
                for (File f : batchPdfFiles) {
                    merger.addSource(f);
                }
                merger.setDestinationFileName(output.getAbsolutePath());
                merger.mergeDocuments(null);
            }

            // 清理临时批次文件
            for (File f : batchPdfFiles) {
                if (!f.delete()) {
                    f.deleteOnExit();
                }
            }

            pdfFile = output;
            state = "done";
            message = "完成！共 " + processedCount + " 篇文章";
            log.info("PDF生成完成: {} ({} KB)", output.getName(), output.length() / 1024);
        } catch (Exception e) {
            log.error("PDF合并失败", e);
            state = "error";
            message = "PDF合并失败: " + e.getMessage();
        }
    }

    /**
     * 获取任务状态
     */
    public Map<String, Object> getStatus() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("state", state);
        m.put("message", message);
        m.put("current", current);
        m.put("total", total);
        m.put("hasPdf", pdfFile != null && pdfFile.exists() && "done".equals(state));
        return m;
    }

    /**
     * 获取生成的PDF文件
     */
    public File getPdfFile() {
        return pdfFile;
    }

    public boolean isRunning() {
        return "running".equals(state);
    }

    /**
     * 按发布时间排序。asc=正序(最早在前)，desc=倒序(最新在前)。
     * 时间取自链接缓存(ArticleInfo.createTime)；查不到的链接排到两端且保持原相对顺序。
     */
    private List<String> sortLinksByPublishTime(List<String> links, String sortOrder) {
        final boolean desc = "desc".equalsIgnoreCase(sortOrder);
        Map<String, Long> timeByLink = new HashMap<>();
        List<ArticleInfo> cached = cacheService.loadLinks();
        if (cached != null) {
            for (ArticleInfo a : cached) {
                if (a.getLink() != null) {
                    timeByLink.put(a.getLink(), a.getCreateTime());
                }
            }
        }
        List<String> sorted = new ArrayList<>(links);
        sorted.sort((l1, l2) -> {
            long t1 = timeByLink.getOrDefault(l1, 0L);
            long t2 = timeByLink.getOrDefault(l2, 0L);
            return desc ? Long.compare(t2, t1) : Long.compare(t1, t2);
        });
        log.info("链接已按发布时间{}排序: 共{}篇 (其中{}篇有发布时间)",
                desc ? "倒序(最新在前)" : "正序(最早在前)",
                links.size(), timeByLink.size());
        return sorted;
    }

    public void reset() {
        // 清理旧文件
        if (pdfFile != null && pdfFile.exists()) {
            pdfFile.delete();
        }
        state = "idle";
        message = "";
        current = 0;
        total = 0;
        pdfFile = null;
    }
}
