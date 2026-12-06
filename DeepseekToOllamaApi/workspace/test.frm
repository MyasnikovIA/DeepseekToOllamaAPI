<div cmptype="bogus" onshow="base().OnShow();" oncreate="base().OnCreate();" onclose="base().OnClose();">
<component cmptype="Script">
    <![CDATA[
    Form.OnCreate = function()
    {
      	setVar("ID",getVar("PRIMARY",1));
      	setVar('COPY',getVar('COPY',1));
      	setVar('PID',getVar('PARENT',1));
      	setVar('ModalResult', 0, 1);
    	  if (!empty(getVar("ID")))
    	  {
    	    if(getVar('COPY')==1)
    		{
    			setVar("action", "INSERT");
    			setWindowCaption("Вредные факторы шаблона карт МО: копирование");
    		}
    		else
    		{
    			setVar("action", "UPDATE");
    	    	setWindowCaption("Вредные факторы шаблона карт МО: редактирование");
    	    }
    	  }
    	  else
    	  {
    	    setVar("action", "INSERT");
    	    setWindowCaption("Вредные факторы шаблона карт МО: добавление");
    	  }
    }

    Form.OnShow = function()
    {
    	if(getVar("action") == "UPDATE" || getVar('COPY')==1)executeAction("SelectAction");
    }
    Form.OnClose = function()
    {
    	setVar('COPY',null,1);
    	setVar('PRIMARY',null,1);
    }
    Form.OnButtonOk = function() {
    	executeAction('InsertUpdateAction', base().OnSuccessAddUpdate);
    }

    Form.OnSuccessAddUpdate = function ()
    {
    	if(getVar("action")=="INSERT")
    	{
    		setVar("newid",getVar("NEW_ID"),1);
    	}
    	setVar("ModalResult",1,1);
    	setVar('COPY',null,1);
    	setVar('PRIMARY',null,1);
    	closeWindow();
    }
    ]]>
</component>
<component cmptype="Action" name="InsertUpdateAction" unit="PROF_CARD_MODELS_BF" mode="post">
    <![CDATA[
    <component cmptype="ActionVar" name="pnd_insert_id" put="v0" src="NEW_ID"    srctype="var" len="17"/>
    	 <component cmptype="ActionVar" name="pnid"          get="v1"  src="ID" srctype="var"/>
    	 <component cmptype="ActionVar" name="pnlpu"                   src="LPU"     srctype="session"/>
    	 <component cmptype="ActionVar" name="pnbad_factor" get="v2" src="PC_BADFAC" srctype="ctrl"/>
    	 <component cmptype="ActionVar" name="pnpid"        get="v3" src="PID"       srctype="var"/>
     	 <component cmptype="ActionVar" name="action"  get="action"   src="action" 	srctype="var"/>
    ]]>
</component>
<component cmptype="Action" name="SelectAction">
    <![CDATA[
    begin
    	       select 
    		       t.BAD_FACTOR_ID,
    		       t.BAD_FACTOR_NAME
    	       into 
    		       :BAD_FACTOR_ID,
    		       :BAD_FACTOR_NAME
    	      from d_v_prof_card_models_bf t
    	      where t.ID = :ID;
    	end;
    	<component cmptype="ActionVar" name="BAD_FACTOR_ID" put="v0" src="PC_BADFAC" srctype="ctrl" len="17"/>
    	<component cmptype="ActionVar" name="BAD_FACTOR_NAME" put="v1" src="PC_BADFAC" srctype="ctrlcaption" len="1000"/>
    	<component cmptype="ActionVar" name="ID"  get="v1" src="ID"  srctype="var"/>
    ]]>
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