package com.dashuyu.wechat.model;

import lombok.Data;

import java.util.List;

/**
 * PDF生成请求
 */
@Data
public class PdfRequest {
    /** 要下载的文章链接列表 */
    private List<String> links;
    /** 合集标题 */
    private String title;
    /** 排序方式: asc=正序(最早在前), desc=倒序(最新在前), 默认 asc */
    private String sortOrder;
}
