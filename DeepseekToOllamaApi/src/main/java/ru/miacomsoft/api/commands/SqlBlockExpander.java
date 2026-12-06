package ru.miacomsoft.api.commands;

import ru.miacomsoft.api.core.RuntimeState;
import ru.miacomsoft.api.db.DbConnectionInfo;
import ru.miacomsoft.api.db.DbQueryExecutor;
import ru.miacomsoft.api.db.DbRegistry;
import ru.miacomsoft.api.utils.AppConfig;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;

import java.io.IOException;
import java.sql.SQLException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Экспандер для выполнения SQL-запросов, обернутых в тройные кавычки:
 *   ```select * from t```
 *   ```sql:med2des select * from t```
 *   ```sql
 *      med2des select * from t
 *   ```
 * Выполняет все найденные блоки последовательно (сверху вниз).
 */
public class SqlBlockExpander implements ContextExpander {

    // Ищет ```sql или ```, опционально имя подключения (с sql: или без), затем SQL-запрос
    private static final Pattern SQL_BLOCK_PATTERN = Pattern.compile(
            "(?is)```(?:sql(?::([a-zA-Z0-9_.-]+))?)?\\s*(?:([a-zA-Z0-9_.-]+)\\s+(?=(?:SELECT|INSERT|UPDATE|DELETE|WITH|CREATE|ALTER|DROP|SHOW|DESC|EXPLAIN)\\b))?((?:SELECT|INSERT|UPDATE|DELETE|WITH|CREATE|ALTER|DROP|SHOW|DESC|EXPLAIN)\\b.*?)```"
    );

    @Override
    public boolean matches(String input) {
        if (input == null || !input.contains("```")) return false;
        return SQL_BLOCK_PATTERN.matcher(input).find();
    }

    @Override
    public boolean allowedForLlm() {
        return AppConfig.current().allowLlmDb;
    }

    @Override
    public boolean visibleToUser() {
        return true;
    }

    @Override
    public String expand(String input) throws IOException {
        Matcher m = SQL_BLOCK_PATTERN.matcher(input);
        StringBuffer result = new StringBuffer();
        int count = 0;

        while (m.find()) {
            count++;
            String connName = m.group(1); // из ```sql:NAME
            if (connName == null) connName = m.group(2); // из ```NAME SELECT
            String sql = m.group(3).trim();

            DbConnectionInfo info = null;
            if (connName != null && !connName.isBlank()) {
                info = DbRegistry.get(connName);
            }
            // Если имя не указано или не найдено, берем последнее использованное или единственное
            if (info == null) {
                String lastConn = RuntimeState.getLastDbConnection();
                if (lastConn != null) {
                    info = DbRegistry.get(lastConn);
                }
            }
            if (info == null && DbRegistry.size() == 1) {
                info = DbRegistry.list().get(0);
            }

            if (info == null) {
                String err = "=== SQL ERROR ===\nConnection not specified and no active connection found.\n" +
                        "Please prefix the code block with the connection name, e.g.:\n" +
                        "```sql:<name>\n" + sql + "\n```\n=== SQL END ===\n";
                m.appendReplacement(result, Matcher.quoteReplacement(err));
                continue;
            }

            RuntimeState.setLastDbConnection(info.name);

            try {
                boolean fromLlm = SqlCommand.isFromLlm();
                boolean readOnly = fromLlm && !AppConfig.current().allowLlmDbWrite;

                Log.info(LogSubsystem.CMD, "SqlBlockExpander [" + count + "]: executing for " + info.name + ", readOnly=" + readOnly);
                DbQueryExecutor.Result res = DbQueryExecutor.execute(info, sql, readOnly);
                String block = SqlCommand.formatResultBlock(info, sql, res);
                m.appendReplacement(result, Matcher.quoteReplacement(block));
            } catch (SQLException e) {
                String err = "=== SQL ERROR ===\n" + e.getMessage() + "\n=== SQL END ===\n";
                m.appendReplacement(result, Matcher.quoteReplacement(err));
            }
        }
        m.appendTail(result);

        return result.toString();
    }

    @Override
    public String getName() {
        return "```sql ... ```";
    }

    @Override
    public String getDescription() {
        return "Execute SQL queries inside triple backticks sequentially. "
                + "Optionally specify connection name as the first word inside the block (e.g. ```sql:prod SELECT ...```).";
    }
}