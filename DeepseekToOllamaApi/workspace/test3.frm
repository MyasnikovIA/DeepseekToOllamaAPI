<div cmptype="bogus" onshow="base().OnShow();" oncreate="base().OnCreate();" onclose="base().OnClose();">
    <component cmptype="Script">
        <![CDATA[

        Form.OnCreate = function() {
          	setVar("ID", getVar("PRIMARY", 1));
          	setVar('COPY', getVar('COPY', 1));
          	setVar('PID', getVar('PARENT', 1));
          	setVar('ModalResult', 0, 1);
        	  if (!empty(getVar("ID")))
        	  {
        	    if (+getVar('COPY') === 1) {
        			setVar('action', 'INSERT');
        			setWindowCaption('Вредные факторы шаблона карт МО: копирование');
        		} else {
        			setVar('action', 'UPDATE');
        	    	setWindowCaption('Вредные факторы шаблона карт МО: редактирование');
        	    }
        	  }
        	  else
        	  {
        	    setVar("action", "INSERT");
        	    setWindowCaption("Вредные факторы шаблона карт МО: добавление");
        	  }
        };

        Form.OnShow = function() {
        	if (getVar("action") === "UPDATE" || +getVar('COPY') === 1) {
        	    executeAction("SelectAction");
        	}
        };
        Form.OnClose = function() {
        	setVar('COPY', null, 1);
        	setVar('PRIMARY', null, 1);
        };
        Form.OnButtonOk = function() {
        	executeAction('InsertUpdateAction', base().OnSuccessAddUpdate);
        };

        Form.OnSuccessAddUpdate = function () {
        	if (getVar("action") === "INSERT")
        	{
        		setVar("newid", getVar("NEW_ID"), 1);
        	}
        	setVar("ModalResult", 1, 1);
        	setVar('COPY', null, 1);
        	setVar('PRIMARY', null, 1);
        	closeWindow();
        };

    ]]>
    </component>
    <component cmptype="Action" name="InsertUpdateAction" unit="PROF_CARD_MODELS_BF" mode="post">
        <component cmptype="ActionVar" name="pnd_insert_id"   src="NEW_ID"    srctype="var"         put="v0" len="17"/>
        <component cmptype="ActionVar" name="pnid"            src="ID"        srctype="var" get="v1"/>
        <component cmptype="ActionVar" name="pnlpu"           src="LPU"       srctype="session"/>
        <component cmptype="ActionVar" name="pnbad_factor"    src="PC_BADFAC" srctype="ctrl" get="v2"/>
        <component cmptype="ActionVar" name="pnpid"           src="PID"       srctype="var" get="v3"/>
        <component cmptype="ActionVar" name="action"          src="action"    srctype="var" get="action"/>
    </component>
    <component cmptype="Action" name="SelectAction">
        <![CDATA[
        begin
          select tab.BAD_FACTOR_ID,
                 tab.BAD_FACTOR_NAME
            into :BAD_FACTOR_ID,
                 :BAD_FACTOR_NAME
            from D_V_PROF_CARD_MODELS_BF tab
           where t.ID = :ID;
        end;
        ]]>
        <component cmptype="ActionVar" name="ID"              src="ID"        srctype="var"/>
        <component cmptype="ActionVar" name="BAD_FACTOR_ID"   src="PC_BADFAC" srctype="ctrl"        put="v0" len="17"/>
        <component cmptype="ActionVar" name="BAD_FACTOR_NAME" src="PC_BADFAC" srctype="ctrlcaption" put="v1" len="1000"/>
    </component>
    <table width="100%">
        <tr>
            <td>
                <component cmptype="label" caption="Вредный фактор:"/>
            </td>
            <td style="width:425px;">
                <component cmptype="UnitEdit" name="PC_BADFAC" unit="BADS_FACTORS" composition="DEF_NAME" width="420" readonly ="true"/>
            </td>
        </tr>
    </table>
    <component cmptype="FormButtons">
        <component cmptype="But" name="ButtonOk" onclick="base().OnButtonOk();" caption="ОК"/>
        <component cmptype="But" onclick="closeWindow();" caption="Отмена"/>
    </component>
    <component cmptype="DepControls" requireds="PC_BADFAC" dependents="ButtonOk"/>
</div>