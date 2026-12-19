<#--
組織設定の検索条件を共有し、選択した読取操作だけを公開する。
組織 ID のみなら一覧、期間コードも指定した場合は最大 1 件を想定する。
-->
<#assign spec = contract?string?eval_json>
<#if !stem?string?matches("^[A-Z][A-Za-z0-9]*$")
        || !["CompanySettings","OrganizationSettings"]?seq_contains(spec.entity)>
    <#stop "Invalid settings type">
</#if>
<#if !spec.list && !spec.period>
    <#stop "Missing query">
</#if>
package jp.vemi.mirel.foundation.organization.repository;

<#if spec.list>
import java.util.List;
</#if>
<#if spec.period>
import java.util.Optional;
</#if>
import org.springframework.data.repository.Repository;
import jp.vemi.mirel.foundation.organization.model.${spec.entity};

public interface ${stem}Repository extends Repository<${spec.entity}, String> {
<#if spec.list>
    List<${spec.entity}> findByOrganizationId(String organizationId);
</#if>
<#if spec.period>
    Optional<${spec.entity}> findByOrganizationIdAndPeriodCode(String organizationId, String periodCode);
</#if>
}
