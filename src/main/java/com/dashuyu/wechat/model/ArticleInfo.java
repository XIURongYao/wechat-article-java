package com.dashuyu.wechat.model;

import lombok.Data;

/**
 * 文章链接信息（来自公众号后台文章列表）
 */
@Data
public class ArticleInfo {
    /** 文章标题 */
    private String title;
    /** 文章链接 */
    private String link;
    /** 发布时间戳(秒) */
    private long createTime;
    /** 文章aid */
    private String aid;

    public static ArticleInfo of(String title, String link, long createTime) {
        ArticleInfo a = new ArticleInfo();
        a.title = title;
        a.link = link;
        a.createTime = createTime;
        return a;
    }
}
