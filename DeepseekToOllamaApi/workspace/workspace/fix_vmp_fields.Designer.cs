namespace YourNamespace
{
    partial class FormDirectionEdit
    {
        private System.ComponentModel.IContainer components = null;
        private TextBox txtVmpKind;
        private Button btnSelectVmpKind;
        private TextBox txtVmpMethod;
        private Button btnSelectVmpMethod;
        private TextBox txtVmpTicketNumber;
        private DateTimePicker dtpVmpIssueDate;

        private void InitializeComponent()
        {
            this.txtVmpKind = new System.Windows.Forms.TextBox();
            this.btnSelectVmpKind = new System.Windows.Forms.Button();
            this.txtVmpMethod = new System.Windows.Forms.TextBox();
            this.btnSelectVmpMethod = new System.Windows.Forms.Button();
            this.txtVmpTicketNumber = new System.Windows.Forms.TextBox();
            this.dtpVmpIssueDate = new System.Windows.Forms.DateTimePicker();

            // 
            // txtVmpKind
            // 
            this.txtVmpKind.Location = new System.Drawing.Point(12, 100);
            this.txtVmpKind.Name = "txtVmpKind";
            this.txtVmpKind.ReadOnly = true;
            this.txtVmpKind.Size = new System.Drawing.Size(200, 20);
            this.txtVmpKind.TabIndex = 10;

            // 
            // btnSelectVmpKind
            // 
            this.btnSelectVmpKind.Location = new System.Drawing.Point(218, 100);
            this.btnSelectVmpKind.Name = "btnSelectVmpKind";
            this.btnSelectVmpKind.Size = new System.Drawing.Size(25, 20);
            this.btnSelectVmpKind.TabIndex = 11;
            this.btnSelectVmpKind.Text = "...";
            this.btnSelectVmpKind.UseVisualStyleBackColor = true;

            // 
            // txtVmpMethod
            // 
            this.txtVmpMethod.Location = new System.Drawing.Point(12, 130);
            this.txtVmpMethod.Name = "txtVmpMethod";
            this.txtVmpMethod.ReadOnly = true;
            this.txtVmpMethod.Size = new System.Drawing.Size(200, 20);
            this.txtVmpMethod.TabIndex = 12;

            // 
            // btnSelectVmpMethod
            // 
            this.btnSelectVmpMethod.Location = new System.Drawing.Point(218, 130);
            this.btnSelectVmpMethod.Name = "btnSelectVmpMethod";
            this.btnSelectVmpMethod.Size = new System.Drawing.Size(25, 20);
            this.btnSelectVmpMethod.TabIndex = 13;
            this.btnSelectVmpMethod.Text = "...";
            this.btnSelectVmpMethod.UseVisualStyleBackColor = true;

            // 
            // txtVmpTicketNumber
            // 
            this.txtVmpTicketNumber.Location = new System.Drawing.Point(12, 160);
            this.txtVmpTicketNumber.Name = "txtVmpTicketNumber";
            this.txtVmpTicketNumber.Size = new System.Drawing.Size(200, 20);
            this.txtVmpTicketNumber.TabIndex = 14;

            // 
            // dtpVmpIssueDate
            // 
            this.dtpVmpIssueDate.Location = new System.Drawing.Point(12, 190);
            this.dtpVmpIssueDate.Name = "dtpVmpIssueDate";
            this.dtpVmpIssueDate.Size = new System.Drawing.Size(200, 20);
            this.dtpVmpIssueDate.TabIndex = 15;

            // 
            // FormDirectionEdit
            // 
            this.AutoScaleDimensions = new System.Drawing.SizeF(6F, 13F);
            this.AutoScaleMode = System.Windows.Forms.AutoScaleMode.Font;
            this.ClientSize = new System.Drawing.Size(400, 300);
            this.Controls.Add(this.txtVmpKind);
            this.Controls.Add(this.btnSelectVmpKind);
            this.Controls.Add(this.txtVmpMethod);
            this.Controls.Add(this.btnSelectVmpMethod);
            this.Controls.Add(this.txtVmpTicketNumber);
            this.Controls.Add(this.dtpVmpIssueDate);
        }
    }
}