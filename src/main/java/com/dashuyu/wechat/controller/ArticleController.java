package com.dashuyu.wechat.controller;

import com.dashuyu.wechat.model.ArticleInfo;
import com.dashuyu.wechat.model.LoginStatus;
import com.dashuyu.wechat.model.PdfRequest;
import com.dashuyu.wechat.service.PdfGenerationService;
import com.dashuyu.wechat.service.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import javax.servlet.http.HttpServletRequest;
import java.io.File;
import java.net.URLEncoder;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 文章工具 REST 接口（仅扫码模式）
 *
 * 扫码模式: Playwright扫码登录 → 微信后台内部接口（全部已发布文章，需扫码）
 */
@RestController
public class ArticleController {

    private static final Logger log = LoggerFactory.getLogger(ArticleController.class);

    private final WechatApiService apiService;
    private final WechatLoginService loginService;
    private final PdfGenerationService pdfGenService;
    private final ArticleCacheService cacheService;

    public ArticleController(WechatApiService apiService,
                             WechatLoginService loginService,
                             PdfGenerationService pdfGenService,
                             ArticleCacheService cacheService) {
        this.apiService = apiService;
        this.loginService = loginService;
        this.pdfGenService = pdfGenService;
        this.cacheService = cacheService;
    }

    // ==================== 扫码模式 ====================

    /**
     * 启动扫码登录
     */
    @PostMapping("/api/login/start")
    public Map<String, Object> startLogin() {
        LoginStatus status = loginService.startLogin();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("state", status.getState());
        m.put("sessionId", status.getSessionId());
        m.put("message", status.getMessage());
        return m;
    }

    /**
     * 获取二维码图片
     */
    @GetMapping("/api/login/qr")
    public ResponseEntity<Resource> getQrCode(@RequestParam("sessionId") String sessionId) {
        String qrPath = loginService.getQrPath(sessionId);
        if (qrPath == null || !new File(qrPath).exists()) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_PNG)
                .body(new FileSystemResource(qrPath));
    }

    /**
     * 检测登录状态
     */
    @GetMapping("/api/login/status")
    public Map<String, Object> loginStatus(@RequestParam("sessionId") String sessionId) {
        LoginStatus status = loginService.checkStatus(sessionId);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("state", status.getState());
        m.put("sessionId", status.getSessionId());
        m.put("message", status.getMessage());
        m.put("cookies", status.getCookies());
        m.put("token", status.getToken());
        return m;
    }

    /**
     * 刷新二维码
     */
    @PostMapping("/api/login/refresh")
    public Map<String, Object> refreshQr() {
        LoginStatus status = loginService.refreshQr("");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("state", status.getState());
        m.put("sessionId", status.getSessionId());
        m.put("message", status.getMessage());
        return m;
    }

    /**
     * 通过扫码登录态获取全部已发布文章
     */
    @PostMapping("/api/articles/scan-links")
    public Map<String, Object> fetchScanLinks(HttpServletRequest req) throws Exception {
        String cookies = req.getHeader("X-Wechat-Cookies");
        String token = req.getHeader("X-Wechat-Token");

        if (cookies == null || cookies.isEmpty()) {
            throw new RuntimeException("请先扫码登录，未获取到cookie");
        }
        if (token == null || token.isEmpty()) {
            throw new RuntimeException("请先扫码登录，未获取到token");
        }

        log.info("扫码获取全部已发布文章, cookieLen={}, token={}",
                cookies.length(), token.substring(0, Math.min(8, token.length())));

        // 每拉完一页就增量保存缓存，防止中途cookie过期或其他错误导致前功尽弃
        List<ArticleInfo> articles = apiService.fetchArticlesByScan(
                cookies, token, null, cacheService::saveLinks);

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("total", articles.size());
        m.put("articles", articles);
        m.put("cached", true);
        return m;
    }

    // ==================== PDF生成 ====================

    /**
     * 开始生成PDF（异步）
     */
    @PostMapping("/api/pdf/start")
    public Map<String, Object> startPdf(@RequestBody PdfRequest req) {
        if (pdfGenService.isRunning()) {
            throw new RuntimeException("已有PDF生成任务进行中，请等待完成");
        }
        if (req.getLinks() == null || req.getLinks().isEmpty()) {
            throw new RuntimeException("请提供文章链接列表");
        }
        String title = req.getTitle() != null && !req.getTitle().isEmpty()
                ? req.getTitle() : "公众号文章合集";
        String sortOrder = req.getSortOrder() != null ? req.getSortOrder() : "asc";
        pdfGenService.reset();
        pdfGenService.start(req.getLinks(), title, sortOrder);

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("message", "PDF生成已启动");
        m.put("count", req.getLinks().size());
        return m;
    }

    /**
     * 查询PDF生成进度
     */
    @GetMapping("/api/pdf/status")
    public Map<String, Object> pdfStatus() {
        return pdfGenService.getStatus();
    }

    /**
     * 下载生成的PDF
     */
    @GetMapping("/api/pdf/download")
    public ResponseEntity<Resource> downloadPdf(
            @RequestParam(value = "name", defaultValue = "公众号文章合集") String name) {
        File pdf = pdfGenService.getPdfFile();
        if (pdf == null || !pdf.exists()) {
            return ResponseEntity.notFound().build();
        }
        String filename;
        try {
            filename = URLEncoder.encode(name + ".pdf", "UTF-8").replace("+", "%20");
        } catch (Exception e) {
            filename = "wechat_articles.pdf";
        }
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_PDF);
        headers.set(HttpHeaders.CONTENT_DISPOSITION,
                "attachment; filename=\"" + filename + "\"; filename*=UTF-8''" + filename);
        headers.setContentLength(pdf.length());
        return ResponseEntity.ok().headers(headers).body(new FileSystemResource(pdf));
    }

    // ==================== 缓存管理 ====================

    /**
     * 查询缓存状态
     */
    @GetMapping("/api/cache/status")
    public Map<String, Object> cacheStatus() {
        Map<String, Object> m = new LinkedHashMap<>();
        String linksInfo = cacheService.getLinksCacheInfo();
        m.put("hasLinks", linksInfo != null);
        m.put("linksInfo", linksInfo);
        m.put("cachedArticles", cacheService.getCachedArticleCount());
        return m;
    }

    /**
     * 从缓存加载链接列表（无需重新扫码）
     */
    @GetMapping("/api/cache/links")
    public Map<String, Object> loadCachedLinks() {
        List<ArticleInfo> articles = cacheService.loadLinks();
        Map<String, Object> m = new LinkedHashMap<>();
        if (articles == null || articles.isEmpty()) {
            m.put("total", 0);
            m.put("articles", new java.util.ArrayList<>());
            m.put("message", "无缓存，请先获取文章");
        } else {
            m.put("total", articles.size());
            m.put("articles", articles);
            m.put("cached", true);
        }
        return m;
    }

    /**
     * 清除正文缓存（保留链接缓存）
     */
    @DeleteMapping("/api/cache/articles")
    public Map<String, Object> clearArticleCache() {
        cacheService.clearArticles();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("message", "正文缓存已清除");
        return m;
    }

    /**
     * 清除全部缓存
     */
    @DeleteMapping("/api/cache/all")
    public Map<String, Object> clearAllCache() {
        cacheService.clearAll();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("message", "全部缓存已清除");
        return m;
    }

    // ==================== 全局异常 ====================

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> handleError(Exception e) {
        log.error("接口异常", e);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("error", true);
        m.put("message", e.getMessage() != null ? e.getMessage() : e.toString());
        return ResponseEntity.badRequest().body(m);
    }
}
