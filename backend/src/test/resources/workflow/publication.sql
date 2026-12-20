-- Use only in a disposable database after workflow.sql
begin;
set local search_path=mirel_mcp,pg_catalog;
insert into promarker_reviewer values ('t','web',session_user,'alice',true,true);
insert into promarker_policy values ('t','promarker.publish','ON');
insert into promarker_draft(tenant_id,stencil_id,serial,revision_sha256,settings_sha256,request_sha256,
 output_sha256,source_ref,submitted_by,source_files)
select 't','/x',v,repeat('a',64),repeat('a',64),repeat('a',64),repeat('a',64),'src','alice','a'
from unnest(array['261219A','261219B']) as v;

do $$
declare
    ticket uuid:=gen_random_uuid();
    xid uuid:=gen_random_uuid();
    pin text:=repeat('a',64);
    e bigint;
begin
    begin
        perform promarker_publish('alice','t','web','/x','261219A',pin,null,0);
        raise check_violation;
    exception when raise_exception then assert sqlerrm='publication blocked'; end;
    e:=workflow_publish('t',ticket,xid,'alice',session_user::text,'web','/x','261219A',pin,null,0);
    assert e is not null and workflow_result('t',ticket,xid)=e;
    assert workflow_result('other',ticket,xid) is null;
    assert workflow_publish('t',ticket,xid,'alice',session_user::text,'web','/x','261219A',pin,null,0)=e;
    assert (select count(*) from promarker_history where workflow_execution=xid)=1;
    begin
        perform workflow_publish('t',ticket,xid,'alice',session_user::text,'web','/x','261219B',pin,null,0);
        raise check_violation;
    exception when raise_exception then assert sqlerrm='receipt mismatch'; end;
    begin
        perform workflow_publish('t',gen_random_uuid(),gen_random_uuid(),'alice',session_user::text,'web','/x','261219B',pin,'261219A',0);
        raise check_violation;
    exception when raise_exception then assert sqlerrm='stale publication'; end;
    begin
        perform workflow_publish('t',gen_random_uuid(),gen_random_uuid(),'alice',session_user::text,'web','/x','261219B',repeat('b',64),'261219A',e);
        raise check_violation;
    exception when raise_exception then assert sqlerrm='invalid revision'; end;
    begin
        perform workflow_publish('t',gen_random_uuid(),gen_random_uuid(),'bob',session_user::text,'web','/x','261219B',pin,'261219A',e);
        raise check_violation;
    exception when raise_exception then assert sqlerrm='permission lost'; end;
    begin
        perform workflow_policy('t','bob','ON','OFF');
        raise check_violation;
    exception when raise_exception then assert sqlerrm='policy denied'; end;
    insert into workflow_policy_admin values('t','alice');
    assert workflow_policy('t','alice',null,null)='ON';
    assert workflow_policy('t','alice','ON','OFF')='OFF';
    assert (select count(*) from workflow_policy_log where tenant_id='t')=1;
    begin
        perform workflow_policy('t','alice','ON','OFF');
        raise check_violation;
    exception when raise_exception then assert sqlerrm='invalid policy change'; end;
    begin
        perform workflow_publish('t',gen_random_uuid(),gen_random_uuid(),'alice',session_user::text,'web','/x','261219B',pin,'261219A',e);
        raise check_violation;
    exception when raise_exception then assert sqlerrm='publication blocked'; end;
    assert promarker_publish('alice','t','web','/x','261219B',pin,'261219A',e)>e;
end;
$$;
rollback;
