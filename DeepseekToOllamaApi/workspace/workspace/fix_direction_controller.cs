using System;
using System.Windows.Forms;

public class DirectionController
{
    private FormDirectionEdit view;
    private Direction model;

    public DirectionController(FormDirectionEdit view)
    {
        this.view = view;
        this.model = new Direction();
    }

    public void LoadDirection(long directionId)
    {
        // Загрузка данных направления из БД
        model = DirectionService.GetDirection(directionId);

        if (model.Type == DirectionType.VMP)
        {
            var vmpData = DirectionService.GetVmpData(directionId);
            model.VmpData = vmpData;

            // Установка значений в представлении
            view.SetVmpFields(model.VmpData);
        }
    }

    public void SaveDirection()
    {
        if (model.Type == DirectionType.VMP)
        {
            // Получение данных из представления
            model.VmpData.TicketNumber = view.GetTicketNumber();
            model.VmpData.IssueDate = view.GetIssueDate();
            model.VmpData.Kind = view.GetVmpKind();
            model.VmpData.Method = view.GetVmpMethod();

            // Сохранение данных в БД
            DirectionService.SaveVmpData(model.Id, model.VmpData);
        }
    }
}