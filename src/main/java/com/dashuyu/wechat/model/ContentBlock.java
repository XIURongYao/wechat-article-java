package com.dashuyu.wechat.model;

import lombok.Data;

/**
 * 文章正文内容块（文本或图片），按顺序排列
 */
@Data
public class ContentBlock {

    /** 类型: "text" 或 "image" */
    private String type;
    /** 文本内容(type=text时) */
    private String text;
    /** 图片URL(type=image时) */
    private String imageUrl;
    /** 下载后的图片字节(type=image时) */
    private byte[] imageData;
    /** 图片宽度 */
    private int width;
    /** 图片高度 */
    private int height;

    public static ContentBlock text(String text) {
        ContentBlock b = new ContentBlock();
        b.type = "text";
        b.text = text;
        return b;
    }

    public static ContentBlock image(String url) {
        ContentBlock b = new ContentBlock();
        b.type = "image";
        b.imageUrl = url;
        return b;
    }
}
