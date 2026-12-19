<#--
current() ごとに FeatureVisibilityService から表示対象のキーを一度だけ取得する。
取得した集合に各キーが含まれるかを View の真偽値に変換する。
-->
<#assign selected = fields?string?eval_json>
<#if !selected?is_sequence || selected?size == 0>
    <#stop "Missing feature">
</#if>
<#assign seen = []>
<#list selected as field>
    <#if !field.key?matches("^[a-z][a-zA-Z0-9_.-]{0,99}$")
            || !field.name?matches("^[a-z][a-zA-Z0-9]{0,49}$")
            || seen?seq_contains(field.key)
            || seen?seq_contains(field.name)>
        <#stop "Invalid or duplicate feature">
    </#if>
    <#assign seen = seen + [field.key, field.name]>
</#list>
package jp.vemi.mirel.apps.${moduleName}.application.feature;

import jp.vemi.mirel.foundation.featureflag.service.FeatureVisibilityService;
import org.springframework.stereotype.Component;

@Component
public class ${viewName}Features {
    private static final String APPLICATION_ID = "${applicationId}";
    private final FeatureVisibilityService visibility;

    public ${viewName}Features(FeatureVisibilityService visibility) {
        this.visibility = visibility;
    }

    public record View(<#list selected as field>boolean ${field.name}<#sep>, </#list>) {}

    public View current() {
        var keys = visibility.visibleKeys(APPLICATION_ID);
        return new View(
<#list selected as field>
                keys.contains("${field.key}")<#sep>,</#sep><#if !field?has_next>);</#if>
</#list>
    }
}
