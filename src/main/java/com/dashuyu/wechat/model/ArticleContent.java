package com.dashuyu.wechat.model;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 一篇文章的完整内容
 */
@Data
public class ArticleContent {
    /** 原文链接 */
    private String url;
    /** 标题 */
    private String title;
    /** 公众号名称 */
    private String account;
    /** 作者 */
    private String author;
    /** 发布时间 */
    private String publishTime;
    /** 正文内容块 */
    private List<ContentBlock> blocks = new ArrayList<>();
}
