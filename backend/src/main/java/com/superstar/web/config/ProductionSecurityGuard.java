package com.superstar.web.config;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.Base64;
import java.util.Locale;
import java.util.Set;

/**
 * 生产环境启动安全检查（P0）：
 * 1. 生产 profile/环境必须由外部注入 Base64 32 字节主密钥，禁止回退到业务数据库 sys_secret；
 * 2. 生产 profile 必须启用 require-external-secret=true；
 * 3. 数据库账号密码必须由外部提供，且不能是空口令/常见弱口令或与用户名相同。
 *
 * 任一条件不满足时直接阻止启动，而不是只在 README 里提醒。
 */
@Component
public class ProductionSecurityGuard {
    private static final Logger log = LoggerFactory.getLogger(ProductionSecurityGuard.class);
    private static final Set<String> WEAK_PASSWORDS = Set.of(
            "superstar", "password", "123456", "12345678", "admin", "root", "qwerty", "000000");

    private final boolean requireExternal;
    private final String profiles;
    private final String env;
    private final String secretKey;
    private final String dbUser;
    private final String dbPassword;

    @org.springframework.beans.factory.annotation.Autowired
    public ProductionSecurityGuard(Environment springEnv,
                                    @Value("${superstar.require-external-secret:false}") boolean requireExternal,
                                    @Value("${superstar.secret-key:}") String secretKey,
                                    @Value("${spring.datasource.username:}") String dbUser,
                                    @Value("${spring.datasource.password:}") String dbPassword) {
        this(String.join(",", springEnv.getActiveProfiles()),
                springEnv.getProperty("superstar.env", ""),
                requireExternal, secretKey, dbUser, dbPassword);
    }

    ProductionSecurityGuard(String profiles, String env, boolean requireExternal,
                            String secretKey, String dbUser, String dbPassword) {
        this.profiles = profiles == null ? "" : profiles;
        this.env = env == null ? "" : env;
        this.requireExternal = requireExternal;
        this.secretKey = secretKey == null ? "" : secretKey;
        this.dbUser = dbUser == null ? "" : dbUser;
        this.dbPassword = dbPassword == null ? "" : dbPassword;
    }

    @PostConstruct
    public void validateOnStartup() {
        validate(profiles, env, requireExternal, secretKey, dbUser, dbPassword);
        if (isProduction(profiles, env, requireExternal)) {
            log.info("[security] production startup guard passed: external secret key present, database credentials configured");
        }
    }

    public static boolean isProduction(String profiles, String env, boolean requireExternal) {
        String p = (profiles == null ? "" : profiles).toLowerCase(Locale.ROOT);
        String e = (env == null ? "" : env).trim().toLowerCase(Locale.ROOT);
        return requireExternal || p.contains("prod") || "production".equals(e) || "prod".equals(e);
    }

    static void validate(String profiles, String env, boolean requireExternal,
                         String secretKey, String dbUser, String dbPassword) {
        if (!isProduction(profiles, env, requireExternal)) return;
        String p = profiles == null ? "" : profiles.toLowerCase(Locale.ROOT);
        boolean prodProfile = p.contains("prod");

        if (prodProfile && !requireExternal) {
            throw new IllegalStateException(
                    "生产安全启动检查失败：prod profile 必须启用 superstar.require-external-secret=true（使用 application-prod.yml）");
        }
        if (secretKey == null || secretKey.isBlank()) {
            throw new IllegalStateException(
                    "生产安全启动检查失败：必须通过环境变量 SUPERSTAR_SECRET_KEY 提供外部主密钥（Base64 32 字节）");
        }
        try {
            byte[] decoded = Base64.getDecoder().decode(secretKey.trim());
            if (decoded.length != 32) {
                throw new IllegalStateException(
                        "生产安全启动检查失败：SUPERSTAR_SECRET_KEY 解码后必须正好是 32 字节");
            }
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException(
                    "生产安全启动检查失败：SUPERSTAR_SECRET_KEY 不是合法的 Base64 编码");
        }

        if (dbUser == null || dbUser.isBlank() || dbPassword == null || dbPassword.isBlank()) {
            throw new IllegalStateException(
                    "生产安全启动检查失败：必须通过 DB_USER / DB_PASSWORD 提供独立数据库账号密码");
        }
        String u = dbUser.trim().toLowerCase(Locale.ROOT);
        String pw = dbPassword;
        if ("root".equals(u)) {
            throw new IllegalStateException("生产安全启动检查失败：禁止使用 MySQL root 账号运行应用，请使用最小权限业务账号");
        }
        if (pw.length() < 12 || pw.equalsIgnoreCase(dbUser.trim()) || WEAK_PASSWORDS.contains(pw.toLowerCase(Locale.ROOT))) {
            throw new IllegalStateException(
                    "生产安全启动检查失败：DB_PASSWORD 过短、与用户名相同或属于常见弱口令，请使用随机强密码");
        }
    }
}
