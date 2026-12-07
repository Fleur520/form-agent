package com.formagent.api;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.*;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/tasks")
public class ExcelExportController {
    private final WorkflowController workflow;
    public ExcelExportController(WorkflowController workflow){this.workflow=workflow;}
    @GetMapping("/{id}/export.xlsx")
    public ResponseEntity<byte[]> export(@PathVariable UUID id)throws IOException{
        var task=workflow.task(id);
        if(!"COMPLETED".equals(task.get("status")))
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Review must be completed first");
        var schema=(JsonNode)workflow.form((UUID)task.get("formVersionId")).get("schema");
        JsonNode values=((JsonNode)task.get("review")).path("values");
        try(XSSFWorkbook book=new XSSFWorkbook();ByteArrayOutputStream bytes=new ByteArrayOutputStream()){
            Sheet main=book.createSheet("表单数据");
            Row header=main.createRow(0);
            String[] labels={"字段编码","字段名称","审核值","标准单位"};
            for(int i=0;i<labels.length;i++)text(header,i,labels[i]);
            int row=1,tableNo=0;
            for(JsonNode field:schema.path("fields")){
                String code=field.path("code").asText();
                if("table".equals(field.path("type").asText())){
                    Sheet table=book.createSheet("子表"+(++tableNo));
                    Row title=table.createRow(0);text(title,0,field.path("label").asText()+" ["+code+"]");
                    Row columns=table.createRow(1);int j=0;
                    for(JsonNode col:field.path("children"))text(columns,j++,col.path("label").asText()+" ["+col.path("code").asText()+"]");
                    int r=2;
                    for(JsonNode record:values.path(code)){
                        Row out=table.createRow(r++);j=0;
                        for(JsonNode col:field.path("children"))write(out,j++,record.path(col.path("code").asText()));
                    }
                    for(j=0;j<field.path("children").size();j++)table.setColumnWidth(j,6000);
                }else{
                    Row out=main.createRow(row++);
                    text(out,0,code);text(out,1,field.path("label").asText());
                    write(out,2,values.path(code));text(out,3,field.path("unit").asText(""));
                }
            }
            for(int j=0;j<4;j++)main.setColumnWidth(j,j==2?10000:6500);
            book.write(bytes);
            return ResponseEntity.ok().contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .header(HttpHeaders.CONTENT_DISPOSITION,"attachment; filename=\"form-agent-"+id+".xlsx\"")
                .body(bytes.toByteArray());
        }
    }
    private void text(Row row,int col,String value){
        // String cell type, never formula: preserves leading zeros and avoids formula injection.
        row.createCell(col,CellType.STRING).setCellValue(value);
    }
    private void write(Row row,int col,JsonNode value){
        if(value.isNull()||value.isMissingNode())return;
        // All values exported as strings to avoid Excel's 15-digit precision limit.
        text(row,col,value.asText());
    }
}
