using System;
using System.Data;
using Oracle.ManagedDataAccess.Client;

public class DirectionService
{
    private static string connectionString = "your_connection_string_here";

    public static void SaveVmpData(long directionId, VmpData vmpData)
    {
        using (var connection = new OracleConnection(connectionString))
        {
            connection.Open();

            // Проверяем, существует ли запись для ВМП
            var checkCommand = new OracleCommand(
                "SELECT COUNT(*) FROM D_DIRECTION_VMP WHERE DIRECTION_ID = :directionId", 
                connection);
            checkCommand.Parameters.Add("directionId", directionId);

            var count = Convert.ToInt32(checkCommand.ExecuteScalar());

            if (count > 0)
            {
                // Обновляем существующую запись
                var updateCommand = new OracleCommand(
                    @"UPDATE D_DIRECTION_VMP SET 
                        TICKET_NUMBER = :ticketNumber,
                        ISSUE_DATE = :issueDate,
                        KIND = :kind,
                        METHOD = :method
                      WHERE DIRECTION_ID = :directionId", 
                    connection);

                updateCommand.Parameters.Add("ticketNumber", vmpData.TicketNumber ?? "");
                updateCommand.Parameters.Add("issueDate", vmpData.IssueDate);
                updateCommand.Parameters.Add("kind", vmpData.Kind ?? "");
                updateCommand.Parameters.Add("method", vmpData.Method ?? "");
                updateCommand.Parameters.Add("directionId", directionId);

                updateCommand.ExecuteNonQuery();
            }
            else
            {
                // Создаем новую запись
                var insertCommand = new OracleCommand(
                    @"INSERT INTO D_DIRECTION_VMP (DIRECTION_ID, TICKET_NUMBER, ISSUE_DATE, KIND, METHOD) 
                      VALUES (:directionId, :ticketNumber, :issueDate, :kind, :method)", 
                    connection);

                insertCommand.Parameters.Add("directionId", directionId);
                insertCommand.Parameters.Add("ticketNumber", vmpData.TicketNumber ?? "");
                insertCommand.Parameters.Add("issueDate", vmpData.IssueDate);
                insertCommand.Parameters.Add("kind", vmpData.Kind ?? "");
                insertCommand.Parameters.Add("method", vmpData.Method ?? "");

                insertCommand.ExecuteNonQuery();
            }
        }
    }

    public static VmpData GetVmpData(long directionId)
    {
        using (var connection = new OracleConnection(connectionString))
        {
            connection.Open();

            var command = new OracleCommand(
                @"SELECT TICKET_NUMBER, ISSUE_DATE, KIND, METHOD 
                  FROM D_DIRECTION_VMP 
                  WHERE DIRECTION_ID = :directionId", 
                connection);

            command.Parameters.Add("directionId", directionId);

            using (var reader = command.ExecuteReader())
            {
                if (reader.Read())
                {
                    return new VmpData
                    {
                        TicketNumber = reader["TICKET_NUMBER"].ToString(),
                        IssueDate = Convert.ToDateTime(reader["ISSUE_DATE"]),
                        Kind = reader["KIND"].ToString(),
                        Method = reader["METHOD"].ToString()
                    };
                }
            }
        }

        return new VmpData();
    }
}