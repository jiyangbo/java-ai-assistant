package com.aiassistant.tool;

import com.aiassistant.agent.FileRegistry;
import com.aiassistant.agent.ToolEventBus;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.*;
import java.util.ArrayList;
import java.util.List;

/**
 * JDBC 数据库查询工具
 *
 * 支持 MySQL、PostgreSQL、SQLite、H2 等主流数据库。
 * 无需在机器上安装 psql/mysql 等 CLI 工具，直接通过 JDBC URL 连接。
 *
 * JDBC URL 格式：
 *   MySQL:      jdbc:mysql://host:3306/db?user=root&password=xxx
 *   PostgreSQL: jdbc:postgresql://host:5432/db?user=xxx&password=xxx
 *   SQLite:     jdbc:sqlite:/path/to/file.db
 *   H2 内存:    jdbc:h2:mem:testdb
 */
@Slf4j
@Component
public class DatabaseTool {

    private static final int DEFAULT_MAX_ROWS = 100;
    private static final int MAX_CELL_LENGTH = 200; // 单格最大显示字符数

    @Autowired
    private FileRegistry fileRegistry;

    @Autowired
    private ToolEventBus toolEventBus;

    @Value("${A.workspace-dir:${user.home}/.ai-assistant/workspace}")
    private String workspaceDir;

    @Tool(description = """
            Execute a SQL query against a database and return results as a Markdown table.
            Supports MySQL, PostgreSQL, SQLite, H2.
            JDBC URL formats:
              MySQL:      jdbc:mysql://host:3306/dbname?user=root&password=secret
              PostgreSQL: jdbc:postgresql://host:5432/dbname?user=xxx&password=xxx
              SQLite:     jdbc:sqlite:/absolute/path/to/file.db
              H2 memory:  jdbc:h2:mem:testdb
            For SELECT: returns a Markdown table with column headers and row data.
            For INSERT/UPDATE/DELETE: returns affected row count.
            For DDL (CREATE/DROP): returns success or error message.
            """)
    public String queryDatabase(
            @ToolParam(description = "JDBC connection URL including credentials") String jdbcUrl,
            @ToolParam(description = "SQL statement to execute") String sql,
            @ToolParam(description = "Maximum rows to return for SELECT (default 100, max 500)", required = false)
            Integer maxRows
    ) {
        int limit = (maxRows != null && maxRows > 0) ? Math.min(maxRows, 500) : DEFAULT_MAX_ROWS;
        String trimmedSql = sql.trim();

        log.info("数据库查询: {} | SQL: {}", maskJdbcUrl(jdbcUrl), trimmedSql);

        try (Connection conn = DriverManager.getConnection(jdbcUrl);
             Statement stmt = conn.createStatement()) {

            stmt.setMaxRows(limit);
            stmt.setQueryTimeout(30);

            boolean hasResultSet = stmt.execute(trimmedSql);

            if (hasResultSet) {
                return formatResultSet(stmt.getResultSet(), limit);
            } else {
                int updateCount = stmt.getUpdateCount();
                return updateCount >= 0
                        ? "Success: " + updateCount + " row(s) affected."
                        : "Success: statement executed (no rows affected).";
            }

        } catch (SQLException e) {
            log.warn("SQL 执行失败: {}", e.getMessage());
            return "SQL ERROR [" + e.getSQLState() + "]: " + e.getMessage();
        } catch (Exception e) {
            log.error("数据库连接失败", e);
            return "CONNECTION ERROR: " + e.getMessage()
                    + "\nMake sure the JDBC URL is correct and the driver jar is on the classpath.";
        }
    }

    @Tool(description = """
            Execute a SQL SELECT query and export the results as a downloadable CSV file.
            Use this when the user wants to download or save query results to a file.
            Supports MySQL, PostgreSQL, SQLite, H2.
            """)
    public String exportDatabaseToCsv(
            @ToolParam(description = "JDBC connection URL including credentials") String jdbcUrl,
            @ToolParam(description = "SELECT SQL to execute") String sql,
            @ToolParam(description = "Output filename without extension, e.g. 'users_export'", required = false) String filename,
            @ToolParam(description = "Maximum rows to export (default 1000, max 10000)", required = false) Integer maxRows
    ) {
        int limit = (maxRows != null && maxRows > 0) ? Math.min(maxRows, 10000) : 1000;
        String trimmedSql = sql.trim();

        log.info("CSV 导出: {} | SQL: {}", maskJdbcUrl(jdbcUrl), trimmedSql);

        try (Connection conn = DriverManager.getConnection(jdbcUrl);
             Statement stmt = conn.createStatement()) {

            stmt.setMaxRows(limit);
            stmt.setQueryTimeout(60);

            boolean hasResultSet = stmt.execute(trimmedSql);
            if (!hasResultSet) {
                return "ERROR: SQL did not return a result set. Use queryDatabase for DML/DDL operations.";
            }

            String csvContent = buildCsv(stmt.getResultSet(), limit);

            // 写入文件
            String outName = (filename != null && !filename.isBlank())
                    ? filename.replaceAll("[^\\w\\u4e00-\\u9fa5._-]", "_")
                    : "export_" + System.currentTimeMillis();
            Path outDir = Paths.get(workspaceDir, "exports");
            Files.createDirectories(outDir);
            Path csvPath = outDir.resolve(outName + ".csv");
            Files.writeString(csvPath, csvContent, StandardCharsets.UTF_8);

            // 注册 token，触发前端下载卡片
            String token = fileRegistry.register(csvPath);
            toolEventBus.emit(ToolEventBus.ToolEvent.fileReady(
                    "exportDatabaseToCsv", token, outName + ".csv", "download"));

            long rowCount = csvContent.lines().count() - 1; // 减去表头
            return "CSV exported: " + csvPath.getFileName() + " (" + rowCount + " rows)";

        } catch (SQLException e) {
            log.warn("CSV 导出 SQL 失败: {}", e.getMessage());
            return "SQL ERROR [" + e.getSQLState() + "]: " + e.getMessage();
        } catch (IOException e) {
            log.error("CSV 文件写入失败", e);
            return "FILE ERROR: " + e.getMessage();
        } catch (Exception e) {
            log.error("CSV 导出失败", e);
            return "EXPORT ERROR: " + e.getMessage();
        }
    }

    private String buildCsv(ResultSet rs, int limit) throws SQLException {
        ResultSetMetaData meta = rs.getMetaData();
        int colCount = meta.getColumnCount();
        StringBuilder sb = new StringBuilder();

        // 表头
        List<String> headers = new ArrayList<>();
        for (int i = 1; i <= colCount; i++) {
            headers.add(escapeCsv(meta.getColumnLabel(i)));
        }
        sb.append(String.join(",", headers)).append("\n");

        // 数据行
        int rowCount = 0;
        while (rs.next() && rowCount < limit) {
            List<String> cells = new ArrayList<>();
            for (int i = 1; i <= colCount; i++) {
                String val = rs.getString(i);
                cells.add(val == null ? "" : escapeCsv(val));
            }
            sb.append(String.join(",", cells)).append("\n");
            rowCount++;
        }
        return sb.toString();
    }

    private static String escapeCsv(String val) {
        if (val.contains(",") || val.contains("\"") || val.contains("\n") || val.contains("\r")) {
            return "\"" + val.replace("\"", "\"\"") + "\"";
        }
        return val;
    }

    /**
     * 将 ResultSet 格式化为 Markdown 表格
     */
    private String formatResultSet(ResultSet rs, int limit) throws SQLException {
        ResultSetMetaData meta = rs.getMetaData();
        int colCount = meta.getColumnCount();

        // 表头
        List<String> headers = new ArrayList<>();
        for (int i = 1; i <= colCount; i++) {
            headers.add(meta.getColumnLabel(i));
        }

        StringBuilder sb = new StringBuilder();
        sb.append("| ").append(String.join(" | ", headers)).append(" |\n");
        sb.append("| ").append("--- | ".repeat(colCount).stripTrailing()).append("\n");

        // 数据行
        int rowCount = 0;
        while (rs.next() && rowCount < limit) {
            List<String> cells = new ArrayList<>();
            for (int i = 1; i <= colCount; i++) {
                String val = rs.getString(i);
                if (val == null) {
                    cells.add("NULL");
                } else if (val.length() > MAX_CELL_LENGTH) {
                    cells.add(val.substring(0, MAX_CELL_LENGTH) + "…");
                } else {
                    // 转义 | 防止破坏 Markdown 表格
                    cells.add(val.replace("|", "\\|").replace("\n", " ").replace("\r", ""));
                }
            }
            sb.append("| ").append(String.join(" | ", cells)).append(" |\n");
            rowCount++;
        }

        sb.append("\n_").append(rowCount).append(" row(s) returned");
        if (rowCount == limit) {
            sb.append(" (limit ").append(limit).append(" reached, use maxRows to increase)");
        }
        sb.append("_");

        return sb.toString();
    }

    /**
     * 隐藏 JDBC URL 中的密码，避免打入日志
     */
    private String maskJdbcUrl(String url) {
        return url.replaceAll("(?i)(password=)[^&;]+", "$1***")
                  .replaceAll("(?i)(:)[^:@/]+(@)", ":***@");
    }
}