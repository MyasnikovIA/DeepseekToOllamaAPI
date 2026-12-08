using System;
using System.Windows.Controls;

public partial class DirectionEditView : UserControl
{
    public DirectionEditView()
    {
        InitializeComponent();
    }

    private void InitializeVmpFields()
    {
        // Инициализация полей ВМП
        this.txtVmpTicketNumber.Text = string.Empty;
        this.dtpVmpIssueDate.SelectedDate = null;
        this.txtVmpKind.Text = string.Empty;
        this.txtVmpMethod.Text = string.Empty;
    }

    public void SetVmpFields(VmpData vmpData)
    {
        // Установка значений полей ВМП
        this.txtVmpTicketNumber.Text = vmpData.TicketNumber ?? string.Empty;
        this.dtpVmpIssueDate.SelectedDate = vmpData.IssueDate;
        this.txtVmpKind.Text = vmpData.Kind ?? string.Empty;
        this.txtVmpMethod.Text = vmpData.Method ?? string.Empty;
    }

    public VmpData GetVmpData()
    {
        return new VmpData
        {
            TicketNumber = this.txtVmpTicketNumber.Text,
            IssueDate = this.dtpVmpIssueDate.SelectedDate ?? DateTime.MinValue,
            Kind = this.txtVmpKind.Text,
            Method = this.txtVmpMethod.Text
        };
    }
}
```