<div>
    <cmpAction name="Test">
        <![CDATA[
        declare
          nID NUMBER := :nID;
          begin
            D_PKG_TEST.PROC(pnID   => pnID,
                            psNAME => :psNAME);
          end;
        ]]>
        <cmpActionVar name="pnID"    src="ID"    srctype="var"/>
        <cmpActionVar name="psNAME"  src="NAME"  srctype="var"/>
    </cmpAction>
</div>
