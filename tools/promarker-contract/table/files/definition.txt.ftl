${module}.${table.name}
<#list table.columns as col>
${col.name} ${col.type}<#if col.length??>(${col.length?c})</#if> nullable=${col.nullable?c}
</#list>
<#list indexes as idx>
${idx.name}: ${idx.keys?join(",")}
</#list>
audit=${options.audit?c}
tags=${options.tags?join(",")}
note=${options.note!"-"}
