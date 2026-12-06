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
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class SqlBlockExpander implements ContextExpander {

    // Группа 1: "+"
    // Группа 2: "sql:connection" или "sql"
    // Группа 3: опциональное имя подключения перед SELECT
    // Группа 4: сам запрос
    private static final Pattern SQL_BLOCK_PATTERN = Pattern.compile(
            "(?is)```(?:sql(\\+)?(?::([a-zA-Z0-9_.-]+))?)?\\s*(?:(?:([a-zA-Z0-9_.-]+)\\s+)?((?:SELECT|INSERT|UPDATE|DELETE|WITH|CREATE|ALTER|DROP|SHOW|DESC|EXPLAIN)\\b.*?))```"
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
    public boolean isTerminal(String input) {
        // Если есть ```sql+ — отправляем в LLM. Если только ```sql — останавливаемся.
        return !input.toLowerCase(Locale.ROOT).contains("```sql+");
    }

    @Override
    public String expand(String input) throws IOException {
        Matcher m = SQL_BLOCK_PATTERN.matcher(input);
        StringBuffer result = new StringBuffer();
        int count = 0;

        while (m.find()) {
            count++;
            String hasPlus = m.group(1);
            String connName = m.group(2);
            if (connName == null) connName = m.group(3);
            String sql = m.group(4).trim();

            DbConnectionInfo info = null;
            if (connName != null && !connName.isBlank()) {
                info = DbRegistry.get(connName);
            }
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
        return "```sql ... ``` | ```sql+ ... ```";
    }

    @Override
    public String getDescription() {
        return "Execute SQL queries inside triple backticks. `sql` blocks only print the table; `sql+` blocks send the table to the LLM.";
    }
}