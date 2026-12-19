<#--
組織設定の HTTP 応答を、別途用意する ReadContract の期待値と照合する。
一覧は空と非空、期間指定は入力不足・未取得・取得成功を検証する。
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

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.MockMvc;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;
<#list spec.services as name>
import jp.vemi.mirel.foundation.organization.dto.${name}Dto;
import jp.vemi.mirel.foundation.organization.service.${name}Service;
</#list>

class ${controllerName}Controller${scope}Test {
<#list spec.services as name>
    private final ${name}Service ${name?uncap_first} = mock(${name}Service.class);
</#list>
    private final MockMvc mvc = standaloneSetup(new ${controllerName}Controller(
            <#list spec.services as name>${name?uncap_first}<#sep>, </#list>)).build();
<#list spec.ops as op>

    @ParameterizedTest
<#if op.id?ends_with(".list")>
    @ValueSource(booleans = {true, false})
    void ${op.action}(boolean empty) throws Exception {
        ReadContract.list(mvc, "${op.id}", ${op.type?uncap_first}, ${op.type}Dto.class,
                ${op.type}Service::${op.method}, empty);
<#else>
    @ValueSource(ints = {400, 404, 200})
    void ${op.action}(int status) throws Exception {
        ReadContract.period(mvc, "${op.id}", ${op.type?uncap_first}, ${op.type}Dto.class,
                ${op.type}Service::${op.method}, status);
</#if>
    }
</#list>
}
