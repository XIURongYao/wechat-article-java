package com.dashuyu.wechat.service;

import com.dashuyu.wechat.model.ArticleContent;
import com.dashuyu.wechat.model.ContentBlock;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.select.Elements;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.concurrent.TimeUnit;

/**
 * 文章正文抓取服务：抓取单篇微信文章，解析标题/作者/时间/正文段落与图片。
 *
 * 用 OkHttp 抓 HTML，Jsoup 解析，OkHttp 下载图片。
 */
@Service
public class ArticleFetchService {

    private static final Logger log = LoggerFactory.getLogger(ArticleFetchService.class);
    private static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";

    private final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .build();

    /**
     * 抓取并解析一篇文章
     */
    public ArticleContent fetch(String url) throws Exception {
        String html = fetchHtml(url);
        Document doc = Jsoup.parse(html);

        ArticleContent content = new ArticleContent();
        content.setUrl(url);

        // 标题
        Element titleEl = doc.selectFirst("#activity-name");
        content.setTitle(clean(titleEl != null ? titleEl.text() : ""));

        // 公众号
        Element accEl = doc.selectFirst("#js_name");
        content.setAccount(clean(accEl != null ? accEl.text() : ""));

        // 作者
        Element authorEl = doc.selectFirst("#meta_content .rich_media_meta_text");
        content.setAuthor(clean(authorEl != null ? authorEl.text() : ""));

        // 发布时间
        Element timeEl = doc.selectFirst("#publish_time");
        content.setPublishTime(clean(timeEl != null ? timeEl.text() : ""));

        // 正文：遍历 #js_content 下的所有节点
        Element contentEl = doc.selectFirst("#js_content");
        if (contentEl != null) {
            walkContent(contentEl, content.getBlocks());
        }

        // 下载图片
        downloadImages(content);

        log.info("抓取完成: {} | {} | {}段{}图",
                content.getTitle(), content.getAccount(),
                content.getBlocks().stream().filter(b -> "text".equals(b.getType())).count(),
                content.getBlocks().stream().filter(b -> "image".equals(b.getType())).count());

        return content;
    }

    // ==================== 正文遍历 ====================

    /**
     * 深度遍历正文节点，按顺序提取文本段落和图片
     */
    private void walkContent(Element root, java.util.List<ContentBlock> blocks) {
        for (Node node : root.childNodes()) {
            collectNode(node, blocks);
        }
        // 合并连续文本块
        mergeTextBlocks(blocks);
    }

    private void collectNode(Node node, java.util.List<ContentBlock> blocks) {
        if (node instanceof TextNode) {
            String text = clean(((TextNode) node).text());
            if (!text.isEmpty()) {
                blocks.add(ContentBlock.text(text));
            }
            return;
        }
        if (!(node instanceof Element)) {
            return;
        }
        Element el = (Element) node;
        String tag = el.tagName();

        // 图片
        if ("img".equals(tag)) {
            String src = el.absUrl("data-src");
            if (src == null || src.isEmpty()) {
                src = el.absUrl("src");
            }
            if (src != null && !src.isEmpty() && src.startsWith("http")) {
                blocks.add(ContentBlock.image(src));
            }
            return;
        }

        // 段落/分节：收集其内部文本
        if ("p".equals(tag) || "section".equals(tag) || "h1".equals(tag)
                || "h2".equals(tag) || "h3".equals(tag) || "blockquote".equals(tag)
                || "li".equals(tag)) {
            String text = clean(el.text());
            if (!text.isEmpty()) {
                blocks.add(ContentBlock.text(text));
            }
            // 段落内可能还有图片，递归收集
            Elements imgs = el.select("img");
            for (Element img : imgs) {
                String src = img.absUrl("data-src");
                if (src == null || src.isEmpty()) {
                    src = img.absUrl("src");
                }
                if (src != null && src.startsWith("http")) {
                    blocks.add(ContentBlock.image(src));
                }
            }
            return;
        }

        // br：换行
        if ("br".equals(tag)) {
            blocks.add(ContentBlock.text("\n"));
            return;
        }

        // 其他元素：递归
        for (Node child : el.childNodes()) {
            collectNode(child, blocks);
        }
    }

    /**
     * 合并连续的文本块
     */
    private void mergeTextBlocks(java.util.List<ContentBlock> blocks) {
        java.util.List<ContentBlock> merged = new java.util.ArrayList<>();
        StringBuilder buf = new StringBuilder();
        for (ContentBlock b : blocks) {
            if ("text".equals(b.getType())) {
                buf.append(b.getText());
            } else {
                if (buf.length() > 0) {
                    String t = buf.toString().trim();
                    if (!t.isEmpty()) {
                        merged.add(ContentBlock.text(t));
                    }
                    buf.setLength(0);
                }
                merged.add(b);
            }
        }
        if (buf.length() > 0) {
            String t = buf.toString().trim();
            if (!t.isEmpty()) {
                merged.add(ContentBlock.text(t));
            }
        }
        blocks.clear();
        blocks.addAll(merged);
    }

    // ==================== 图片下载 ====================

    private void downloadImages(ArticleContent content) {
        for (ContentBlock b : content.getBlocks()) {
            if (!"image".equals(b.getType())) continue;
            try {
                byte[] data = downloadImage(b.getImageUrl());
                b.setImageData(data);
                // 读取尺寸
                try (ByteArrayInputStream bis = new ByteArrayInputStream(data)) {
                    BufferedImage img = ImageIO.read(bis);
                    if (img != null) {
                        b.setWidth(img.getWidth());
                        b.setHeight(img.getHeight());
                    }
                }
            } catch (Exception e) {
                log.warn("图片下载失败: {} - {}", b.getImageUrl(), e.getMessage());
            }
        }
    }

    private byte[] downloadImage(String url) throws Exception {
        Request request = new Request.Builder()
                .url(url)
                .header("User-Agent", UA)
                .header("Referer", "https://mp.weixin.qq.com/")
                .get()
                .build();
        try (Response resp = client.newCall(request).execute()) {
            if (resp.body() == null) return new byte[0];
            return resp.body().bytes();
        }
    }

    // ==================== 工具方法 ====================

    private String fetchHtml(String url) throws Exception {
        Request request = new Request.Builder()
                .url(url)
                .header("User-Agent", UA)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "zh-CN,zh;q=0.9")
                .get()
                .build();
        try (Response resp = client.newCall(request).execute()) {
            if (resp.body() == null) return "";
            return resp.body().string();
        }
    }

    private String clean(String s) {
        if (s == null) return "";
        return s.replaceAll("[\\u200b\\u200c\\u200d\\ufeff\\u00a0]", "").trim();
    }
}
