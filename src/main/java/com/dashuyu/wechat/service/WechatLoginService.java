package com.dashuyu.wechat.service;

import com.dashuyu.wechat.config.WechatProperties;
import com.dashuyu.wechat.model.LoginStatus;
import com.microsoft.playwright.*;
import com.microsoft.playwright.Browser.NewContextOptions;
import com.microsoft.playwright.options.WaitUntilState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 扫码登录微信公众平台后台服务。
 *
 * 用 Playwright 打开登录页，用户扫码后后台轮询检测登录态，提取 cookie + token。
 *
 * headless 模式可通过 wechat.headless 配置：本地开发建议 false（能看到扫码窗口），
 * 部署到无 GUI 服务器时设为 true（微信可能检测 headless 环境，需配合其他手段）。
 */
@Service
public class WechatLoginService {

    private static final Logger log = LoggerFactory.getLogger(WechatLoginService.class);

    private final WechatProperties props;

    /** 当前活跃的登录会话 */
    private final Map<String, LoginSession> sessions = new ConcurrentHashMap<>();

    /** 登录成功后保留的凭证（会话销毁后仍可查，避免前端轮询在途请求误报"会话不存在"） */
    private final Map<String, Credential> credentials = new ConcurrentHashMap<>();

    private static class Credential {
        final String cookies;
        final String token;
        Credential(String cookies, String token) { this.cookies = cookies; this.token = token; }
    }

    public WechatLoginService(WechatProperties props) {
        this.props = props;
    }

    /**
     * 启动扫码登录流程，返回会话ID
     */
    public LoginStatus startLogin() {
        // 清理旧会话
        for (Map.Entry<String, LoginSession> e : sessions.entrySet()) {
            cleanup(e.getValue());
        }
        sessions.clear();
        credentials.clear();

        String sessionId = UUID.randomUUID().toString().substring(0, 8);
        LoginSession session = new LoginSession();

        try {
            // 每次创建独立Playwright实例，避免复用导致pipe closed
            Playwright playwright = Playwright.create();
            session.playwright = playwright;

            // 使用 Playwright 自带 Chromium（不用 msedge 通道，避免系统 Edge 版本不匹配导致崩溃）
            Browser browser = playwright.chromium().launch(new BrowserType.LaunchOptions()
                    .setHeadless(props.isHeadless())
                    .setArgs(Arrays.asList(
                            "--window-size=900,700",
                            "--disable-blink-features=AutomationControlled",
                            "--no-sandbox"
                    )));

            BrowserContext context = browser.newContext(new NewContextOptions()
                    .setUserAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                            "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"));

            Page page = context.newPage();

            // 打开微信后台登录页
            // 使用 LOAD 而非 NETWORKIDLE（后者在微信后台可能永不触发），
            // 同时避免 DOMCONTENTLOADED（页面JS可能尚未执行完就触发跳转导致 TargetClosedError）
            try {
                page.navigate("https://mp.weixin.qq.com/", new Page.NavigateOptions()
                        .setWaitUntil(WaitUntilState.LOAD)
                        .setTimeout(30000));
            } catch (Exception navEx) {
                // 页面可能在LOAD之后又触发了重定向（如已登录自动跳转），忽略该异常
                log.info("页面导航过程中发生跳转（正常现象）: {}", navEx.getMessage());
            }

            // 等待页面稳定：轮询检测URL不再变化，最多等10秒
            String lastUrl = "";
            for (int i = 0; i < 20; i++) {
                try {
                    String currentUrl = page.url();
                    if (currentUrl.equals(lastUrl) && !currentUrl.isEmpty()) {
                        // URL 连续两次一致，页面已稳定
                        break;
                    }
                    lastUrl = currentUrl;
                    Thread.sleep(500);
                } catch (Exception ignored) {
                    break;
                }
            }
            log.info("页面已稳定, 当前URL: {}", lastUrl.length() > 100 ? lastUrl.substring(0, 100) + "..." : lastUrl);

            // 截图作为备用（网页上也显示一份）
            Path qrDir = Paths.get(props.getWorkDir(), "qr");
            Files.createDirectories(qrDir);
            Path qrFile = qrDir.resolve("qr_" + sessionId + ".png");
            try {
                page.screenshot(new Page.ScreenshotOptions().setPath(qrFile));
            } catch (Exception e) {
                log.warn("截图失败，不影响使用，可直接在浏览器窗口扫码");
            }

            session.browser = browser;
            session.context = context;
            session.page = page;
            session.qrPath = qrFile.toFile().getAbsolutePath();

            sessions.put(sessionId, session);
            log.info("扫码登录已启动, session={}", sessionId);
            return LoginStatus.waiting(sessionId);

        } catch (Exception e) {
            log.error("启动扫码登录失败", e);
            cleanup(session);
            return LoginStatus.error(sessionId, "启动失败: " + e.getMessage());
        }
    }

    /**
     * 获取二维码图片路径
     */
    public String getQrPath(String sessionId) {
        LoginSession s = sessions.get(sessionId);
        return s != null ? s.qrPath : null;
    }

    /**
     * 检测登录状态
     */
    public LoginStatus checkStatus(String sessionId) {
        LoginSession s = sessions.get(sessionId);
        if (s == null) {
            // 登录成功后会话会被销毁并释放浏览器，但凭证已保留在 credentials 中。
            // 若仍存在有效凭证，视为已登录，避免前端轮询在途请求误报"会话不存在"。
            Credential c = credentials.get(sessionId);
            if (c != null) {
                return LoginStatus.loggedIn(sessionId, c.cookies, c.token);
            }
            return LoginStatus.error(sessionId, "会话不存在或已过期，请重新扫码");
        }

        try {
            Page page = s.page;
            if (page == null) {
                return LoginStatus.error(sessionId, "浏览器页面已关闭");
            }

            // ===== 前置检查：浏览器是否还活着 =====
            // 如果浏览器已关闭（用户关了窗口、MsEdge崩溃等），后续 page.url()/querySelector()
            // 都会触发管道已关闭异常。提前检测并直接返回错误，避免炸日志。
            boolean browserAlive = false;
            try {
                browserAlive = s.browser != null && s.browser.isConnected();
            } catch (Exception ignored) {}
            if (!browserAlive) {
                log.warn("浏览器已断开, session={}", sessionId);
                sessions.remove(sessionId);
                cleanup(s);
                return LoginStatus.error(sessionId, "浏览器窗口已关闭，请重新扫码");
            }

            // 防止并发：前一个checkStatus正在处理登录（等3秒+提取cookie），直接返回waiting
            if (s.processing) {
                LoginStatus stat = LoginStatus.waiting(sessionId);
                stat.setMessage("正在登录，请稍候...");
                return stat;
            }

            // 登录成功判断：URL必须含 /cgi-bin/（登录后才会跳到后台管理页）
            // 之前的 !url.contains("login") 判断有bug，登录页本身就不含"login"
            String url;
            try {
                url = page.url();
            } catch (Exception e) {
                // page.url() 也可能因管道断开而失败
                log.warn("获取页面URL失败(浏览器可能已关闭): {}", e.getMessage());
                sessions.remove(sessionId);
                cleanup(s);
                return LoginStatus.error(sessionId, "浏览器窗口已关闭，请重新扫码");
            }
            if (url.contains("/cgi-bin/") && url.contains("mp.weixin.qq.com")) {
                s.processing = true;  // 标记处理中，防止并发轮询进入
                log.info("登录成功，当前URL: {}", url);

                // 不提前移除session，processing标志已防止并发进入
                // 等待页面完全加载，确保所有cookie和session已初始化
                page.waitForTimeout(3000);

                try {
                    String title = page.title();
                    log.info("登录后页面标题: {}", title);
                } catch (Exception ignored) {}

                // 用 context.cookies() 拿全部cookie（含httpOnly），document.cookie拿不到httpOnly的
                String cookieHeader = buildCookieHeaderFromContext(s.context);
                String token = extractToken(page);
                log.info("cookie长度={}, token={}", cookieHeader.length(), token.isEmpty() ? "(空)" : token.substring(0, Math.min(token.length(), 8)) + "...");

                // 先保留凭证，再销毁登录会话（释放浏览器资源）
                credentials.put(sessionId, new Credential(
                        cookieHeader != null ? cookieHeader : "", token));
                sessions.remove(sessionId);
                cleanup(s);
                log.info("扫码登录成功, session={}, cookieLen={}", sessionId,
                        cookieHeader != null ? cookieHeader.length() : 0);
                return LoginStatus.loggedIn(sessionId,
                        cookieHeader != null ? cookieHeader : "", token);
            }

            // 过期检测：只在创建30秒后才检查（给用户足够时间扫码）
            long elapsed = System.currentTimeMillis() - s.createdAt;
            if (elapsed > 30000) {
                ElementHandle expiredEl = page.querySelector(".js_msg, .msg_warn, " +
                        ".status_icon.msg_warn, .icon_msg .msg_title, .err_msg");
                if (expiredEl != null) {
                    String text = expiredEl.textContent();
                    if (text != null && (text.contains("二维码已过期") || text.contains("已过期")
                            || text.contains("已失效") || text.contains("超时"))) {
                        sessions.remove(sessionId);
                        cleanup(s);
                        return LoginStatus.expired(sessionId);
                    }
                }
            }

            // 检查是否已扫描等待确认
            ElementHandle confirmEl = page.querySelector(".js_msg, .msg_success, " +
                    ".status_icon.msg_success, .icon_msg .msg_title");
            if (confirmEl != null) {
                String text = confirmEl.textContent();
                if (text != null && (text.contains("扫描成功") || text.contains("确认")
                        || text.contains("已扫描") || text.contains("正在"))) {
                    LoginStatus stat = LoginStatus.waiting(sessionId);
                    stat.setMessage("已扫描，请在手机上确认登录");
                    return stat;
                }
            }

            return LoginStatus.waiting(sessionId);

        } catch (Exception e) {
            String msg = e.getMessage() == null ? "" : e.getMessage();

            // 页面正在跳转（扫码后微信重定向），execution context被销毁是正常的
            if (msg.contains("Execution context was destroyed") || msg.contains("navigation")) {
                log.debug("页面跳转中，等待重定向完成...");
                LoginStatus stat = LoginStatus.waiting(sessionId);
                stat.setMessage("正在登录，请稍候...");
                return stat;
            }

            // "Target closed"等错误：先验证browser是否真的断了
            // 页面跳转时也会抛Target closed，但browser还活着
            if (msg.contains("Target closed") || msg.contains("pipe closed")
                    || msg.contains("管道")  // 中文系统: "管道正在被关闭"
                    || msg.contains("Browser has been closed") || msg.contains("Page has been closed")) {
                boolean browserAlive = false;
                try {
                    browserAlive = s.browser != null && s.browser.isConnected();
                } catch (Exception ignored) {}

                if (browserAlive) {
                    // 浏览器还活着，只是页面在跳转，等下一轮再查
                    log.debug("页面跳转中(Target closed但browser存活)，等待...");
                    LoginStatus stat = LoginStatus.waiting(sessionId);
                    stat.setMessage("正在登录，请稍候...");
                    return stat;
                }

                log.warn("浏览器已关闭: {}", msg);
                sessions.remove(sessionId);
                cleanup(s);
                return LoginStatus.error(sessionId, "浏览器窗口已关闭，请重新扫码");
            }

            // 其他异常也不当致命错误，返回waiting让下一轮重试
            log.debug("检测异常(非致命)，等待重试: {}", msg);
            LoginStatus stat = LoginStatus.waiting(sessionId);
            stat.setMessage("正在登录，请稍候...");
            return stat;
        }
    }

    /**
     * 刷新二维码
     */
    public LoginStatus refreshQr(String sessionId) {
        // 清理旧会话
        LoginSession old = sessions.remove(sessionId);
        if (old != null) cleanup(old);
        return startLogin();
    }

    // ==================== 内部方法 ====================

    /**
     * 从 BrowserContext 提取全部cookie（含httpOnly），拼成 "name=value; name2=value2" 格式
     */
    private String buildCookieHeaderFromContext(BrowserContext context) {
        try {
            List<?> cookies = context.cookies();
            StringBuilder sb = new StringBuilder();
            for (Object cookie : cookies) {
                String name = null, value = null;
                try {
                    // Playwright Cookie 的 name/value 是公共字段
                    java.lang.reflect.Field fName = cookie.getClass().getField("name");
                    java.lang.reflect.Field fValue = cookie.getClass().getField("value");
                    name = (String) fName.get(cookie);
                    value = (String) fValue.get(cookie);
                } catch (NoSuchFieldException e) {
                    // 某些版本可能用 getter
                    name = (String) cookie.getClass().getMethod("name").invoke(cookie);
                    value = (String) cookie.getClass().getMethod("value").invoke(cookie);
                }
                if (name != null && value != null && !value.isEmpty()) {
                    if (sb.length() > 0) sb.append("; ");
                    sb.append(name).append("=").append(value);
                }
            }
            log.info("从context.cookies()提取到 {} 个cookie, 总长度={}", cookies.size(), sb.length());
            return sb.toString();
        } catch (Exception e) {
            log.error("提取cookie失败", e);
            return "";
        }
    }

    private String extractToken(Page page) {
        try {
            // 方式0: 直接从JS全局变量拿（最可靠）—— 注意不要取 window.uin，那不是 session token
            try {
                Object tokenObj = page.evaluate(
                        "(function() {" +
                        "  if (window.token && /^\\d+$/.test(String(window.token))) return String(window.token);" +
                        "  if (window.wx_token && /^\\d+$/.test(String(window.wx_token))) return String(window.wx_token);" +
                        "  return null;" +
                        "})()");
                if (tokenObj != null && !tokenObj.toString().isEmpty()) {
                    String t = tokenObj.toString();
                    log.info("从JS window.token/wx_token提取到token: length={}, value={}", t.length(),
                            t.length() > 10 ? t.substring(0, 10) + "..." : t);
                    return t;
                }
            } catch (Exception ignored) {}

            // 方式0.5: 尝试从微信后台常见的 token 变量名
            try {
                Object tokenObj2 = page.evaluate(
                        "(function() {" +
                        "  var w = window;" +
                        "  var candidates = ['_token', 'apiToken', 'accessToken'];" +
                        "  for (var i = 0; i < candidates.length; i++) {" +
                        "    if (w[candidates[i]] && /^\\d+$/.test(String(w[candidates[i]]))) return String(w[candidates[i]]);" +
                        "  }" +
                        "  return null;" +
                        "})()");
                if (tokenObj2 != null && !tokenObj2.toString().isEmpty()) {
                    String t = tokenObj2.toString();
                    log.info("从JS其他全局变量提取到token: length={}", t.length());
                    return t;
                }
            } catch (Exception ignored) {}

            // 方式1: 从URL参数提取
            String url = page.url();
            Matcher m = Pattern.compile("[?&]token=(\\d+)").matcher(url);
            if (m.find()) return logToken("URL参数", m.group(1));

            // 方式2: 从页面源码提取 —— 覆盖更多格式
            String html = page.content();
            String[][] patterns = {
                    {"window\\.token\\s*=\\s*['\"](\\d+)['\"]", "window.token"},
                    {"var\\s+token\\s*=\\s*['\"](\\d+)['\"]", "var token"},
                    {"\"token\"\\s*:\\s*\"(\\d+)\"", "JSON token"},
                    {"'token'\\s*:\\s*'(\\d+)'", "JSON单引号token"},
                    {"token=(\\d+)", "任意token="},
                    {"token[\"']?\\s*[:=]\\s*[\"'](\\d+)[\"']", "token:"},
            };
            for (String[] pat : patterns) {
                m = Pattern.compile(pat[0]).matcher(html);
                if (m.find()) return logToken(pat[1], m.group(1));
            }

            // 方式3: 从cookie中找（有些token藏在cookie里）
            try {
                String cookies = (String) page.evaluate("document.cookie");
                m = Pattern.compile("token=(\\d+)").matcher(cookies);
                if (m.find()) return logToken("cookie", m.group(1));
            } catch (Exception ignored) {}

            log.warn("未能从页面提取token, URL={}", url);
            return "";
        } catch (Exception e) {
            log.warn("提取token异常: {}", e.getMessage());
            return "";
        }
    }

    private String logToken(String source, String token) {
        log.info("从{}提取到token: {}...", source,
                token.length() > 10 ? token.substring(0, 10) : token);
        return token;
    }

    private void cleanup(LoginSession s) {
        if (s == null) return;
        try { if (s.page != null) s.page.close(); } catch (Exception ignored) {}
        try { if (s.context != null) s.context.close(); } catch (Exception ignored) {}
        try { if (s.browser != null) s.browser.close(); } catch (Exception ignored) {}
        try { if (s.playwright != null) s.playwright.close(); } catch (Exception ignored) {}
        s.page = null;
        s.context = null;
        s.browser = null;
        s.playwright = null;
    }

    /**
     * 登录会话内部类
     */
    private static class LoginSession {
        final long createdAt;
        volatile boolean processing;  // 防止并发checkStatus
        Playwright playwright;
        Browser browser;
        BrowserContext context;
        Page page;
        String qrPath;

        LoginSession() {
            this.createdAt = System.currentTimeMillis();
        }
    }
}
