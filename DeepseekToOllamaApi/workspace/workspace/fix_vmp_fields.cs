using System;
using System.Windows.Forms;

public partial class FormDirectionEdit : Form
{
    private void InitializeVmpFields()
    {
        // Вид ВМП (ButtonEdit) из которого открывается окно Выбор вида ВМП
        this.txtVmpKind = new TextBox();
        this.txtVmpKind.Name = "txtVmpKind";
        this.txtVmpKind.ReadOnly = true;
        this.txtVmpKind.Click += (sender, e) => OpenVmpKindSelection();

        // Старое поле Метод ВМП
        this.txtVmpMethod = new TextBox();
        this.txtVmpMethod.Name = "txtVmpMethod";
        this.txtVmpMethod.ReadOnly = true;
        this.txtVmpMethod.Click += (sender, e) => OpenVmpMethodSelection();

        // Новое поле Вид ВМП (ButtonEdit)
        this.btnSelectVmpKind = new Button();
        this.btnSelectVmpKind.Name = "btnSelectVmpKind";
        this.btnSelectVmpKind.Text = "...";
        this.btnSelectVmpKind.Click += (sender, e) => OpenVmpKindSelection();

        // Новое поле Метод ВМП
        this.btnSelectVmpMethod = new Button();
        this.btnSelectVmpMethod.Name = "btnSelectVmpMethod";
        this.btnSelectVmpMethod.Text = "...";
        this.btnSelectVmpMethod.Click += (sender, e) => OpenVmpMethodSelection();

        // Старое поле Номер талона на ВМП
        this.txtVmpTicketNumber = new TextBox();
        this.txtVmpTicketNumber.Name = "txtVmpTicketNumber";

        // Старое поле Дата выдачи талона ВМП
        this.dtpVmpIssueDate = new DateTimePicker();
        this.dtpVmpIssueDate.Name = "dtpVmpIssueDate";
    }

    private void OpenVmpKindSelection()
    {
        // Логика открытия окна выбора вида ВМП
        using (var form = new VmpKindSelectionForm())
        {
            if (form.ShowDialog() == DialogResult.OK)
            {
                this.txtVmpKind.Text = form.SelectedKind;
            }
        }
    }

    private void OpenVmpMethodSelection()
    {
        // Логика открытия окна выбора метода ВМП
        using (var form = new VmpMethodSelectionForm())
        {
            if (form.ShowDialog() == DialogResult.OK)
            {
                this.txtVmpMethod.Text = form.SelectedMethod;
            }
        }
    }

    private void LoadDirectionData()
    {
        // Загрузка данных направления
        if (this.direction != null && this.direction.Type == DirectionType.VMP)
        {
            // Установка значений для ВМП
            this.txtVmpTicketNumber.Text = this.direction.VmpData.TicketNumber;
            this.dtpVmpIssueDate.Value = this.direction.VmpData.IssueDate;

            // Старое поле Талон ВМП (если нужно)
            this.txtVmpTicketNumber.Text = this.direction.VmpData.TicketNumber;
        }
    }

    private void SaveDirection()
    {
        // Сохранение данных направления
        if (this.direction.Type == DirectionType.VMP)
        {
            this.direction.VmpData.TicketNumber = this.txtVmpTicketNumber.Text;
            this.direction.VmpData.IssueDate = this.dtpVmpIssueDate.Value;

            // Сохраняем данные в БД
            DirectionService.SaveVmpData(this.direction.Id, this.direction.VmpData);
        }
    }
}