package com.dashuyu.wechat.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * 工具配置属性
 */
@Data
@Configuration
@ConfigurationProperties(prefix = "wechat")
public class WechatProperties {

    /** HTTP请求间隔(毫秒) */
    private long requestDelay = 1000;

    /** 工作目录(临时文件) */
    private String workDir = System.getProperty("java.io.tmpdir") + "/wechat-article-tool";

    /** 扫码登录超时(秒，默认180) */
    private int scanTimeout = 180;

    /** 中文字体路径，留空自动探测 */
    private String fontPath = "";

    /** 扫码模式是否使用无头浏览器（服务器部署时设为true，本地开发用false） */
    private boolean headless = false;

    /** 扫码模式每页拉取文章数（默认20，最大20） */
    private int scanPageSize = 20;
}
