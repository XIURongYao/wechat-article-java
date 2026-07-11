package com.dashuyu.wechat.service;

import com.dashuyu.wechat.config.WechatProperties;
import com.dashuyu.wechat.model.ArticleInfo;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 微信公众号文章接口服务（扫码模式）。
 *
 * 通过扫码登录后提取的 cookie 与后台 token，调用微信后台内部接口
 * appmsg?action=list_ex&type=9 获取该公众号全部已发表文章。
 *
 * 不需要 AppID/AppSecret，普通订阅号即可使用。
 */
@Service
public class WechatApiService {

    private static final Logger log = LoggerFactory.getLogger(WechatApiService.class);
    /** 内部接口：已发表文章列表，通过 appmsg?action=list_ex&type=9 获取已群发/已发布文章 */
    private static final String PUBLISH_LIST_URL = "https://mp.weixin.qq.com/cgi-bin/appmsg?action=list_ex";

    private final WechatProperties props;
    private final ObjectMapper mapper = new ObjectMapper();
    private final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build();

    public WechatApiService(WechatProperties props) {
        this.props = props;
    }

    /**
     * 通过扫码登录后调微信后台内部接口获取全部已发表文章。
     *
     * 接口: cgi-bin/freepublish?action=list (微信后台"已发表"页面的内部接口)
     * 需要 cookie 和后台 token（从扫码登录提取）。
     *
     * 普通订阅号可用，不需要认证服务号。
     *
     * @param cookieHeader 登录cookie字符串（name=value; name2=value2）
     * @param token 微信后台token（从页面提取）
     * @param callback 进度回调
     * @param pageConsumer 每页完成后回调，可用来增量保存缓存（防止中途失败丢数据），可为null
     * @return 全部已发表文章列表
     */
    public List<ArticleInfo> fetchArticlesByScan(String cookieHeader, String token,
                                                  ProgressCallback callback,
                                                  Consumer<List<ArticleInfo>> pageConsumer) throws Exception {
        log.info("[scan] 开始获取已发表文章, cookieLen={}, token={}", cookieHeader.length(),
                token.length() > 8 ? token.substring(0, 8) + "..." : (token.isEmpty() ? "(空)" : token));

        int count = Math.min(props.getScanPageSize(), 20); // 微信后台上限20
        List<ArticleInfo> articles = new ArrayList<>();
        int begin = 0;
        int total = -1;
        int maxRetries = 3;

        while (true) {
            String url = PUBLISH_LIST_URL +
                    "&begin=" + begin +
                    "&count=" + count +
                    "&type=9" +
                    "&token=" + token +
                    "&lang=zh_CN&f=json&ajax=1";

            log.info("[list_ex type=9] 请求第{}页 begin={} count={}", (begin / count + 1), begin, count);

            // ---- 分页重试 ----
            JsonNode data = null;
            String respBody = null;
            int httpCode = 0;
            Exception lastError = null;

            for (int retry = 0; retry < maxRetries; retry++) {
                if (retry > 0) {
                    long waitMs = retry * 2000L;
                    log.info("[list_ex] 第{}次重试，等待{}ms...", retry, waitMs);
                    Thread.sleep(waitMs);
                }
                try {
                    Request request = new Request.Builder()
                            .url(url)
                            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
                                    "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36")
                            .header("Cookie", cookieHeader)
                            .header("Referer", "https://mp.weixin.qq.com/")
                            .header("X-Requested-With", "XMLHttpRequest")
                            .get()
                            .build();

                    try (Response resp = client.newCall(request).execute()) {
                        httpCode = resp.code();
                        respBody = resp.body() != null ? resp.body().string() : "";
                    }

                    // HTTP 5xx → 可重试
                    if (httpCode >= 500) {
                        log.warn("[list_ex] HTTP {} 服务端错误，将重试", httpCode);
                        lastError = new RuntimeException("HTTP " + httpCode + ": " +
                                respBody.substring(0, Math.min(200, respBody.length())));
                        continue;
                    }

                    // 返回HTML（cookie过期）→ 不可重试
                    if (respBody.trim().startsWith("<") || respBody.trim().startsWith("<!DOCTYPE")) {
                        log.error("[list_ex] 响应是HTML而非JSON, cookie可能已过期");
                        throw new RuntimeException("接口返回HTML，cookie可能已过期，请重新扫码登录");
                    }

                    // 解析JSON
                    try {
                        data = mapper.readTree(respBody);
                    } catch (Exception e) {
                        log.warn("[list_ex] JSON解析失败(第{}次): {}", retry + 1, e.getMessage());
                        lastError = e;
                        continue;
                    }

                    // 检查 base_resp
                    JsonNode baseResp = data.path("base_resp");
                    int ret = baseResp.path("ret").asInt(-1);
                    if (ret != 0) {
                        String errMsg = baseResp.path("err_msg").asText("未知错误");
                        log.error("[list_ex] 接口失败: ret={} errmsg={}", ret, errMsg);
                        throw new RuntimeException("list_ex接口失败(" + ret + "): " + errMsg);
                    }

                    // 成功
                    lastError = null;
                    break;

                } catch (RuntimeException e) {
                    throw e; // 不可重试的错误直接抛
                } catch (Exception e) {
                    log.warn("[list_ex] 请求异常(第{}次): {}", retry + 1, e.getMessage());
                    lastError = e;
                    // 继续重试
                }
            }

            if (lastError != null) {
                log.error("[list_ex] 重试{}次后仍失败", maxRetries);
                throw new RuntimeException("list_ex接口重试" + maxRetries + "次后仍失败: " + lastError.getMessage(), lastError);
            }

            log.info("[list_ex] HTTP {} 成功, 响应长度={}", httpCode, respBody.length());

            // ---- 解析本页数据 ----

            // appmsg?action=list_ex&type=9 响应结构:
            // { "app_msg_cnt": N, "app_msg_list": [ { "title", "link", "create_time", ... } ] }
            if (total < 0) {
                total = data.path("app_msg_cnt").asInt(0);
                log.info("[list_ex] 已发布文章共 {} 篇 (type=9)", total);
                if (callback != null) callback.onTotal(total);
            }

            JsonNode items = data.path("app_msg_list");
            if (!items.isArray() || items.size() == 0) break;

            for (JsonNode item : items) {
                int multiCnt = item.path("multi_appmsg_item_cnt").asInt(1);
                if (multiCnt > 1) {
                    addAppmsgArticle(articles, item);
                    JsonNode subItems = item.path("multi_appmsg_item_list");
                    if (subItems.isArray()) {
                        for (JsonNode sub : subItems) {
                            addAppmsgArticle(articles, sub);
                        }
                    }
                } else {
                    addAppmsgArticle(articles, item);
                }
            }

            log.info("[list_ex] 当前累计获取 {} 篇文章", articles.size());

            // ---- 增量保存（防止中途失败丢数据） ----
            if (pageConsumer != null) {
                try {
                    pageConsumer.accept(new ArrayList<>(articles));
                } catch (Exception e) {
                    log.warn("[list_ex] 增量保存回调异常: {}", e.getMessage());
                }
            }

            begin += count;
            if (callback != null) callback.onProgress(articles.size(), total);
            if (total > 0 && begin >= total) break;
            Thread.sleep(props.getRequestDelay());
        }

        log.info("[list_ex] 共获取 {} 篇文章", articles.size());
        articles.sort((a, b) -> Long.compare(a.getCreateTime(), b.getCreateTime()));
        return articles;
    }

    private void addAppmsgArticle(List<ArticleInfo> articles, JsonNode item) {
        String link = extractLink(item);
        String title = cleanText(item.path("title").asText(""));
        if (link.isEmpty()) {
            StringBuilder fields = new StringBuilder();
            item.fieldNames().forEachRemaining(f -> {
                if (fields.length() > 0) fields.append(", ");
                fields.append(f);
            });
            log.warn("[list_ex] 无法提取链接, title={}, 可用字段=[{}]",
                    title.length() > 40 ? title.substring(0, 40) + "..." : title,
                    fields.toString());
            return;
        }
        ArticleInfo a = new ArticleInfo();
        a.setTitle(title);
        a.setLink(link);
        a.setCreateTime(item.path("create_time").asLong(0));
        a.setAid(item.path("aid").asText(""));
        articles.add(a);
    }

    /**
     * 从文章条目中提取文章链接，多个字段兜底
     */
    private String extractLink(JsonNode item) {
        // 1. 直接 link 字段
        String link = item.path("link").asText("");
        if (!link.isEmpty()) return link;

        // 2. content_url 字段
        link = item.path("content_url").asText("");
        if (!link.isEmpty()) return link;

        // 3. url 字段
        link = item.path("url").asText("");
        if (!link.isEmpty()) return link;

        // 4. share_url 字段
        link = item.path("share_url").asText("");
        if (!link.isEmpty()) return link;

        // 5. 从 appmsgid 和 idx 拼预览链接(临时链接，可重定向到正式链接)
        int appmsgid = item.path("appmsgid").asInt(0);
        int idx = item.path("itemidx").asInt(item.path("idx").asInt(1));
        if (appmsgid > 0 && idx > 0) {
            // 微信内部预览链接格式
            return "https://mp.weixin.qq.com/s?appmsgid=" + appmsgid + "&itemidx=" + idx;
        }

        return "";
    }

    private String cleanText(String s) {
        if (s == null) return "";
        return s.replaceAll("[\\u200b\\u200c\\u200d\\ufeff\\u00a0]", "").trim();
    }

    /**
     * 进度回调接口
     */
    public interface ProgressCallback {
        void onTotal(int total);
        void onProgress(int fetched, int total);
    }
}
