package com.dashuyu.wechat.service;

import com.dashuyu.wechat.config.WechatProperties;
import com.dashuyu.wechat.model.ArticleContent;
import com.dashuyu.wechat.model.ArticleInfo;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

/**
 * 文章缓存服务。
 *
 * 两层缓存：
 * 1. 链接列表缓存 — article_links.json，避免重新扫码获取377条链接
 * 2. 正文内容缓存 — articles/<md5>.json，避免重新抓取377篇正文+图片
 *
 * 缓存目录：{work-dir}/cache/
 */
@Service
public class ArticleCacheService {

    private static final Logger log = LoggerFactory.getLogger(ArticleCacheService.class);

    private final ObjectMapper mapper = new ObjectMapper();

    private final File cacheDir;
    private final File linksFile;
    private final File articlesDir;

    public ArticleCacheService(WechatProperties props) {
        this.cacheDir = new File(props.getWorkDir(), "cache");
        this.linksFile = new File(cacheDir, "article_links.json");
        this.articlesDir = new File(cacheDir, "articles");
        // 确保目录存在
        cacheDir.mkdirs();
        articlesDir.mkdirs();
    }

    // ==================== 链接列表缓存 ====================

    /**
     * 保存链接列表到缓存
     */
    public void saveLinks(List<ArticleInfo> articles) {
        try {
            mapper.writeValue(linksFile, articles);
            log.info("链接缓存已保存: {} 篇 → {}", articles.size(), linksFile.getAbsolutePath());
        } catch (Exception e) {
            log.warn("保存链接缓存失败: {}", e.getMessage());
        }
    }

    /**
     * 从缓存加载链接列表
     */
    public List<ArticleInfo> loadLinks() {
        if (!linksFile.exists()) {
            return null;
        }
        try {
            List<ArticleInfo> list = mapper.readValue(linksFile,
                    new TypeReference<List<ArticleInfo>>() {});
            log.info("链接缓存已加载: {} 篇 ← {}", list.size(), linksFile.getAbsolutePath());
            return list;
        } catch (Exception e) {
            log.warn("加载链接缓存失败: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 是否有缓存的链接
     */
    public boolean hasCachedLinks() {
        return linksFile.exists();
    }

    /**
     * 获取缓存链接的信息
     */
    public String getLinksCacheInfo() {
        if (!linksFile.exists()) return null;
        List<ArticleInfo> links = loadLinks();
        if (links == null || links.isEmpty()) return null;
        return links.size() + "篇 (缓存于 " +
                new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm").format(
                        new java.util.Date(linksFile.lastModified())) + ")";
    }

    // ==================== 正文内容缓存 ====================

    /**
     * 保存单篇文章到缓存
     */
    public void saveArticle(ArticleContent content) {
        if (content == null || content.getUrl() == null) return;
        try {
            File f = new File(articlesDir, urlToHash(content.getUrl()) + ".json");
            mapper.writeValue(f, content);
        } catch (Exception e) {
            log.warn("保存文章缓存失败: {} - {}", content.getTitle(), e.getMessage());
        }
    }

    /**
     * 从缓存加载单篇文章
     */
    public ArticleContent loadArticle(String url) {
        if (url == null) return null;
        File f = new File(articlesDir, urlToHash(url) + ".json");
        if (!f.exists()) return null;
        try {
            return mapper.readValue(f, ArticleContent.class);
        } catch (Exception e) {
            log.warn("加载文章缓存失败: {} - {}", url, e.getMessage());
            return null;
        }
    }

    /**
     * 是否有该文章的缓存
     */
    public boolean hasCachedArticle(String url) {
        if (url == null) return false;
        return new File(articlesDir, urlToHash(url) + ".json").exists();
    }

    /**
     * 统计已缓存的文章数量
     */
    public int getCachedArticleCount() {
        File[] files = articlesDir.listFiles((d, name) -> name.endsWith(".json"));
        return files != null ? files.length : 0;
    }

    // ==================== 清理 ====================

    /**
     * 清除全部缓存（链接 + 正文）
     */
    public void clearAll() {
        deleteDir(articlesDir);
        articlesDir.mkdirs();
        if (linksFile.exists()) linksFile.delete();
        log.info("缓存已全部清除");
    }

    /**
     * 只清除正文缓存（保留链接）
     */
    public void clearArticles() {
        deleteDir(articlesDir);
        articlesDir.mkdirs();
        log.info("正文缓存已清除");
    }

    private void deleteDir(File dir) {
        if (dir == null || !dir.exists()) return;
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.isDirectory()) {
                    deleteDir(f);
                } else {
                    f.delete();
                }
            }
        }
        dir.delete();
    }

    // ==================== 工具 ====================

    /**
     * URL → MD5哈希（用作文件名，避免特殊字符问题）
     */
    private String urlToHash(String url) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] digest = md.digest(url.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            // fallback: 用URL的hashCode
            return Integer.toHexString(url.hashCode());
        }
    }
}
