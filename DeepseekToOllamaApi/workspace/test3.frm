<div cmptype="bogus" onshow="base().OnShow();" oncreate="base().OnCreate();" onclose="base().OnClose();">
    <component cmptype="Script">
        <![CDATA[


        Form.OnCreate = function() {
            setVar('ID', getVar('PRIMARY', 1));
            setVar('PID', getVar('PARENT', 1));
            setVar('COPY', getVar('COPY', 1));
            if (!empty(getVar('ID'))) {
                if (+getVar('COPY') === 1) {
                    setVar('action', 'INSERT');
                    setWindowCaption('Противопоказания шаблона карт МО: копирование');
                } else {
                    setVar('action', 'UPDATE');
                    setWindowCaption('Противопоказания шаблона карт МО: редактирование');
                }
            } else {
                setVar('action', 'INSERT');
                setWindowCaption('Противопоказания шаблона карт МО: добавление');
            }
        };

        Form.OnShow = function() {
            if (getVar('action') === 'UPDATE' || +getVar('COPY') === 1)executeAction('SelectAction');
        };
        Form.OnClose = function() {
            setVar('COPY', null, 1);
            setVar('PRIMARY', null, 1);
        };
        Form.OnButtonOk = function() {
            executeAction('InsertUpdateAction', base().OnSuccessAddUpdate);
        };

        Form.OnSuccessAddUpdate = function () {
            if (getVar('action') === 'INSERT') {
                setVar('newid', getVar('NEW_ID'), 1);
            }
            setVar('ModalResult', 1, 1);
            setVar('PRIMARY', null, 1);
            setVar('COPY', null, 1);
            closeWindow();
        };

 192.168.131.221
 192.168.15.126

        ]]>
    </component>
    <component cmptype="Action" name="InsertUpdateAction" unit="PROF_CARD_MODELS_CI">
        <component cmptype="ActionVar" name="pnd_insert_id"         src="NEW_ID"    srctype="var"         put="v0" len="17"/>
        <component cmptype="ActionVar" name="pnpid"                 src="PID"       srctype="var" get="v1"/>
        <component cmptype="ActionVar" name="pnid"                  src="ID"        srctype="var" get="v2"/>
        <component cmptype="ActionVar" name="pnlpu"                 src="LPU"       srctype="session"/>
        <component cmptype="ActionVar" name="pncontraindication"    src="PC_CONIND" srctype="ctrl" get="v3"/>
        <component cmptype="ActionVar" name="action"                src="action"    srctype="var" get="action"/>
    </component>


    <component cmptype="Action" name="SelectAction">
        <![CDATA[
        begin
          select t.CONTRAINDICATION_ID,
                 t.CONTRAINDICATION_NAME
            into :CONTRAINDICATION_ID,
                 :CONTRAINDICATION_NAME
            from d_v_prof_card_models_ci t
           where t.ID = :ID;
        end;
        ]]>
        <component cmptype="ActionVar" name="CONTRAINDICATION_ID"   src="PC_CONIND" srctype="ctrl"        put="v6" len="17"/>
        <component cmptype="ActionVar" name="CONTRAINDICATION_NAME" src="PC_CONIND" srctype="ctrlcaption" put="v9" len="500"/>
        <component cmptype="ActionVar" name="ID"                    src="ID"        srctype="var" get="v1"/>
    </component>
    <table class="form-table-b">
        <tr>
            <td>
                <component cmptype="label" caption="Противопоказание:"/>
            </td>
            <td style="width:425px;">
                <component cmptype="UnitEdit"
				name="PC_CONIND" unit="CONTRAINDICATIONES" composition="GRID" width="410" readonly="true"/>
                </td>
            </tr>
        </table>
        <component cmptype="FormButtons">
            <component cmptype="But" name="ButtonOk" onclick="base().OnButtonOk();" caption="ОК"/>
            <component cmptype="But" onclick="closeWindow();" caption="Отмена"/>
        </component>
        <component cmptype="DepControls" requireds="PC_CONIND" dependents="ButtonOk"/>
    </div>