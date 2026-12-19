${title}
<#list sections as section>
[${section.label}]
<#list section.actions as action>
<#if action.visible>
- ${action.label}
</#if>
</#list>
</#list>
