<#--
組織設定の読取操作を一つの Controller にまとめ、操作ごとに担当 Service へ委譲する。
一覧は空配列を許容し、期間指定の単件が見つからない場合だけ 404 を返す。
-->
<#assign spec = contract?string?eval_json>
<#if !controllerName?string?matches("^[A-Z][A-Za-z0-9]*$")
        || !spec.base?matches("^/api/[A-Za-z0-9{}/]+$")
        || spec.ops?size == 0>
    <#stop "Invalid controller">
</#if>
<#list spec.services as name>
    <#if !name?matches("^[A-Z][A-Za-z0-9]*$")>
        <#stop "Invalid service">
    </#if>
</#list>
<#list spec.ops as op>
    <#if !spec.services?seq_contains(op.type)
            || !op.id?matches("^[a-z]+[.](list|period)$")
            || !op.suffix?matches("^(/[a-z]+)*$")
            || !op.argument?matches("^[a-z][a-zA-Z0-9]*$")
            || !op.method?matches("^[a-z][a-zA-Z0-9]*$")
            || !op.action?matches("^[a-z][a-zA-Z0-9]*$")>
        <#stop "Invalid operation">
    </#if>
</#list>
package jp.vemi.mirel.foundation.web.api.organization;

<#assign ids = spec.ops?map(op -> op.id)>
<#if ids?filter(id -> id?ends_with(".list"))?size gt 0>
import java.util.List;
</#if>
<#if ids?seq_contains("company.period")>
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestParam;
</#if>
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
<#list spec.services as name>
import jp.vemi.mirel.foundation.organization.dto.${name}Dto;
import jp.vemi.mirel.foundation.organization.service.${name}Service;
</#list>

@RestController
@RequestMapping("${spec.base}")
public class ${controllerName}Controller {
<#list spec.services as name>
    private final ${name}Service ${name?uncap_first}Service;
</#list>

    public ${controllerName}Controller(
<#list spec.services as name>
            ${name}Service ${name?uncap_first}Service<#sep>,</#sep><#if !name?has_next>) {</#if>
</#list>
<#list spec.services as name>
        this.${name?uncap_first}Service = ${name?uncap_first}Service;
</#list>
    }
<#list spec.ops as op>

    @GetMapping<#if op.suffix?has_content>("${op.suffix}")</#if>
<#if op.id?ends_with(".list")>
    public List<${op.type}Dto> ${op.action}(@PathVariable String ${op.argument}) {
        return ${op.type?uncap_first}Service.${op.method}(${op.argument});
    }
<#else>
    public ResponseEntity<${op.type}Dto> ${op.action}(
            @PathVariable String ${op.argument}, @RequestParam String periodCode) {
        return ${op.type?uncap_first}Service.${op.method}(${op.argument}, periodCode)
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }
</#if>
</#list>
}
