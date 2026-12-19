<#--
組織設定の検索結果を、公開対象に選んだ項目だけで DTO に変換する。
期間指定で該当なしの場合は Optional.empty() を保ち、HTTP ステータスは呼出側で決める。
-->
<#assign spec = contract?string?eval_json>
<#if !stem?string?matches("^[A-Z][A-Za-z0-9]*$")
        || !["CompanySettings","OrganizationSettings"]?seq_contains(spec.entity)>
    <#stop "Invalid settings type">
</#if>
<#if !spec.dto?matches("^[A-Z][A-Za-z0-9]*$")
        || !spec.repository?matches("^[A-Z][A-Za-z0-9]*$")>
    <#stop "Invalid reference">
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
<#if !spec.list && !spec.period>
    <#stop "Missing query">
</#if>
package jp.vemi.mirel.foundation.organization.service;

<#if spec.list>
import java.util.List;
</#if>
<#if spec.period>
import java.util.Optional;
</#if>
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import jp.vemi.mirel.foundation.organization.dto.${spec.dto}Dto;
import jp.vemi.mirel.foundation.organization.model.${spec.entity};
import jp.vemi.mirel.foundation.organization.repository.${spec.repository}Repository;

@Service
@Transactional(readOnly = true)
public class ${stem}Service {
    private final ${spec.repository}Repository repository;

    public ${stem}Service(${spec.repository}Repository repository) {
        this.repository = repository;
    }
<#if spec.list>

    public List<${spec.dto}Dto> findByOrganizationId(String organizationId) {
        return repository.findByOrganizationId(organizationId).stream()
                .map(this::toDto)
                .toList();
    }
</#if>
<#if spec.period>

    public Optional<${spec.dto}Dto> findByOrganizationIdAndPeriodCode(String organizationId, String periodCode) {
        return repository.findByOrganizationIdAndPeriodCode(organizationId, periodCode)
                .map(this::toDto);
    }
</#if>

    private ${spec.dto}Dto toDto(${spec.entity} entity) {
        var dto = new ${spec.dto}Dto();
<#list spec.fields as field>
        dto.set${field.name?cap_first}(entity.get${field.name?cap_first}());
</#list>
        return dto;
    }
}
