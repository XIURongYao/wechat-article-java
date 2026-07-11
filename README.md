# 微信公众号文章合集工具 (Java8 + SpringBoot)

把指定公众号的全部已发布文章抓取下来，合并成一个 PDF。
通过 **微信后台扫码登录**获取文章，无需 AppID/AppSecret、无需公众号认证、普通订阅号也能用。

## 技术栈

| 组件 | 技术 | 用途 |
|------|------|------|
| 框架 | SpringBoot 2.7.18 | Web 应用骨架 |
| 模板 | Thymeleaf | 前端页面 |
| 扫码登录 | Playwright | 弹出浏览器扫码登录，提取 cookie 与后台 token |
| HTTP 客户端 | OkHttp 4 | 调用微信后台内部接口 / 抓取文章 |
| HTML 解析 | Jsoup | 解析文章正文 |
| PDF 生成 | OpenHTMLtoPDF | HTML → PDF（支持中文+图片） |

## 环境要求

- JDK 8+
- Maven 3.6+
- 已安装 Playwright 浏览器：`mvn -DskipTests compile` 后首次运行会自动下载，或手动执行 `mvn exec:java` 触发初始化
- Windows 本地使用可直接看到浏览器扫码窗口；服务器部署请见下方 `headless` 配置

## 配置

编辑 `src/main/resources/application.yml`：

```yaml
wechat:
  headless: false        # 本地设为false（可见浏览器扫码窗口），服务器部署设为true
  scan-timeout: 180      # 扫码登录超时秒数
  scan-page-size: 20     # 每页拉取文章数（最大20）
  request-delay: 1000    # HTTP请求间隔(毫秒)
```

> 已无任何 AppID/AppSecret 等敏感信息，可直接提交仓库。

## 运行

```bash
# 编译打包
mvn clean package -DskipTests

# 运行
java -jar target/wechat-article-tool-1.0.0.jar

# 或开发模式
mvn spring-boot:run
```

启动后浏览器打开 **http://localhost:8080**

## 使用流程

1. **扫码登录** — 点"开始登录"，弹出的浏览器中扫码登录公众号后台
2. **获取文章** — 登录成功后点"获取文章"，自动拉取**全部**已发布文章
3. **生成PDF** — 勾选要导出的文章，输入合集标题，点"生成PDF"，完成后下载

## 项目结构

```
src/main/java/com/dashuyu/wechat/
├── WechatArticleApplication.java      # 启动类
├── config/
│   ├── WechatProperties.java          # 配置属性(扫码/请求间隔等)
│   └── WebConfig.java                 # MVC配置(CORS/异步)
├── model/
│   ├── ArticleInfo.java               # 文章链接信息
│   ├── ArticleContent.java            # 文章正文内容
│   ├── ContentBlock.java              # 正文内容块(文本/图片)
│   └── PdfRequest.java                # PDF生成请求
├── service/
│   ├── WechatApiService.java          # 文章列表接口(扫码后台内部接口)
│   ├── WechatLoginService.java        # 扫码登录(Playwright)
│   ├── ArticleFetchService.java       # 文章正文抓取(Jsoup)
│   ├── PdfService.java                # PDF生成(OpenHTMLtoPDF)
│   └── PdfGenerationService.java      # PDF异步任务管理
└── controller/
    └── ArticleController.java         # REST接口

src/main/resources/
├── application.yml                    # 配置文件
└── templates/
    └── index.html                     # 前端页面
```

## REST API

| 方法 | 路径 | 说明 |
|------|------|------|
| POST | `/api/login/start` | 启动扫码登录 |
| GET | `/api/login/qr?sessionId=` | 获取二维码图片 |
| GET | `/api/login/status?sessionId=` | 查询登录状态(返回 cookie/token) |
| POST | `/api/login/refresh` | 刷新二维码 |
| POST | `/api/articles/scan-links` | 通过登录态获取全部已发布文章(头 X-Wechat-Cookies / X-Wechat-Token) |
| POST | `/api/pdf/start` | 开始生成PDF（body: `{links, title}`） |
| GET | `/api/pdf/status` | 查询PDF生成进度 |
| GET | `/api/pdf/download?name=文件名` | 下载PDF |
| GET | `/api/cache/status` | 查询缓存状态 |
| GET | `/api/cache/links` | 从缓存加载链接列表 |
| DELETE | `/api/cache/articles` | 清除正文缓存 |
| DELETE | `/api/cache/all` | 清除全部缓存 |

## 原理

1. **登录**：Playwright 打开公众号后台登录页，用户扫码；程序从登录态提取 cookie 和后台 token（fakeid/token）
2. **获取文章列表**：用 cookie + token 调用微信后台内部接口 `appmsg?action=list_ex&type=9`，分页拉取全部已发表图文（含 url/标题/时间），普通订阅号即可用
3. **抓取正文**：OkHttp 抓取每篇文章 HTML，Jsoup 解析标题/作者/时间/正文段落与图片
4. **生成 PDF**：渲染成 HTML（图片 base64 内嵌）→ OpenHTMLtoPDF 转 PDF
