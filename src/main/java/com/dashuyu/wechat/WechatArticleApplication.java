package com.dashuyu.wechat;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 微信公众号文章批量获取并合并PDF工具 - 启动类
 *
 * 启动后访问 http://localhost:8080
 */
@SpringBootApplication
public class WechatArticleApplication {

    public static void main(String[] args) {
        SpringApplication.run(WechatArticleApplication.class, args);
    }
}
