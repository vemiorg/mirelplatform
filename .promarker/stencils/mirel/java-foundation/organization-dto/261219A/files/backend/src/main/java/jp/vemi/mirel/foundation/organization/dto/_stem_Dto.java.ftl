<#--
Service の転記と同じ fields から、組織設定の応答に含めるプロパティとアクセサを生成する。
-->
<#assign spec = contract?string?eval_json>
<#if !stem?string?matches("^[A-Z][A-Za-z0-9]*$")
        || !["CompanySettings","OrganizationSettings"]?seq_contains(spec.entity)>
    <#stop "Invalid settings type">
</#if>
<#if !spec.fields?has_content>
    <#stop "Empty projection">
</#if>
<#list spec.fields as field>
    <#if !field.name?matches("^[a-z][a-zA-Z0-9]*$")
            || !["String", "Integer", "Boolean", "Map<String, Object>"]?seq_contains(field.type)>
        <#stop "Invalid field">
    </#if>
</#list>
package jp.vemi.mirel.foundation.organization.dto;

<#list spec.fields as field>
<#if field.type == "Map<String, Object>">
import java.util.Map;
</#if>
</#list>

/** Fields explicitly selected for the read response. */
public class ${stem}Dto {
<#list spec.fields as field>
    private ${field.type} ${field.name};
</#list>
<#list spec.fields as field>

    public ${field.type} get${field.name?cap_first}() {
        return ${field.name};
    }

    public void set${field.name?cap_first}(${field.type} value) {
        this.${field.name} = value;
    }
</#list>
}
