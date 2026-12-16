package com.mtx.dataplatform.dataservice.doris;

import java.util.regex.Pattern;

/**
 * 限定 Data Service 的 POC Doris 连接只能指向已核验的数据库。
 * 凭证不得嵌入 JDBC URL，避免进入日志或配置转储。
 */
final class DorisJdbcUrls {

    static final String POC_DATABASE = "data_platform_poc";
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,63}");

    private DorisJdbcUrls() {
    }

    static String requirePocDatabase(String jdbcUrl) {
        String database = databaseName(jdbcUrl);
        if (!POC_DATABASE.equals(database)) {
            throw new IllegalArgumentException("Doris 只允许数据库 " + POC_DATABASE);
        }
        return database;
    }

    private static String databaseName(String jdbcUrl) {
        if (jdbcUrl == null || !jdbcUrl.startsWith("jdbc:mysql:")) {
            throw new IllegalArgumentException("Doris 只接受 MySQL 协议 JDBC URL");
        }
        int scheme = jdbcUrl.indexOf("://");
        int path = scheme < 0 ? -1 : jdbcUrl.indexOf('/', scheme + 3);
        if (path < 0 || path == jdbcUrl.length() - 1) {
            throw new IllegalArgumentException("Doris JDBC URL 必须包含数据库名");
        }
        String authority = jdbcUrl.substring(scheme + 3, path);
        if (authority.isBlank() || authority.indexOf('@') >= 0) {
            throw new IllegalArgumentException("JDBC URL 不能包含用户名或密码，且必须包含主机");
        }
        int query = jdbcUrl.indexOf('?', path);
        String database = jdbcUrl.substring(path + 1, query < 0 ? jdbcUrl.length() : query);
        if (!IDENTIFIER.matcher(database).matches()) {
            throw new IllegalArgumentException("Doris JDBC URL 的数据库名不合法");
        }
        return database;
    }
}
